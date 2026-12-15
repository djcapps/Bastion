package com.bastion.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

// The random ID fences late network completions, even for a second scan of the same host.
internal data class Enrollment(val host: SavedHost, val id: String = java.util.UUID.randomUUID().toString())

internal data class PairedState(
    val secret: String, val publicKey: String, val hosts: List<SavedHost>,
    // Staged before sending a single-use code. Only the existing device key can recover it.
    val pending: Enrollment? = null
) {
    fun confirm(attempt: Enrollment, host: SavedHost): PairedState {
        if (pending != attempt) return this
        require(attempt.host.id == host.id && attempt.host.certSha256.equals(host.certSha256, ignoreCase = true))
        return copy(hosts = hosts.withPairing(host), pending = null)
    }

    fun discard(attempt: Enrollment) = if (pending == attempt) copy(pending = null) else this

    fun withoutHost(id: String) = copy(
        hosts = hosts.filterNot { it.id == id },
        pending = pending?.takeUnless { it.host.id == id }
    )

    init {
        val key = Regex("[0-9a-fA-F]{64}")
        require(key.matches(secret) && key.matches(publicKey)) { "Invalid device identity" }
    }
}

internal fun SavedHost.acceptsPairing(token: String): Boolean {
    val destinations = listOfNotNull(lanIp, tailscaleIp).filter { it.isNotBlank() }
    return name.isNotBlank() && name.length <= 128 && name.none { it.isISOControl() || it.category == CharCategory.FORMAT } &&
        certSha256.matches(Regex("[0-9a-fA-F]{64}")) && port in 1..65535 &&
        token.matches(Regex("[A-Za-z0-9_-]{1,256}")) && destinations.isNotEmpty() &&
        destinations.all { it.matches(Regex("[A-Za-z0-9._:%-]{1,253}")) }
}

internal fun SavedHost.withExistingProfile(hosts: List<SavedHost>): SavedHost {
    val previous = hosts.find { it.certSha256.equals(certSha256, ignoreCase = true) } ?: return this
    return copy(
        id = previous.id, alias = previous.alias, reportedOs = reportedOs ?: previous.reportedOs,
        clusterName = clusterName ?: previous.clusterName, rdpPort = rdpPort ?: previous.rdpPort,
        rdpFingerprint = rdpFingerprint ?: previous.rdpFingerprint?.takeIf { rdpPort == null || rdpPort == previous.rdpPort },
        cpuSummary = cpuSummary ?: previous.cpuSummary, ramGb = ramGb ?: previous.ramGb,
        knownGpus = knownGpus.ifEmpty { previous.knownGpus }, knownShells = knownShells.ifEmpty { previous.knownShells },
        knownHarnesses = knownHarnesses.ifEmpty { previous.knownHarnesses },
        knownRuntimes = knownRuntimes.ifEmpty { previous.knownRuntimes }, macs = macs.ifEmpty { previous.macs }
    )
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
    private val syncDirectory: (File) -> Unit = {},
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
            obj.getString("secret"), obj.getString("public"), readHosts(obj.getJSONArray("hosts")),
            obj.optJSONObject("pending")?.let {
                Enrollment(SavedHost.fromJson(it), it.getString("attempt"))
            }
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

    fun updateHosts(change: (List<SavedHost>) -> List<SavedHost>): List<SavedHost> =
        update { it.copy(hosts = change(it.hosts)) }.hosts

    fun update(change: (PairedState) -> PairedState): PairedState = synchronized(lock) {
        val previous = checkNotNull(readCurrent()) { "Device identity is missing" }
        val next = change(previous)
        if (next != previous) write(next)
        next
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
            put("pending", state.pending?.let { it.host.toJson().put("attempt", it.id) })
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
            syncDirectory(requireNotNull(destination.parentFile))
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
