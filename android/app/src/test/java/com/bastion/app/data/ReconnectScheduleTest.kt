package com.bastion.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ReconnectScheduleTest {
    @Test fun slowInitialAndSubsequentFailuresBackOffFromCompletion() {
        var schedule = ReconnectSchedule()
        var now = 100_000L
        assertEquals(0L, schedule.remainingMillis(now))
        for (delay in listOf(2_500L, 5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 60_000L)) {
            now += 8_000L // The prior attempt is still in flight past the old five-second retry.
            schedule = schedule.afterFailure("Workstation timed out", now)
            assertEquals(delay, schedule.remainingMillis(now))
            now += delay
            assertEquals(0L, schedule.remainingMillis(now))
        }
        // Returning to the foreground after the deadline can reconnect immediately.
        assertEquals(0L, schedule.remainingMillis(now + 90_000L))
    }

    @Test fun selectedHostRetriesSoonerWithoutBypassingRevocation() {
        var schedule = ReconnectSchedule()
        for (delay in listOf(2500L, 5000L, 10000L, 10000L)) {
            schedule = schedule.afterFailure("Network unavailable", 100L, selected = true)
            assertEquals(delay, schedule.remainingMillis(100L))
        }
        assertNull(schedule.afterFailure("Device access revoked", 100L, selected = true).nextAttemptAt)
    }

    @Test fun revokedAuthorizationAndPinFailuresWaitForUserAction() {
        for (error in listOf(
            "Authentication rejected: Unrecognized client key. Scan a fresh QR code to pair.",
            "Device access revoked. Pair again.",
            "Authentication rejected: Invalid Ed25519 signature.",
            "endpoint failed: TLS error: Pinned TLS fingerprint mismatch: expected abc, got def",
            "No endpoints provided"
        )) {
            val stopped = ReconnectSchedule().afterFailure(error, 100L)
            assertNull(error, stopped.remainingMillis(1_000_000L))
        }
    }

    @Test fun temporaryHostAuthenticationStorageFailureStillRecovers() {
        val error = "Authentication rejected: Host pairing storage is unavailable. Check the host agent and retry."
        assertEquals(2_500L, ReconnectSchedule().afterFailure(error, 100L).remainingMillis(100L))
    }

    @Test fun staleLanAddressCannotDisableAnOfflineVpn() {
        val error = "Mismatched endpoint blocked. Other addresses unavailable"
        assertEquals(2500L, ReconnectSchedule().afterFailure(error, 0).nextAttemptAt)
    }

    @Test fun removingOrDiscardingAnInFlightPairingFreesTheNextScan() {
        val host = SavedHost("id", "Studio")
        val scan = Enrollment(host)
        val state = PairedState("a".repeat(64), "b".repeat(64), listOf(host), scan)
        val ui = PairingProgress(scan).apply {
            failed("Unavailable", 1_000)
            stage = "Verifying"
            code = "one-use"
        }
        assertSame(ui, ui.afterCommit(scan, state.copy(hosts = emptyList()).pending))
        for (next in listOf(state.withoutHost(host.id), state.discard(scan))) {
            val reset = ui.afterCommit(scan, next.pending)
            assertNull(reset.stage)
            assertNull(reset.code)
            assertNull(reset.error)
            assertFalse(reset.retryVisible)
            assertEquals(0L, reset.retry.nextAttemptAt)
        }
        val rescan = Enrollment(host)
        val newer = PairingProgress(rescan).apply { code = "different" }
        assertSame(newer, newer.afterCommit(scan, null))
        assertSame(newer, newer.afterCommit(scan, rescan))
        assertEquals("different", newer.code)
    }

    @Test fun rejectedCodeGetsOneFinalDeviceKeyCheckWithoutTokenReplay() {
        val progress = PairingProgress(Enrollment(SavedHost("id", "Studio")))
        progress.code = "one-use"
        progress.failed("Authentication rejected: Pairing token invalid or expired.", 123L)
        assertNull(progress.code)
        assertEquals(3123L, progress.retry.nextAttemptAt)
        progress.failed("Authentication rejected: Unrecognized client key.", 3124L)
        assertNull(progress.retry.nextAttemptAt)
    }

    @Test fun vpnRecoveryIsOnlyOfferedForKnownTailnetRoutesAndTransportFailures() {
        val pc = SavedHost("id", "Studio", lanIp = "192.168.0.2", tailscaleIp = "100.70.1.2")
        assertEquals(true, pc.canTryTailscale("Timed out"))
        assertFalse(pc.copy(tailscaleIp = null).canTryTailscale("Timed out"))
        assertFalse(pc.copy(tailscaleIp = "").canTryTailscale("Timed out"))
        for (problem in listOf("Pinned TLS fingerprint mismatch", "Device access revoked",
                "Authentication rejected: Unrecognized client key",
                "Authentication rejected: Host pairing storage is unavailable")) {
            assertFalse(pc.canTryTailscale(problem))
        }
    }
}
