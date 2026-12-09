package com.bastion.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal data class PairedState(val secret: String, val publicKey: String, val hosts: List<SavedHost>) {
    init {
        val key = Regex("[0-9a-fA-F]{64}")
        require(key.matches(secret) && key.matches(publicKey)) { "Invalid device identity" }
    }
}

internal fun SavedHost.withExistingProfile(hosts: List<SavedHost>): SavedHost {
    val previous = hosts.find { it.certSha256.equals(certSha256, ignoreCase = true) } ?: return this
    return copy(id = previous.id, reportedOs = reportedOs ?: previous.reportedOs)
}

internal fun List<SavedHost>.withPairing(host: SavedHost): List<SavedHost> {
    val paired = host.withExistingProfile(this)
    return filterNot { it.certSha256.equals(paired.certSha256, ignoreCase = true) } + paired
}

internal interface StateCipher {
    fun seal(plain: String): String
    fun open(sealed: String): String
}

internal interface PairingPreferences {
    fun read(key: String): String?
    val legacyCommitMarker: String?
    fun finishMigration()
}

internal const val FILE_MARKER_INSTALLED = "file-v1"

/** The encrypted file becomes authoritative before any legacy preference is removed. */
internal class PairedStateFile(
    private val file: File,
    private val cipher: StateCipher,
    private val prefs: PairingPreferences,
    private val createIdentity: () -> Pair<String, String>
) {
    private val recoveryFile = File(file.parentFile, "${file.name}.mirror")
    private val commitFile = File(file.parentFile, "${file.name}.commit")

    private fun readBytes(path: File): ByteArray? = try {
        Files.readAllBytes(path.toPath())
    } catch (_: NoSuchFileException) {
        null
    }

    private fun decode(bytes: ByteArray): PairedState {
        val obj = JSONObject(cipher.open(bytes.toString(Charsets.UTF_8)))
        return PairedState(
            obj.getString("secret"), obj.getString("public"), readHosts(obj.getJSONArray("hosts"))
        )
    }

    private fun readCurrent(): PairedState? {
        val primary = readBytes(file)
        val recovery = readBytes(recoveryFile)
        val marker = readBytes(commitFile)?.toString(Charsets.US_ASCII)
        val committed = marker ?: prefs.legacyCommitMarker
        check(committed != FILE_MARKER_INSTALLED) { "Pairing commit marker is missing or invalid" }
        if (primary == null && recovery == null) {
            check(committed == null) { "Previously saved pairing state is missing" }
            return null
        }
        // The digest selects the committed generation even if the other file is readable but stale.
        val sealed = when {
            committed == null && primary != null && recovery == null -> primary // Single-file beta.2.
            primary != null && digest(primary) == committed -> primary
            recovery != null && digest(recovery) == committed -> recovery
            else -> error("No verified copy of the committed pairing state")
        }
        val state = decode(sealed) // Authenticate with the device Keystore before repairing either file.
        if (marker == null) replace(commitFile, digest(sealed).toByteArray(Charsets.US_ASCII))
        if (!sealed.contentEquals(primary)) replace(file, sealed)
        if (!sealed.contentEquals(recovery)) replace(recoveryFile, sealed)
        prefs.finishMigration()
        return state
    }

    fun load(): PairedState = synchronized(lock) {
        readCurrent() ?: migrate().also(::write)
    }

    fun updateHosts(change: (List<SavedHost>) -> List<SavedHost>): List<SavedHost> = synchronized(lock) {
        val previous = checkNotNull(readCurrent()) { "Device identity is missing" }
        val hosts = change(previous.hosts)
        if (hosts != previous.hosts) write(previous.copy(hosts = hosts))
        hosts
    }

    private fun migrate(): PairedState {
        fun decode(raw: String) = if (raw.startsWith("enc:")) cipher.open(raw) else raw
        val secret = prefs.read("ed25519_secret")
        val pub = prefs.read("ed25519_pubkey")
        val hosts = prefs.read("hosts_json")?.let { readHosts(JSONArray(decode(it))) }.orEmpty()
        if (secret == null && pub == null && hosts.isEmpty()) {
            val (newSecret, newPublic) = createIdentity()
            return PairedState(newSecret, newPublic, emptyList())
        }
        require(secret != null && pub != null) { "Incomplete device identity" }
        return PairedState(decode(secret), pub, hosts)
    }

    private fun readHosts(array: JSONArray): List<SavedHost> = buildList {
        for (i in 0 until array.length()) {
            val host = array.getJSONObject(i)
            when (host.optString("kind", "AGENT")) {
                "AGENT" -> add(SavedHost.fromJson(host))
                "SSH" -> Unit // Retired profile. Never serialize its credentials.
                else -> error("Unknown saved host format")
            }
        }
    }

    private fun write(state: PairedState) {
        val payload = JSONObject().apply {
            put("secret", state.secret)
            put("public", state.publicKey)
            put("hosts", JSONArray().apply { state.hosts.forEach { put(it.toJson()) } })
        }
        val sealed = cipher.seal(payload.toString()).toByteArray(Charsets.UTF_8)
        // Until the digest commits, readers can still recover the previous generation from the mirror.
        replace(file, sealed)
        replace(commitFile, digest(sealed).toByteArray(Charsets.US_ASCII))
        replace(recoveryFile, sealed)
        prefs.finishMigration()
    }

    private fun replace(destination: File, sealed: ByteArray) {
        val temp = File.createTempFile("pairing-", ".tmp", file.parentFile)
        try {
            FileOutputStream(temp).use {
                it.write(sealed)
                it.fd.sync()
            }
            Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    private companion object {
        val lock = Any()
        fun digest(bytes: ByteArray): String =
            java.util.Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
    }
}
