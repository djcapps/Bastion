package com.bastion.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption

internal data class PairedState(val secret: String, val publicKey: String, val hosts: List<SavedHost>) {
    init {
        val key = Regex("[0-9a-fA-F]{64}")
        require(key.matches(secret) && key.matches(publicKey)) { "Invalid device identity" }
    }
}

internal interface StateCipher {
    fun seal(plain: String): String
    fun open(sealed: String): String
}

internal interface LegacyIdentityPreferences {
    fun read(key: String): String?
    fun removeIdentityEntries()
}

/** The encrypted file becomes authoritative before any legacy preference is removed. */
internal class PairedStateFile(
    private val file: File,
    private val cipher: StateCipher,
    private val legacy: LegacyIdentityPreferences,
    private val createIdentity: () -> Pair<String, String>
) {
    private fun readCurrent(): PairedState? {
        val bytes = try {
            Files.readAllBytes(file.toPath())
        } catch (_: NoSuchFileException) {
            return null
        }
        val obj = JSONObject(cipher.open(bytes.toString(Charsets.UTF_8)))
        return PairedState(
            obj.getString("secret"), obj.getString("public"), readHosts(obj.getJSONArray("hosts"))
        )
    }

    fun load(): PairedState = synchronized(lock) {
        val state = readCurrent() ?: migrate().also(::write)
        // A process death between replacement and removal is safe to retry.
        legacy.removeIdentityEntries()
        state
    }

    fun updateHosts(hosts: List<SavedHost>) = synchronized(lock) {
        val previous = checkNotNull(readCurrent()) { "Device identity is missing" }
        write(previous.copy(hosts = hosts))
    }

    private fun migrate(): PairedState {
        fun decode(raw: String) = if (raw.startsWith("enc:")) cipher.open(raw) else raw
        val secret = legacy.read("ed25519_secret")
        val pub = legacy.read("ed25519_pubkey")
        val hosts = legacy.read("hosts_json")?.let { readHosts(JSONArray(decode(it))) }.orEmpty()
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
        val sealed = cipher.seal(payload.toString())
        val temp = File.createTempFile("pairing-", ".tmp", file.parentFile)
        try {
            FileOutputStream(temp).use {
                it.write(sealed.toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    private companion object { val lock = Any() }
}
