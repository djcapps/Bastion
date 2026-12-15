package com.bastion.app.rdp

import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.TextureView
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.descendants
import androidx.lifecycle.viewModelScope
import com.bastion.app.data.*
import com.bastion.app.ui.components.TerminalInputView
import com.bastion.app.ui.screens.TerminalScreen
import com.bastion.app.ui.theme.BastionTheme
import java.io.File
import java.nio.file.Files
import java.util.concurrent.FutureTask
import kotlinx.coroutines.cancel

/**
 * Debug only. On a disposable emulator reverse tcp:33985 to the 1280x800 TLS shadow fixture.
 * Start the fixture's X11 event probe before running RdpInstrumentation with -e window 1 -e pin HEX.
 * The X11 oracle should see v, F8, qz (if the shadow implements Unicode), BackSpace, Delete and
 * Escape from the real key strip. Check left at 705,725, right/middle at 745,725, both scroll
 * axes, then left click and drag at the reported trackpad points. Verify all buttons are up.
 */
internal object DesktopWindowFixture {
    fun run(instrumentation: Instrumentation, pin: String, fallback: Boolean): String {
        require(pin.matches(Regex("[A-F0-9]{64}")))
        val target = instrumentation.targetContext
        val intent = Intent(target, ComponentActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        val activity = instrumentation.startActivitySync(intent) as ComponentActivity
        val directory = Files.createTempDirectory(target.cacheDir.toPath(), "rdp-window-").toFile()
        val app = object : Application() {
            init { attachBaseContext(target) }
            override fun getNoBackupFilesDir(): File = directory
            override fun getSharedPreferences(name: String?, mode: Int) =
                target.getSharedPreferences(directory.name, Context.MODE_PRIVATE)
        }
        // -e fallback 1 requires an emulator with a closed local port 33988
        // and the same pinned shadow server on the emulator host's loopback.
        val route = if (fallback) "10.0.2.2" else "127.0.0.1"
        val host = SavedHost(directory.name, "Input fixture", route, lastAddress = "127.0.0.1",
            certSha256 = "a".repeat(64), rdpPort = if (fallback) 33988 else 33985, rdpFingerprint = pin)
        fun <T> main(block: () -> T): T {
            val task = FutureTask { block() }
            instrumentation.runOnMainSync(task)
            return task.get()
        }
        val owner = main { DesktopSessions(app).also { it.open(host) } }
        val session = main { owner.current!! }
        val terminalContext = object : ContextWrapper(activity) {
            override fun getSharedPreferences(name: String?, mode: Int) = app.getSharedPreferences(name, mode)
        }
        val selected = mutableLongStateOf(-1L)
        val typed = mutableListOf<String>()
        fun terminal() = (activity.window.decorView as ViewGroup).descendants
            .filterIsInstance<TerminalInputView>().singleOrNull()
        fun await(label: String, condition: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 12000
            while (!main(condition)) {
                if (SystemClock.uptimeMillis() >= deadline) error(main {
                    val view = session.view
                    "$label timed out: " + session.status + " " + session.remote +
                        " view=" + view?.isShown + " focus=" + view?.isFocused +
                        " window=" + view?.hasWindowFocus() + " owner=" + session.interactive
                })
                SystemClock.sleep(25)
            }
        }

        try {
            await("load") { !session.busy }
            val profile = DesktopProfile.default(host).copy(nla = false, retry = false)
            if (!fallback) {
                val stale = host.copy(rdpFingerprint = "0".repeat(64))
                main {
                    owner.refresh(listOf(stale))
                    check(session.connection(profile).pin == stale.rdpFingerprint)
                    session.start(profile, byteArrayOf(), remember = false, saved = false)
                }
                await("stale agent pin") { !session.busy }
                main {
                    check(session.status == RdpStatus.CHANGED && session.certificate == pin)
                    session.forget()
                }
                await("forget changed listener") { !session.busy }
                main {
                    owner.refresh(listOf(stale.copy(lastAddress = "127.0.0.2")))
                    val probe = session.connection(session.profile.copy(nla = false))
                    check(probe.address == route && probe.port == host.rdpPort)
                    check(probe.pin.isEmpty() && probe.sealedPassword.isEmpty() && !probe.followHost)
                    session.start(probe, byteArrayOf(), remember = false, saved = false)
                }
                await("independent verification") { !session.busy }
                main {
                    check(session.status == RdpStatus.CERTIFICATE && session.certificate == pin)
                    session.confirmPin()
                }
                await("manual pin") { !session.busy }
                main {
                    check(session.profile.pin == pin && !session.profile.followHost)
                    check(session.connection(profile).pin == pin)
                    owner.refresh(listOf(host))
                }
            }
            main {
                check(session.connection(profile).pin == pin && profile.address == "127.0.0.1")
                session.window = DesktopWindow(mode = DesktopMode.MAX)
                session.extended = true
                session.resize(1280, 800)
                session.start(profile, byteArrayOf(), remember = false, saved = false)
            }
            await("TLS") { session.status == RdpStatus.LIVE || !session.busy }
            main {
                check(session.status == RdpStatus.LIVE) { "Loopback TLS: " + session.status }
                check(session.destination == route) { "Unexpected desktop route" }
                val login = session.profile
                owner.refresh(listOf(host.copy(alias = "Relabeled", rdpFingerprint = "D".repeat(64))))
                check(session.host.label == "Relabeled" && session.profile == login && login.pin == pin)
                owner.refresh(listOf(host))
                activity.setContent {
                    BastionTheme {
                        Box {
                            CompositionLocalProvider(LocalContext provides terminalContext) {
                                TerminalFixture(directory, selected.longValue, owner.current != null, typed)
                            }
                            DesktopLayer(owner, activity)
                        }
                    }
                }
            }
            await("MAX keyboard focus and frame") {
                val view = session.view
                view != null && session.input.focused && view.isFocused && view.hasWindowFocus() &&
                    session.remote == (1280 to 800) && session.measurements != null &&
                    (view.getChildAt(0) as TextureView).isAvailable && terminal()?.isShown == true
            }
            val view = main { session.view!! }
            for (mode in listOf(DesktopMode.FULL, DesktopMode.MAX)) {
                main {
                    session.blur()
                    check(!session.input.focused)
                    session.window = session.window.copy(mode = mode)
                }
                await("$mode keyboard focus") { session.view === view && session.input.focused && view.isFocused }
            }
            // Switch the covered terminal between raw and Write. Both editors have deferred focus.
            for (tab in listOf(-2L, -1L)) {
                main { selected.longValue = tab }
                await("terminal $tab") { (terminal() == null) == (tab == -2L) }
                val beat = main { session.measurements }
                await("desktop heartbeat") { session.measurements !== beat }
                check(main { session.input.focused && view.isFocused }) { "Tab $tab stole desktop focus" }
            }
            val density = view.resources.displayMetrics.density
            val origin = IntArray(2)
            val frame = main {
                view.getLocationInWindow(origin)
                Viewport(view.width, view.height, 1280, 800)
            }
            val connection = main {
                val composing = view.onCreateInputConnection(EditorInfo())
                check(composing.setComposingText("v", 1))
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    check(activity.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_F8)))
                }
                check(!composing.commitText("v", 1))
                composing.closeConnection()
                view.onCreateInputConnection(EditorInfo()).apply {
                    check(setComposingText("q", 1) && setComposingText("qx", 1))
                    check(commitText("qz", 1) && finishComposingText())
                    check(deleteSurroundingText(1, 1))
                }
            }

            var start = 0L
            fun event(action: Int, x: Float, y: Float, button: Int = 0, mouse: Boolean = false) {
                main {
                    val now = SystemClock.uptimeMillis()
                    if (action == MotionEvent.ACTION_DOWN) start = now
                    val props = MotionEvent.PointerProperties().apply {
                        id = 0
                        toolType = if (mouse) MotionEvent.TOOL_TYPE_MOUSE else MotionEvent.TOOL_TYPE_FINGER
                    }
                    val point = MotionEvent.PointerCoords().apply {
                        this.x = origin[0] + x
                        this.y = origin[1] + y
                        pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
                        if (action == MotionEvent.ACTION_SCROLL) {
                            setAxisValue(MotionEvent.AXIS_VSCROLL, 1f)
                            setAxisValue(MotionEvent.AXIS_HSCROLL, -1f)
                        }
                    }
                    val source = if (mouse) InputDevice.SOURCE_MOUSE else InputDevice.SOURCE_TOUCHSCREEN
                    val event = MotionEvent.obtain(start, now, action, 1, arrayOf(props), arrayOf(point),
                        0, button, 1f, 1f, 0, 0, source, 0)
                    try {
                        val handled = if (action == MotionEvent.ACTION_SCROLL ||
                            action == MotionEvent.ACTION_HOVER_MOVE) activity.dispatchGenericMotionEvent(event)
                        else activity.dispatchTouchEvent(event)
                        check(handled) { "Unhandled action $action, mouse=$mouse" }
                    } finally { event.recycle() }
                }
            }
            fun tap(x: Float, y: Float, button: Int = 0) {
                event(MotionEvent.ACTION_DOWN, x, y, button, mouse = button != 0)
                SystemClock.sleep(40)
                event(MotionEvent.ACTION_UP, x, y, mouse = button != 0)
            }

            // First pill of the extended strip, measured relative to the real AndroidView.
            tap(24 * density, frame.height + 24 * density)
            val y = frame.top + 725.5f * frame.scale
            tap(frame.left + 705.5f * frame.scale, y)
            check(main { session.cursor == (705 to 725) }) { "Incorrect direct touch mapping" }
            val x = frame.left + 745.5f * frame.scale
            event(MotionEvent.ACTION_HOVER_MOVE, x, y, mouse = true)
            check(main { session.cursor == (745 to 725) }) { "Incorrect mouse mapping" }
            tap(x, y, MotionEvent.BUTTON_SECONDARY)
            tap(x, y, MotionEvent.BUTTON_TERTIARY)
            event(MotionEvent.ACTION_SCROLL, x, y, mouse = true)

            main { session.togglePointer() }
            val padX = frame.width * .35f
            val padY = frame.height * .5f
            fun swipe(hold: Boolean): Pair<Int, Int> {
                event(MotionEvent.ACTION_DOWN, padX, padY)
                if (hold) SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 125L)
                SystemClock.sleep(40)
                val end = padX + 30 * density
                event(MotionEvent.ACTION_MOVE, end, padY)
                SystemClock.sleep(50)
                event(MotionEvent.ACTION_UP, end, padY)
                return main { session.cursor!! }
            }
            val from = swipe(false)
            check(from.first > 745 && from.second == 725) { "Trackpad move $from" }
            tap(padX, padY)
            check(main { session.cursor == from })
            val to = swipe(true)
            check(to.first > from.first && to.second == 725) { "Trackpad drag $from to $to" }
            val prior = main {
                session.blur()
                check(!connection.commitText("stale", 1))
                connection.closeConnection()
                session.measurements
            }
            await("live after release") { session.status == RdpStatus.LIVE && session.measurements !== prior }
            main { session.window = DesktopWindow(mode = DesktopMode.FLOAT) }
            await("float") { (session.view?.width ?: 0) in 1 until frame.width && terminal()?.isShown == true }
            main {
                check(terminal()!!.requestFocus())
                session.window = session.window.copy(mode = DesktopMode.MAX)
            }
            await("maximize over editor") { session.view?.width == frame.width }
            instrumentation.waitForIdleSync()
            val raw = main {
                val editor = terminal()!!
                check(typed.isEmpty() && editor.isFocused && !session.input.focused)
                editor.onCreateInputConnection(EditorInfo()).also {
                    check(it.commitText("x", 1) && typed == listOf("x"))
                    selected.longValue = -2L
                }
            }
            await("tab swap") { terminal() == null }
            main {
                check(!raw.commitText("late", 1) && typed == listOf("x"))
                raw.closeConnection()
            }
            return "Route $route, MAX, terminal focus, keyboard, IME, Esc, touch, mouse, wheels, trackpad $from to $to"
        } finally {
            try {
                main { session.disconnect() }
                await("disconnect") { !session.busy }
            } finally {
                main {
                    owner.dismiss(session)
                    owner.viewModelScope.cancel()
                    activity.finishAndRemoveTask()
                }
                target.deleteSharedPreferences(directory.name)
                directory.deleteRecursively()
            }
        }
    }

    /** Negative fixture IDs bypass native rendering. Input is recorded and never executed. */
    @Composable
    private fun TerminalFixture(directory: File, selected: Long, visible: Boolean, typed: MutableList<String>) {
        val context = LocalContext.current
        val tabs = remember { listOf(-1L, -2L).map {
            TerminalTab(termId = it, title = "Test tab", kind = SessionKind.LOCAL)
        } }
        TerminalScreen(
            tabs = tabs, hosts = emptyList(), appearance = remember { DeckAppearance(context) },
            onCustomizeTab = { _, _, _ -> }, memory = remember { TerminalMemory(directory, KeystoreSealer) },
            memoryErrors = emptyMap(), connecting = emptySet(), onRetry = {}, onDesktop = {},
            desktopVisible = visible, onRecover = { _, _ -> }, onRetention = { _, _ -> },
            onMemory = { _, _ -> }, snapshots = emptyMap(), activeTermId = selected, renderTick = 0,
            fontSp = 12f, suggestions = emptyList(), macros = emptyList(), history = emptyList(),
            onSelectTab = {}, onCloseTab = {}, onNewLocalTab = {}, onNewTab = {}, onBackToDeck = {},
            onFontSpChange = {}, onGridResized = { _, _, _ -> },
            onSendBytes = { _, bytes -> typed.add(bytes.decodeToString()) }, onRequestComplete = {},
            onApplySuggestion = { _, _ -> }, onRunMacro = { _, _ -> }, onAddMacro = { _, _ -> },
            onDeleteMacro = {}, onRunHistory = { _, _ -> }, drafts = remember { mutableMapOf(-2L to "test") }
        )
    }
}
