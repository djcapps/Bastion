package com.bastion.app.rdp

import android.view.Surface

/** Mirrors Status in bastion_rdp.cpp. Keep the JNI surface narrow and secret-free in diagnostics. */
internal enum class RdpStatus {
    CONNECTING, AUTHENTICATING, LIVE, CERTIFICATE, CHANGED, INVALID_CERT,
    DENIED, UNAVAILABLE, FAILED, INTERRUPTED, CLOSED, INPUT_FULL,
    SETUP, RECONNECTING
}

internal object RdpNative {
    init { System.loadLibrary("bastion_rdp") }
    external fun create(home: String): Long
    external fun run(id: Long, host: String, port: Int, user: String, domain: String, password: ByteArray,
                     pin: String, nla: Boolean, width: Int, height: Int, metered: Boolean, video: Boolean = false): Int
    external fun surface(id: Long, surface: Surface?)
    external fun text(id: Long, text: String)
    external fun command(id: Long, op: Int, a: Int, b: Int, c: Int)
    external fun fingerprint(id: Long): String
    external fun metrics(id: Long): LongArray?
    external fun stop(id: Long)
    external fun destroy(id: Long)
}
