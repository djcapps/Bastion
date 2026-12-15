package com.bastion.app.data

internal data class ReconnectSchedule(
    val nextAttemptAt: Long? = 0L,
    private val backoffMillis: Long = 0L
) {
    fun afterFailure(reason: String, finishedAt: Long, selected: Boolean = false): ReconnectSchedule {
        // These are the errors returned by the native client and host during saved-key authentication.
        val rejected = reason.startsWith("Authentication rejected:", ignoreCase = true) &&
            !reason.contains("Host pairing storage is unavailable", ignoreCase = true)
        if (rejected || permanentErrors.any { reason.contains(it, ignoreCase = true) }) {
            return ReconnectSchedule(nextAttemptAt = null)
        }
        val backoff = (backoffMillis * 2).coerceIn(2_500L, if (selected) 10_000L else 60_000L)
        return ReconnectSchedule(finishedAt + backoff, backoff)
    }

    fun remainingMillis(now: Long): Long? = nextAttemptAt?.let { (it - now).coerceAtLeast(0L) }

    private companion object {
        val permanentErrors = listOf(
            "Device access revoked", "Pinned TLS fingerprint mismatch", "No endpoints provided"
        )
    }
}
