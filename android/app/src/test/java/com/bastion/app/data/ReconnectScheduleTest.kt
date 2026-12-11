package com.bastion.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
