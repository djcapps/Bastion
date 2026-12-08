package com.bastion.app.nativebridge

/**
 * Direct JNI bridge to `libbastion_core.so` (Rust).
 * Uses flat primitive arrays for 60-120 Hz atlas and VT100 terminal rendering with zero per-cell GC.
 */
object BastionNative {
    init {
        System.loadLibrary("bastion_core")
    }

    // --- DKB2 / DKH2 Atlas Engine ---
    external fun atlasLoad(data: ByteArray): Long
    external fun atlasDimensions(atlasId: Long, outDims: IntArray): Boolean
    external fun atlasRender(
        atlasId: Long,
        angleDeg: Float,
        cols: Int,
        rows: Int,
        pulseEnabled: Boolean,
        pulseTime: Float,
        outGlyphs: CharArray,
        outFg: IntArray,
        outBg: IntArray
    ): Boolean

    // --- VT100 / xterm-256 / truecolor Terminal ---
    external fun termCreate(cols: Int, rows: Int): Long
    external fun termFeed(termId: Long, data: ByteArray)
    external fun termResize(termId: Long, cols: Int, rows: Int)
    external fun termSnapshot(
        termId: Long,
        scrollOffset: Int,
        outGlyphs: CharArray,
        outFg: IntArray,
        outBg: IntArray,
        outMeta: IntArray // [cols, rows, cursor_col, cursor_row, cursor_visible, scrollback_len]
    ): Boolean
    external fun termCurrentLine(termId: Long): String
    external fun termVisibleText(termId: Long): String
    external fun termDestroy(termId: Long)

    // --- Crypto, QR Pairing, WOL & Play-Store-safe Local Rust Shell ---
    external fun generateKeypair(): String
    external fun parsePairUri(uri: String): String
    external fun sendWol(mac: String): String
    external fun localShellSyncHosts(hostsJson: String)
    external fun localShellExec(termId: Long, line: String): String
    external fun localShellComplete(line: String): String

    // --- Bastion Host Agent (Pinned TLS 1.3 + Ed25519 + Multiplexed PTY + Tab-Complete) ---
    external fun agentConnect(specJson: String): String
    external fun agentOpenShell(
        connId: Long,
        termId: Long,
        shellId: String,
        cwd: String,
        command: String,
        cols: Int,
        rows: Int
    ): Boolean
    external fun agentSendInput(connId: Long, termId: Long, data: ByteArray): Boolean
    external fun agentResizePty(connId: Long, termId: Long, cols: Int, rows: Int)
    external fun agentComplete(
        connId: Long,
        shellId: String,
        line: String,
        cursor: Int,
        cwd: String
    ): String
    external fun agentHttpPrompt(
        connId: Long,
        requestId: String,
        harnessId: String,
        model: String,
        prompt: String
    ): Boolean
    external fun agentCloseShell(connId: Long, termId: Long)
    external fun agentDisconnect(connId: Long)

    // --- Standard SSH Fallback (Stock Linux / NAS / Router servers) ---
    external fun sshConnect(termId: Long, specJson: String): String
    external fun sshSendInput(sshId: Long, data: ByteArray): Boolean
    external fun sshResize(sshId: Long, termId: Long, cols: Int, rows: Int)
    external fun sshClose(sshId: Long)

    // --- Batched Event Queue ---
    external fun drainEvents(): String
}
