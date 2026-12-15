package com.bastion.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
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
    private var legacyMarker: String? = null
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
    private val mirror get() = File(temp.root, "pairing.v2.mirror")
    private val marker get() = File(temp.root, "pairing.v2.commit")
    private fun store(sync: (File) -> Unit = {}) = PairedStateFile(file, cipher, object : PairingPreferences {
        override val legacyCommitMarker get() = legacyMarker
        override fun read(key: String) = entries[key]
        override fun finishMigration() {
            check(!failCleanup)
            entries.clear()
            legacyMarker = FILE_MARKER_INSTALLED
        }
    }, syncDirectory = sync) {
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

    @Test fun previousVersionFileGainsRecoveryWithoutChangingIdentityOrProfiles() {
        val other = workstation.copy(id = "fedora", certSha256 = "34".repeat(32))
        val payload = JSONObject().put("secret", secret).put("public", pub)
            .put("hosts", JSONArray().put(workstation.toJson()).put(other.toJson()))
        file.writeText(cipher.seal(payload.toString()))
        val original = file.readBytes()
        assertEquals(PairedState(secret, pub, listOf(workstation, other)), store().load())
        assertArrayEquals(original, file.readBytes())
        assertArrayEquals(original, mirror.readBytes())
        assertTrue(marker.isFile)
        assertEquals(FILE_MARKER_INSTALLED, legacyMarker)
        assertEquals(0, identityCreations)
    }

    @Test fun missingOrCorruptPrimaryRestoresLatestEncryptedRosterAndKeys() {
        val other = workstation.copy(id = "second", certSha256 = "34".repeat(32))
        store().load()
        store().updateHosts { listOf(workstation, other) }
        val original = file.readBytes()
        val expected = PairedState(secret, pub, listOf(workstation, other))
        assertTrue(file.delete())
        assertEquals(expected, store().load())
        assertArrayEquals(original, file.readBytes())
        file.writeText("truncated")
        assertEquals(expected, store().load())
        assertArrayEquals(original, file.readBytes())
        assertEquals(1, identityCreations)
    }

    @Test fun recoveryHonorsForgetAndRejectsStaleCopiesOrLostState() {
        val s = store()
        s.load()
        s.updateHosts { it.withPairing(workstation) }
        val stale = mirror.readBytes()
        s.updateHosts { saved -> saved.filterNot { it.id == workstation.id } }
        assertTrue(file.delete())
        assertTrue(store().load().hosts.isEmpty())
        assertTrue(file.delete())
        mirror.writeBytes(stale)
        assertThrows(IllegalStateException::class.java) { store().load() }
        assertFalse(file.exists())
        assertArrayEquals(stale, mirror.readBytes())
        assertTrue(mirror.delete())
        assertThrows(IllegalStateException::class.java) { store().load() }
        assertEquals(1, identityCreations)
    }

    @Test fun interruptedReplacementUsesOnlyTheCommittedGeneration() {
        val s = store()
        s.load()
        val before = file.readBytes()
        val oldDigest = marker.readBytes()
        s.updateHosts { it.withPairing(workstation) }
        val after = file.readBytes()
        val newDigest = marker.readBytes()
        // The primary was written, but the commit marker still points at the old roster.
        mirror.writeBytes(before)
        marker.writeBytes(oldDigest)
        assertTrue(store().load().hosts.isEmpty())
        assertArrayEquals(before, file.readBytes())
        // Once the marker commits, either copy can finish the interrupted write.
        marker.writeBytes(newDigest)
        file.writeBytes(after)
        assertEquals(listOf(workstation), store().load().hosts)
        assertArrayEquals(after, mirror.readBytes())
        file.writeBytes(before)
        assertEquals(listOf(workstation), store().load().hosts)
        assertArrayEquals(after, file.readBytes())
    }

    @Test fun upgradeFromPreferenceDigestHonorsTheLastCommittedRoster() {
        val s = store()
        s.load()
        s.updateHosts { listOf(workstation) }
        val acknowledged = file.readBytes()
        val digest = marker.readText()
        s.updateHosts { emptyList() }
        // Recreate a beta.3 install interrupted after replacing its primary file.
        mirror.writeBytes(acknowledged)
        legacyMarker = digest
        assertTrue(marker.delete())
        assertEquals(listOf(workstation), store().load().hosts)
        assertArrayEquals(acknowledged, file.readBytes())
        assertEquals(digest, marker.readText())
        assertEquals(FILE_MARKER_INSTALLED, legacyMarker)
    }

    @Test fun failedMarkerWriteRetriesFromLastAcknowledgedRoster() {
        val s = store()
        s.load()
        s.updateHosts { listOf(workstation) }
        val acknowledged = file.readBytes()
        val savedMarker = File(temp.root, "old-marker")
        assertThrows(IOException::class.java) {
            s.updateHosts {
                // Make the atomic rename fail after the new primary was staged.
                assertTrue(marker.renameTo(savedMarker))
                assertTrue(marker.mkdir())
                File(marker, "busy").writeText("busy")
                emptyList()
            }
        }
        assertFalse(acknowledged.contentEquals(file.readBytes()))
        assertArrayEquals(acknowledged, mirror.readBytes())
        assertTrue(File(marker, "busy").delete())
        assertTrue(marker.delete())
        assertTrue(savedMarker.renameTo(marker))

        val other = workstation.copy(id = "second", certSha256 = "34".repeat(32))
        assertEquals(listOf(workstation, other), s.updateHosts { it.withPairing(other) })
        assertEquals(listOf(workstation, other), store().load().hosts)
        assertEquals(1, identityCreations)
    }

    @Test fun missingOrCorruptInstalledMarkerPreservesFilesAndIdentity() {
        val s = store()
        s.load()
        s.updateHosts { listOf(workstation) }
        val acknowledged = file.readBytes()
        assertTrue(marker.delete())
        assertThrows(IllegalStateException::class.java) { store().load() }
        marker.writeText("truncated")
        assertThrows(IllegalStateException::class.java) { store().load() }
        assertArrayEquals(acknowledged, file.readBytes())
        assertArrayEquals(acknowledged, mirror.readBytes())
        assertEquals(1, identityCreations)
    }

    @Test fun changesMergeAgainstCommittedRosterAndRePairByFingerprint() {
        val firstActivity = store()
        val secondActivity = store()
        firstActivity.load()
        secondActivity.load()
        val windows = workstation.copy(certSha256 = "ab".repeat(32), reportedOs = ReportedOs("windows", "Windows 11"))
        val fedora = workstation.copy(id = "fedora", certSha256 = "34".repeat(32))
        firstActivity.updateHosts { it.withPairing(windows) }
        secondActivity.updateHosts { it.withPairing(fedora) }
        val freshQr = workstation.copy(id = "new-id", certSha256 = windows.certSha256.uppercase(),
            name = "Renamed", lanIp = "192.0.2.44")
        firstActivity.updateHosts { it.withPairing(freshQr) }
        val roster = store().load().hosts
        assertEquals(listOf(fedora, freshQr.copy(id = windows.id, reportedOs = windows.reportedOs)), roster)
        secondActivity.updateHosts { saved -> saved.filterNot { it.id == fedora.id } }
        firstActivity.updateHosts { saved -> saved.map { it.copy(os = "windows") } }
        assertEquals(listOf(windows.id), store().load().hosts.map { it.id })
        assertEquals(1, identityCreations)
    }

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
        store().updateHosts { hosts }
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
        assertThrows(IllegalStateException::class.java) { store().updateHosts { listOf(workstation) } }
        assertArrayEquals(original, file.readBytes())
        lockedWrite = false
        lockedRead = true
        assertThrows(IllegalStateException::class.java) { store().load() }
        assertArrayEquals(original, file.readBytes())
        lockedRead = false
        store().updateHosts { listOf(workstation) }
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

    @Test fun recoveryUsesTheOriginalKeyAndNeverPersistsAnInvitation() {
        val before = store().load()
        val attempt = Enrollment(workstation)
        store().update { it.copy(pending = attempt) }
        val disk = cipher.open(file.readText())
        assertFalse(disk.contains("pair_token"))
        assertFalse(disk.contains("bastion://"))
        val recovered = store().load()
        assertEquals(before.secret, recovered.secret)
        assertEquals(attempt, recovered.pending)
        val promoted = store().update { it.confirm(attempt, workstation) }
        assertEquals(listOf(workstation), promoted.hosts)
        assertNull(promoted.pending)
        assertEquals(promoted, store().update { it.confirm(attempt, workstation) })
        assertEquals(1, identityCreations)
    }

    @Test fun twoConsecutiveInterruptedRenamesKeepTheAcknowledgedProfile() {
        store().load()
        var writes = 0
        val failAfterMarker = store { if (++writes == 2) throw IOException("power loss after commit") }
        assertTrue(runCatching { failAfterMarker.updateHosts { listOf(workstation) } }.isFailure)
        val kept = file.readBytes()
        // Repair the lagging mirror, then lose power before the second marker.
        writes = 0
        val failBeforeMarker = store { if (++writes == 2) throw IOException("power loss before commit") }
        assertTrue(runCatching { failBeforeMarker.updateHosts { emptyList() } }.isFailure)
        assertEquals(listOf(workstation), store().load().hosts)
        assertArrayEquals(kept, file.readBytes())
        assertArrayEquals(kept, mirror.readBytes())
    }

    @Test fun oldCompletionsCannotReplaceARescanOrResurrectARemovedHost() {
        val initial = store().load()
        val earlier = Enrollment(workstation)
        val later = Enrollment(workstation)
        val old = workstation.copy(alias = "Work", knownGpus = listOf("GPU"))
        store().update { initial.copy(hosts = listOf(old), pending = earlier) }
        val newer = store().update { it.copy(pending = later) }
        assertEquals(newer, store().update { it.discard(earlier) })
        assertEquals(newer, store().update { it.confirm(earlier, workstation) })
        assertEquals(old, store().load().hosts.single())
        val forgotten = store().update { it.withoutHost(old.id) }
        assertEquals(initial, forgotten)
        assertEquals(forgotten, store().update { it.confirm(later, workstation) })
    }
}
