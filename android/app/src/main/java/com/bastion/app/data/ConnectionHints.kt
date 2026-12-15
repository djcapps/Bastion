package com.bastion.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Only watch the default route in the foreground. A handoff wakes sleeping retries, never live sessions. */
@Composable
internal fun ObserveRoutes(context: Context, onNewRoute: () -> Unit) {
    val scope = rememberCoroutineScope()
    val action by rememberUpdatedState(onNewRoute)
    DisposableEffect(context) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        var last = manager.activeNetwork
        var wake: kotlinx.coroutines.Job? = null
        val observer = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (last == network) return
                last = network
                wake?.cancel()
                wake = scope.launch { delay(300); action() }
            }
            override fun onLost(network: Network) {
                if (network == last) last = null
            }
        }
        manager.registerDefaultNetworkCallback(observer, android.os.Handler(context.mainLooper))
        onDispose {
            manager.unregisterNetworkCallback(observer)
            wake?.cancel()
        }
    }
}

// Transient state belongs to one scan. A deletion can commit while its network
// call is still in flight, and a new scan can target the very same computer.
internal class PairingProgress(val attempt: Enrollment?) {
    var stage by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    var retry by mutableStateOf(ReconnectSchedule())
    var retryVisible by mutableStateOf(false)
    var offerVpn by mutableStateOf(false)
    var code: String? = null
    private var checkedAfterLoss = false

    fun afterCommit(previous: Enrollment?, current: Enrollment?): PairingProgress =
        if (previous != current && previous == attempt) PairingProgress(current) else this

    fun failed(reason: String, now: Long) {
        stage = null
        error = pairingMessage(reason)
        offerVpn = attempt?.host?.canTryTailscale(reason) == true
        retryVisible = true
        retry = retry.afterFailure(reason, now, selected = true)
        if (retry.nextAttemptAt != null) return
        code = null
        // A delayed enrollment can finish after a recovery probe. Check once
        // more with the device key, without replaying a rejected invitation.
        if (!checkedAfterLoss && (reason.contains("Unrecognized client", true) ||
                reason.contains("token invalid", true))) {
            checkedAfterLoss = true
            retry = ReconnectSchedule(now + 3_000)
        }
    }
}

// A private IP alone is not evidence that the computer is on Tailscale.
// Only use the explicit agent field, and never suggest a VPN for rejected trust.
internal fun SavedHost.canTryTailscale(reason: String): Boolean =
    tailscaleIp.asEndpoint() != null && !reason.startsWith("Authentication rejected", true) &&
        ReconnectSchedule().afterFailure(reason, 0).nextAttemptAt != null

internal fun pairingMessage(error: String): String = when {
    error.startsWith("Mismatched endpoint blocked") ->
        "One address belongs to another computer. Check the code and your Wi-Fi or VPN."
    error.contains("fingerprint mismatch", true) -> "This computer’s identity doesn’t match the code. Check the QR on the computer."
    error.contains("token invalid", true) || error.contains("Unrecognized client", true) ->
        "This code is no longer active. Choose New code on the computer, then scan again."
    error.contains("storage is unavailable", true) -> "The agent can’t save this phone. Check storage on the computer and retry."
    error.startsWith("Authentication rejected", true) -> "The computer declined pairing. Check the agent on the computer."
    else -> "Can’t reach the agent. Keep it running and use the same Wi-Fi or VPN, then retry."
}

internal fun savedConnectionMessage(error: String): String = when {
    error.startsWith("Mismatched endpoint blocked") ->
        "Blocked a different computer. Retrying the saved addresses with the original identity."
    error.contains("fingerprint mismatch", true) ->
        "Identity changed. Connection blocked. Check the computer before pairing again."
    error.contains("revoked", true) || error.contains("Unrecognized client", true) ->
        "Phone access was removed. Scan a new code to authorize it again."
    ReconnectSchedule().afterFailure(error, 0).nextAttemptAt == null ->
        "Access declined. Check the agent on your computer."
    else -> "Saved on this phone. Bastion will retry when the computer is reachable."
}
