package com.bastion.app.rdp

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.bastion.app.ui.theme.*
import kotlinx.coroutines.delay

@Composable
internal fun DesktopLayer(sessions: DesktopSessions, activity: Activity) {
    if (sessions.items.isEmpty()) return
    val current = sessions.current
    val full = current?.window?.mode == DesktopMode.FULL
    val keyboard = LocalSoftwareKeyboardController.current
    val window = activity.window
    val secure = current != null
    DisposableEffect(window,secure) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val previous = window.attributes.flags and flag != 0
        if (secure) window.addFlags(flag)
        onDispose { if (secure && !previous) window.clearFlags(flag) }
    }
    DisposableEffect(window,full) {
        val controller = WindowCompat.getInsetsController(window,window.decorView)
        val previous = controller.systemBarsBehavior
        if (full) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (full) {
                controller.show(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior = previous
            }
        }
    }
    BackHandler(current != null) {
        keyboard?.hide()
        current?.let {
            if (it.window.mode == DesktopMode.FULL) it.window = it.window.copy(mode=DesktopMode.MAX)
            else it.minimize()
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().then(
        if (full) Modifier.displayCutoutPadding() else Modifier.safeDrawingPadding()
    ).imePadding()) {
        val w = maxWidth.value
        val h = maxHeight.value
        if (current == null || current.window.mode == DesktopMode.FLOAT) {
            Row(Modifier.align(Alignment.BottomEnd).padding(end=8.dp,bottom=108.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                sessions.items.filter { it.window.mode == DesktopMode.MINI }.forEach { item ->
                    BastionPill("RDP · " + item.host.label.take(20),
                        selected = item.status == RdpStatus.LIVE, onClick = { sessions.open(item.host) })
                }
            }
        }
        if (current != null) key(current) {
            val rect = current.window.visible(w,h,current.status != RdpStatus.LIVE)
            val floating = current.window.mode == DesktopMode.FLOAT
            val rim = if (floating) Modifier.blackGlass(edge = GlassEdge.Panel) else Modifier.background(Color.Black)
            Box(Modifier.offset(rect.x.dp,rect.y.dp).size(rect.w.dp,rect.h.dp)
                .onGloballyPositioned { current.frame = it.boundsInWindow() }
                .then(rim).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }) {
                Column(Modifier.fillMaxSize().padding(if (floating) 7.dp else 0.dp)) {
                    Title(current, sessions, w, h, compact = rect.w < 400f)
                    Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black)) {
                        when (current.status) {
                            RdpStatus.LIVE -> if (sessions.foreground) RemoteContent(current)
                            RdpStatus.SETUP -> DesktopLogin(current,activity)
                            else -> DesktopMessage(current)
                        }
                    }
                }
                if (floating) {
                    for ((edge, align) in handles) {
                        val size = when (edge) {
                            "t","b" -> Modifier.fillMaxWidth().height(8.dp)
                            "l","r" -> Modifier.fillMaxHeight().width(8.dp)
                            else -> Modifier.size(17.dp)
                        }
                        Box(Modifier.align(align).then(size).dragWindow(current,edge,w,h))
                    }
                    Icon(Icons.Outlined.OpenInFull,null,Modifier.size(12.dp).align(Alignment.BottomEnd),
                        tint=BastionColors.Steel400)
                }
            }
        }
    }
}

private val handles = listOf("l" to Alignment.CenterStart,"r" to Alignment.CenterEnd,
    "t" to Alignment.TopCenter,"b" to Alignment.BottomCenter,"tl" to Alignment.TopStart,
    "tr" to Alignment.TopEnd,"bl" to Alignment.BottomStart,"br" to Alignment.BottomEnd)

private fun Modifier.dragWindow(session: DesktopSession, edge: String, width: Float, height: Float) =
    pointerInput(session,edge,width,height,session.status == RdpStatus.LIVE) {
        var origin: Bounds? = null
        var total = Offset.Zero
        detectDragGestures(onDragStart = {
            origin = session.window.visible(width,height,session.status != RdpStatus.LIVE)
            total = Offset.Zero
            session.blur()
        }, onDragEnd = {
            if (edge.isEmpty() && (origin?.y ?: height) + total.y <= 4f) {
                session.window = DesktopWindow(origin,DesktopMode.MAX)
            }
        }) { change, delta ->
            change.consume()
            total += delta / density
            origin?.let { session.window = DesktopWindow(it.drag(total.x,total.y,edge,width,height)) }
        }
    }

@Composable
private fun Tool(icon: ImageVector, label: String, selected: Boolean = false, action: () -> Unit) {
    IconButton(onClick=action, modifier=Modifier.size(48.dp)) {
        Icon(icon,label,Modifier.size(21.dp),
            tint=if (selected) BastionColors.StatusOnline else BastionColors.Bone)
    }
}

@Composable
private fun Title(session: DesktopSession, sessions: DesktopSessions, width: Float, height: Float, compact: Boolean) {
    val mode = session.window.mode
    val live = session.status == RdpStatus.LIVE
    val keyboard = LocalSoftwareKeyboardController.current
    var menu by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val maximize = mode == DesktopMode.FLOAT
    fun switchWindow() {
        session.window = if (maximize) session.window.copy(mode=DesktopMode.MAX) else session.window.restore()
    }
    if (help) GlassAlertDialog({ help=false }, { Text("Desktop gestures") }, {
        Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text("Direct touch",style=BastionType.Heading)
            Text("Tap to click, drag to select, or hold for a right-click.")
            Text("Trackpad",style=BastionType.Heading)
            Text("Slide to move the pointer. Tap to click or hold and move to drag.")
            Text("Two fingers",style=BastionType.Heading)
            Text("Tap for a right-click. Slide to scroll, pinch to zoom, or slide while zoomed to pan.")
        }
    }, { TextButton(onClick={ help=false }) { Text("Done") } })
    Row(Modifier.fillMaxWidth().height(48.dp).glassSeam(atTop=false),
        verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).fillMaxHeight().then(
            if (mode == DesktopMode.FLOAT) Modifier.dragWindow(session,"",width,height) else Modifier
        ).padding(start=6.dp), verticalAlignment=Alignment.CenterVertically) {
            Icon(Icons.Outlined.DesktopWindows,null,Modifier.size(16.dp),
                tint=if (live) BastionColors.StatusOnline else BastionColors.Steel300)
            Spacer(Modifier.width(6.dp))
            Text(session.host.label,style=BastionType.Label,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
        if (live) {
            Tool(if (session.trackpad) Icons.Outlined.Mouse else Icons.Outlined.TouchApp,
                if (session.trackpad) "Switch to direct touch" else "Switch to trackpad", session.trackpad) {
                session.togglePointer()
                val tip = if (session.trackpad) "Trackpad · slide to point, hold and move to drag"
                    else "Direct touch · tap to click, hold to right-click"
                android.widget.Toast.makeText(context,tip,android.widget.Toast.LENGTH_SHORT).show()
            }
            Tool(Icons.Outlined.Keyboard,"Show remote keyboard") { session.view?.keyboard() }
        }
        Box {
            Tool(Icons.Outlined.MoreVert,"Desktop options") { menu = true }
            DropdownMenu(menu,{ menu=false },containerColor=BastionColors.Void) {
                fun toggle() { menu=false; keyboard?.hide(); session.blur() }
                if (live && compact) DropdownMenuItem({ Text(if (maximize) "Maximize" else "Float window") },
                    { toggle(); switchWindow() })
                DropdownMenuItem({ Text(if (mode==DesktopMode.FULL) "Exit fullscreen" else "Fullscreen") }, {
                    toggle()
                    session.window = if (mode==DesktopMode.FULL) session.window.copy(mode=DesktopMode.MAX)
                        else session.window.copy(mode=DesktopMode.FULL)
                })
                if (live) {
                    DropdownMenuItem({ Text(if (session.extended) "Hide keys" else "Extended keys") },
                        { menu=false; session.extended = !session.extended })
                    DropdownMenuItem({ Text("Gesture guide") }, { menu=false; help=true })
                    DropdownMenuItem({ Text("Reset zoom") }, { menu=false; session.view?.resetZoom() })
                    DropdownMenuItem({ Text(if (session.diagnostics) "Hide diagnostics" else "Diagnostics") },
                        { menu=false; session.diagnostics = !session.diagnostics })
                    DropdownMenuItem({ Text("Disconnect") }, { toggle(); session.disconnect() })
                }
            }
        }
        Tool(Icons.Outlined.Remove,"Minimize desktop") { keyboard?.hide(); session.minimize() }
        if (!live || !compact) Tool(if (maximize) Icons.Outlined.CropSquare else Icons.Outlined.FilterNone,
            if (maximize) "Maximize desktop" else "Float desktop") { switchWindow() }
        Tool(Icons.Outlined.Close,"Disconnect and close desktop") {
            keyboard?.hide()
            sessions.dismiss(session)
        }
    }
}

@Composable
private fun RemoteContent(session: DesktopSession) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val ime = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    // Maximizing or entering fullscreen can keep the same AndroidView after the menu blurs it.
    LaunchedEffect(session.window.mode) { session.view?.focusForWindowMode() }
    LaunchedEffect(size,ime) {
        if (size != IntSize.Zero && !ime) {
            delay(300)
            session.resize(size.width,size.height)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().weight(1f).onSizeChanged { size=it }) {
            AndroidView(factory={ DesktopView(it,session) }, modifier=Modifier.fillMaxSize(),
                update={ it.update(session.remote) })
            if (session.diagnostics) {
                val m = session.measurements
                Text(buildString {
                    append("${session.remote.first}×${session.remote.second}")
                    if (m != null) {
                        append(" · " + m.pipeline)
                        if (m.decoder.isNotEmpty()) append(" · " + m.decoder)
                        append("\n${m.fps} fps · ${m.kib} KiB/s · ${m.seconds}s · retries ${session.retryCount}")
                    }
                },style=BastionType.TermSm,modifier=Modifier.background(Color.Black).padding(5.dp))
            }
        }
        if (session.extended || ime) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .padding(horizontal=4.dp),
            horizontalArrangement=Arrangement.spacedBy(5.dp)) {
            shortcuts.forEach { (name,scan) ->
                BastionPill(name,Modifier.sizeIn(minWidth=48.dp,minHeight=48.dp).focusProperties { canFocus=false }
                    .semantics {
                        role = Role.Button
                        contentDescription = "Send " + shortcutLabel(name) + " to desktop"
                    },
                    onClick={ session.view?.shortcut(*scan) })
            }
        }
    }
}

private fun shortcutLabel(name: String) = when (name) {
    "←" -> "left arrow"
    "↑" -> "up arrow"
    "↓" -> "down arrow"
    "→" -> "right arrow"
    "Esc" -> "Escape"
    "Win" -> "Windows key"
    "PgUp" -> "Page Up"
    "PgDn" -> "Page Down"
    else -> name.replace("Ctrl","Control").replace("Del","Delete").replace("+"," plus ")
}

private val shortcuts = listOf(
    "Esc" to intArrayOf(1), "Tab" to intArrayOf(15), "Win" to intArrayOf(0x15b),
    "←" to intArrayOf(0x14b), "↑" to intArrayOf(0x148), "↓" to intArrayOf(0x150), "→" to intArrayOf(0x14d),
    "Alt+Tab" to intArrayOf(56,15), "Ctrl+C" to intArrayOf(29,46), "Ctrl+V" to intArrayOf(29,47),
    "Ctrl+Z" to intArrayOf(29,44), "Ctrl+A" to intArrayOf(29,30), "Ctrl+S" to intArrayOf(29,31),
    "Home" to intArrayOf(0x147), "End" to intArrayOf(0x14f), "Del" to intArrayOf(0x153),
    "PgUp" to intArrayOf(0x149), "PgDn" to intArrayOf(0x151), "Ctrl+Alt+Del" to intArrayOf(29,56,0x153)
) + (1..12).map { "F$it" to intArrayOf(if (it <= 10) 58+it else 76+it) }
