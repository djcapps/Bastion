package com.bastion.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

class PairedStateFileTest {
    @get:Rule val temp = TemporaryFolder()
    private val secret = "ab".repeat(32)
    private val pub = "cd".repeat(32)
    private val workstation = SavedHost("stable-id", "Demo", lanIp = "192.0.2.3", certSha256 = "12".repeat(32))
    private val entries = mutableMapOf<String, String>()
    private var lockedRead = false
    private var lockedWrite = false
    private var failCleanup = false
    private var identityCreations = 0
    // Deterministic stand-in exposing read/write failure boundaries without an Android device.
    private val cipher = object : StateCipher {
        override fun seal(plain: String): String {
            check(!lockedWrite)
            return "enc:test:" + Base64.getEncoder().encodeToString(plain.toByteArray())
        }
        override fun open(sealed: String): String {
            check(!lockedRead && sealed.startsWith("enc:test:"))
            return Base64.getDecoder().decode(sealed.removePrefix("enc:test:")).toString(Charsets.UTF_8)
        }
    }
    private val file get() = File(temp.root, "pairing.v2")
    private fun store() = PairedStateFile(file, cipher, object : LegacyIdentityPreferences {
        override fun read(key: String) = entries[key]
        override fun removeIdentityEntries() {
            check(!failCleanup)
            entries.clear()
        }
    }) {
        identityCreations++
        secret to pub
    }

    private fun legacy(sealed: Boolean) {
        val hosts = JSONArray().apply {
            put(workstation.toJson().put("kind", "AGENT").put("ssh_password", "retired-agent-field"))
            put(JSONObject().put("kind", "SSH").put("ssh_password", "retired-password").put("ssh_key_pem", "retired-key"))
        }.toString()
        entries["hosts_json"] = if (sealed) cipher.seal(hosts) else hosts
        entries["ed25519_pubkey"] = pub
        entries["ed25519_secret"] = if (sealed) cipher.seal(secret) else secret
    }

    private fun verifyMigration(sealed: Boolean) {
        legacy(sealed)
        val expected = PairedState(secret, pub, listOf(workstation))
        assertEquals(expected, store().load())
        assertTrue(entries.isEmpty())
        assertFalse(file.readText().contains(secret))
        val payload = cipher.open(file.readText())
        assertFalse(payload.contains("ssh_"))
        assertFalse(payload.contains("retired"))
        assertEquals(expected, store().load())
        assertEquals(0, identityCreations)
    }

    @Test fun migrateMixedPlaintext() = verifyMigration(false)
    @Test fun migrateMixedCiphertext() = verifyMigration(true)

    @Test fun offlineOsIdentityStaysWithEachWorkstation() {
        val fedora = HostSnapshotData.fromJson(JSONObject()
            .put("os_id", "fedora").put("os_name", "Fedora Linux 43")).reportedOs
        val arch = HostSnapshotData.fromJson(JSONObject().put("os_name", "Arch Linux")).reportedOs
        assertEquals(ReportedOs("fedora", "Fedora Linux 43"), fedora)
        assertEquals(ReportedOs(null, "Arch Linux"), arch)
        val hosts = listOf(
            workstation.copy(os = "linux", reportedOs = fedora),
            workstation.copy(id = "second-id", certSha256 = "34".repeat(32), name = "Other", os = "linux", reportedOs = arch),
            workstation.copy(id = "legacy-id", certSha256 = "56".repeat(32), os = "windows")
        )
        store().load()
        store().updateHosts(hosts)
        assertEquals(hosts, store().load().hosts)
        assertNull(HostSnapshotData.fromJson(JSONObject()
            .put("os_name", "unknown").put("os_id", JSONObject.NULL)).reportedOs)
    }

    @Test fun lockedLegacyReadPreservesDeviceAndCanRetry() {
        legacy(true)
        val original = entries.toMap()
        lockedRead = true
        assertThrows(IllegalStateException::class.java) { store().load() }
        assertEquals(original, entries)
        assertFalse(file.exists())
        assertEquals(0, identityCreations)
        lockedRead = false
        assertEquals(listOf(workstation), store().load().hosts)
    }

    @Test fun missingIdentityWithPairedHostDoesNotGenerateReplacement() {
        legacy(false)
        entries.remove("ed25519_secret")
        assertThrows(IllegalArgumentException::class.java) { store().load() }
        assertEquals(0, identityCreations)
        assertFalse(file.exists())
    }

    @Test fun failedInitialSealDoesNotWritePlaintext() {
        legacy(false)
        lockedWrite = true
        assertThrows(IllegalStateException::class.java) { store().load() }
        assertFalse(file.exists())
        assertEquals(secret, entries["ed25519_secret"])
        lockedWrite = false
        assertEquals(listOf(workstation), store().load().hosts)
    }

    @Test fun previouslyCommittedStateSurvivesFailedWriteAndRead() {
        store().load()
        assertEquals(1, identityCreations)
        val original = file.readBytes()
        lockedWrite = true
        assertThrows(IllegalStateException::class.java) { store().updateHosts(listOf(workstation)) }
        assertArrayEquals(original, file.readBytes())
        lockedWrite = false
        lockedRead = true
        assertThrows(IllegalStateException::class.java) { store().load() }
        assertArrayEquals(original, file.readBytes())
        lockedRead = false
        store().updateHosts(listOf(workstation))
        assertEquals(listOf(workstation), store().load().hosts)
        assertEquals(1, identityCreations)
    }

    @Test fun interruptedLegacyCleanupUsesCommittedStateOnRetry() {
        legacy(true)
        failCleanup = true
        assertThrows(IllegalStateException::class.java) { store().load() }
        val original = file.readBytes()
        failCleanup = false
        entries["ed25519_secret"] = "unreadable legacy entry"
        assertEquals(secret, store().load().secret)
        assertTrue(entries.isEmpty())
        assertArrayEquals(original, file.readBytes())
        assertEquals(0, identityCreations)
    }
}
