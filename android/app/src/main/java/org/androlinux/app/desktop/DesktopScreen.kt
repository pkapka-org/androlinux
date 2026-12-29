package org.androlinux.app.desktop

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.androlinux.app.AndroLinuxApp
import org.androlinux.app.linux.LinuxSessionService
import org.androlinux.app.linux.ProotCommand
import java.io.File
import kotlin.concurrent.thread

private sealed interface DeskState {
    data class Starting(val note: String) : DeskState
    data object NeedsInstall : DeskState
    data class Installing(val log: String) : DeskState
    data object Running : DeskState
    data class Failed(val message: String) : DeskState
}

/**
 * The Linux desktop on the phone: Xfce drawn by Xvnc inside Linux, shown here over the
 * app's private socket. Touch is the mouse (GestureEngine), with haptics telling left and
 * right clicks apart, and a see-through keyboard on top. All of it follows
 * /etc/androlinux/input.conf, which people change from the terminal.
 */
@OptIn(ExperimentalComposeUiApi::class)
@SuppressLint("ClickableViewAccessibility")
@Composable
fun DesktopScreen(app: AndroLinuxApp, service: LinuxSessionService?, onExit: () -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val haptics = remember { Haptics(context) }
    val confFile = remember { File(app.paths.rootfs, "etc/androlinux/input.conf") }
    var config by remember { mutableStateOf(readConfig(confFile)) }
    val liveConfig = remember { arrayOf(config) }   // read by the gesture callbacks
    var state by remember { mutableStateOf<DeskState>(DeskState.Starting("Starting the desktop…")) }
    var keyboard by remember { mutableStateOf(false) }
    var banner by remember { mutableStateOf("") }
    var frame by remember { mutableIntStateOf(0) }
    var attempt by remember { mutableIntStateOf(0) }
    val view = remember { DesktopView() }
    val holder = remember { arrayOfNulls<Any>(2) }   // [RfbClient, Bitmap]
    var buttons by remember { mutableIntStateOf(0) }
    val heldKeys = remember { HeldKeys() }
    val focus = remember { FocusRequester() }

    fun rfb() = holder[0] as RfbClient?
    fun sendPointer(extra: Int = 0) = rfb()?.pointer(view.pointerX.toInt(), view.pointerY.toInt(), buttons or extra)

    // A real keyboard (USB-C, Bluetooth): every key goes to Linux, like on a laptop.
    fun hardwareKey(e: KeyEvent): Boolean {
        val c = rfb() ?: return false
        val native = e.nativeKeyEvent
        return when (native.action) {
            android.view.KeyEvent.ACTION_DOWN -> {
                val typed = native.getUnicodeChar(native.metaState and
                    (android.view.KeyEvent.META_SHIFT_MASK or android.view.KeyEvent.META_CAPS_LOCK_ON))
                val sym = heldKeys.down(native.keyCode, typed) ?: return false
                c.key(sym, true); true
            }
            android.view.KeyEvent.ACTION_UP -> {
                val sym = heldKeys.up(native.keyCode) ?: return false
                c.key(sym, false); true
            }
            else -> false
        }
    }

    // A real mouse: the pointer goes exactly where the mouse is; its buttons and wheel are used as they are.
    fun hardwareMouse(type: PointerEventType, x: Float, y: Float, androidButtons: Int, scrollY: Float) {
        view.moveTo(x, y)
        when (type) {
            PointerEventType.Scroll -> {
                val steps = if (scrollY < 0) 1 else if (scrollY > 0) -1 else 0
                if (steps != 0) { val bit = if (steps > 0) 8 else 16; sendPointer(bit); sendPointer() }
            }
            else -> {
                val now = HardwareKeys.mouseButtons(androidButtons)
                if (now != buttons) {
                    val pressed = now and buttons.inv()
                    if (pressed and 4 != 0) haptics.play(liveConfig[0].haptic("right-click"))
                    else if (pressed and 1 != 0) haptics.play(liveConfig[0].haptic("left-click"))
                }
                buttons = now
                sendPointer()
            }
        }
    }

    val engine = remember {
        GestureEngine(config, density, object : GestureEngine.Sink {
            override fun moveBy(dx: Float, dy: Float) { view.moveBy(dx, dy); sendPointer(); frame++ }
            override fun moveTo(x: Float, y: Float) { view.moveTo(x, y); sendPointer() }
            override fun savePointer() = view.save()
            override fun restorePointer() { view.restore(); sendPointer() }
            override fun button(button: Int, down: Boolean) {
                val bit = when (button) { 1 -> 1; 2 -> 2; else -> 4 }
                buttons = if (down) buttons or bit else buttons and bit.inv()
                sendPointer()
            }
            override fun wheel(steps: Int) {
                val bit = if (steps > 0) 8 else 16
                repeat(kotlin.math.abs(steps)) { sendPointer(bit); sendPointer() }
            }
            override fun zoom(factor: Float, focusX: Float, focusY: Float) { view.zoomBy(factor, focusX, focusY); frame++ }
            override fun toggleKeyboard() { keyboard = !keyboard }
            override fun keys(combo: KeyCombo) { rfb()?.combo(combo) }
            override fun run(command: String) { service?.runInLinux(command) }
            override fun haptic(event: String) = haptics.play(liveConfig[0].haptic(event))
        })
    }

    // Landscape, full screen, while the desktop is shown.
    DisposableEffect(Unit) {
        val activity = context as Activity
        val before = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = before
            (holder[0] as RfbClient?)?.let { c -> heldKeys.releaseAll().forEach { c.key(it, false) }; c.close() }
            holder[0] = null
        }
    }

    // Pick up settings changed from the terminal.
    LaunchedEffect(Unit) {
        var stamp = confFile.lastModified()
        while (isActive) {
            delay(1500)
            val now = confFile.lastModified()
            if (now != stamp) {
                stamp = now
                config = readConfig(confFile)
                liveConfig[0] = config
                engine.config = config
                banner = if (config.problems.isEmpty()) "Touch settings updated"
                else "input.conf: ${config.problems.first()} (ignored)"
            }
        }
    }
    LaunchedEffect(banner) { if (banner.isNotEmpty()) { delay(4000); banner = "" } }

    // Long press and delayed taps need a clock.
    LaunchedEffect(Unit) {
        while (isActive) { delay(40); engine.timer(SystemClock.uptimeMillis()) }
    }

    // Start the desktop inside Linux and connect to it.
    LaunchedEffect(service, attempt) {
        val svc = service ?: return@LaunchedEffect
        if (state is DeskState.Installing) return@LaunchedEffect
        state = DeskState.Starting("Starting the desktop…")
        val metrics = context.resources.displayMetrics
        val (w, h) = config.desktopSize ?: autoDesktopSize(metrics.widthPixels, metrics.heightPixels)
        val result = withContext(Dispatchers.IO) { startAndConnect(svc, w, h, config.dpi) }
        when (result) {
            is Connect.Ok -> {
                val main = Handler(Looper.getMainLooper())
                val bitmap = arrayOfNulls<Bitmap>(1)
                val client = result.client
                holder[0] = client
                state = DeskState.Running
                main.postDelayed({ runCatching { focus.requestFocus() } }, 300)
                thread(name = "rfb-reader", isDaemon = true) {
                    client.run()
                }
                result.listener.onFrameReady = {
                    main.post {
                        val c = holder[0] as RfbClient? ?: return@post
                        var bmp = bitmap[0]
                        if (bmp == null || bmp.width != c.width || bmp.height != c.height) {
                            bmp = Bitmap.createBitmap(c.width, c.height, Bitmap.Config.ARGB_8888)
                            bitmap[0] = bmp
                            holder[1] = bmp
                        }
                        bmp!!.setPixels(c.pixels, 0, c.width, 0, 0, c.width, c.height)
                        frame++
                    }
                }
                result.listener.onBellRing = { main.post { haptics.play(config.haptic("bell")) } }
                result.listener.onCut = { text ->
                    main.post {
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("Linux", text))
                    }
                }
                result.listener.onEnd = { err ->
                    main.post {
                        if (holder[0] === client) {
                            holder[0] = null
                            state = DeskState.Failed("The desktop stopped${err?.message?.let { ": $it" } ?: "."}\n\n${svc.desktopOutput()}")
                        }
                    }
                }
                result.listener.ready()
            }
            Connect.NotInstalled -> state = DeskState.NeedsInstall
            is Connect.Error -> state = DeskState.Failed(result.message)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when (val s = state) {
            DeskState.Running -> {
                Canvas(
                    Modifier.fillMaxSize()
                        .onSizeChanged {
                            val c = holder[0] as RfbClient?
                            view.layout(it.width.toFloat(), it.height.toFloat(), c?.width ?: 1, c?.height ?: 1)
                            frame++
                        }
                        .focusRequester(focus)
                        .focusable()
                        .onPreviewKeyEvent { hardwareKey(it) }
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull() ?: continue
                                    if (ch.type != PointerType.Mouse) continue
                                    hardwareMouse(ev.type, ch.position.x, ch.position.y,
                                        (if (ev.buttons.isPrimaryPressed) MotionEvent.BUTTON_PRIMARY else 0) or
                                            (if (ev.buttons.isSecondaryPressed) MotionEvent.BUTTON_SECONDARY else 0) or
                                            (if (ev.buttons.isTertiaryPressed) MotionEvent.BUTTON_TERTIARY else 0),
                                        ch.scrollDelta.y)
                                    ev.changes.forEach { it.consume() }
                                }
                            }
                        }
                        .pointerInteropFilter { e -> if (!isMouse(e)) feed(engine, e); true },
                ) {
                    @Suppress("UNUSED_EXPRESSION") frame
                    val bmp = holder[1] as Bitmap? ?: return@Canvas
                    if (view.deskW != bmp.width || view.deskH != bmp.height) view.layout(size.width, size.height, bmp.width, bmp.height)
                    drawImage(
                        bmp.asImageBitmap(),
                        dstOffset = IntOffset(view.offsetX.toInt(), view.offsetY.toInt()),
                        dstSize = IntSize((bmp.width * view.scale).toInt(), (bmp.height * view.scale).toInt()),
                        filterQuality = if (view.scale < 1.5f) FilterQuality.Medium else FilterQuality.None,
                    )
                }
                if (keyboard) {
                    DesktopKeyboard(
                        opacity = config.keyboardOpacity,
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .fillMaxHeight(config.keyboardHeight),
                        onType = { mods, sym ->
                            rfb()?.let { c -> mods.forEach { c.key(it, true) }; c.key(sym, true); c.key(sym, false); mods.asReversed().forEach { c.key(it, false) } }
                        },
                        onKeyHaptic = { haptics.play(config.haptic("key")) },
                        onHide = { keyboard = false; haptics.play(config.haptic("keyboard")) },
                    )
                }
                Row(Modifier.align(Alignment.TopEnd).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmallButton(onClick = { keyboard = !keyboard; haptics.play(config.haptic("keyboard")) }, label = "Keyboard") {
                        Icon(Icons.Filled.Keyboard, "Keyboard", tint = Color.White)
                    }
                    SmallButton(onClick = onExit, label = "Back") { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
                }
            }
            is DeskState.Starting -> Message {
                CircularProgressIndicator()
                Text(s.note, color = Color.White)
                Text("The first start takes a little while.", color = Color.Gray, fontSize = 13.sp)
            }
            DeskState.NeedsInstall -> Message {
                Text("The desktop isn't installed yet.", color = Color.White, fontSize = 20.sp)
                Text("It's a big download (about 400 MB) — Wi-Fi is best.", color = Color.Gray)
                Button(onClick = {
                    val svc = service ?: return@Button
                    state = DeskState.Installing("")
                    thread(isDaemon = true) {
                        val p = svc.startLinuxProcess(ProotCommand.build(app.paths, listOf("/usr/local/bin/androlinux-pack", "install", "desktop")))
                        val main = Handler(Looper.getMainLooper())
                        var log = ""
                        p.inputStream.bufferedReader().forEachLine { line ->
                            log = (log + line + "\n").takeLast(4000)
                            val shown = log
                            main.post { state = DeskState.Installing(shown) }
                        }
                        val code = p.waitFor()
                        main.post {
                            state = if (code == 0) DeskState.Starting("Installed. Starting the desktop…")
                            else DeskState.Failed("Installing the desktop failed (code $code).\n\n$log")
                            if (code == 0) attempt++
                        }
                    }
                }) { Text("Install the desktop") }
                OutlinedButton(onClick = onExit) { Text("Not now") }
            }
            is DeskState.Installing -> Message {
                CircularProgressIndicator()
                Text("Installing the desktop…", color = Color.White)
                Text(s.log.takeLast(1200), color = Color.Gray, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()))
            }
            is DeskState.Failed -> Message {
                Text(s.message.take(1500), color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                Button(onClick = { service?.stopDesktop(); attempt++ }) { Text("Try again") }
                OutlinedButton(onClick = onExit) { Text("Back") }
            }
        }
        if (banner.isNotEmpty()) {
            Text(banner, color = Color.White, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(8.dp)
                    .background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(horizontal = 12.dp, vertical = 4.dp))
        }
    }
}

@Composable
private fun SmallButton(onClick: () -> Unit, label: String, content: @Composable () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(40.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f))
        .semantics { contentDescription = label }) {
        content()
    }
}

@Composable
private fun Message(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) { content() }
}

private fun isMouse(e: MotionEvent) = e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE

private fun feed(engine: GestureEngine, e: MotionEvent) {
    val t = e.eventTime
    when (e.actionMasked) {
        MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
            val i = e.actionIndex
            engine.down(e.getPointerId(i), e.getX(i), e.getY(i), t)
        }
        MotionEvent.ACTION_MOVE -> for (i in 0 until e.pointerCount) engine.move(e.getPointerId(i), e.getX(i), e.getY(i), t)
        MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> engine.up(e.getPointerId(e.actionIndex), t)
        MotionEvent.ACTION_CANCEL -> engine.cancel()
    }
}

private fun readConfig(file: File): InputConfig =
    runCatching { InputConfig.parse(file.readText()) }.getOrDefault(InputConfig.DEFAULT)

/** Listener that holds events until the screen is ready to draw them. */
private class Bridge : RfbClient.Listener {
    var onFrameReady: () -> Unit = {}
    var onBellRing: () -> Unit = {}
    var onCut: (String) -> Unit = {}
    var onEnd: (Throwable?) -> Unit = {}
    @Volatile private var isReady = false
    fun ready() { isReady = true; onFrameReady() }
    override fun onFrame() { if (isReady) onFrameReady() }
    override fun onBell() = onBellRing()
    override fun onClipboard(text: String) = onCut(text)
    override fun onClosed(error: Throwable?) = onEnd(error)
}

private sealed interface Connect {
    class Ok(val client: RfbClient, val listener: Bridge) : Connect
    data object NotInstalled : Connect
    class Error(val message: String) : Connect
}

/** Start androlinux-desktop (if needed), wait for its socket, and say hello over VNC. */
private fun startAndConnect(svc: LinuxSessionService, w: Int, h: Int, dpi: Int): Connect {
    val sock = svc.desktopSocket
    val alreadyRunning = svc.desktopProcess != null && sock.exists()
    val process = svc.startDesktop(w, h, dpi)
    val deadline = SystemClock.uptimeMillis() + 120_000
    var lastError: Exception? = null
    while (SystemClock.uptimeMillis() < deadline) {
        if (!process.isAlive) {
            val code = process.exitValue()
            return if (code == 3) Connect.NotInstalled
            else Connect.Error("The desktop didn't start (code $code).\n\n${svc.desktopOutput()}")
        }
        if (sock.exists()) {
            try {
                val s = LocalSocket()
                s.connect(LocalSocketAddress(sock.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
                val bridge = Bridge()
                val client = RfbClient(s.inputStream, s.outputStream, bridge)
                client.handshake()
                return Connect.Ok(client, bridge)
            } catch (e: Exception) {
                lastError = e
            }
        }
        Thread.sleep(if (alreadyRunning) 100 else 500)
    }
    return Connect.Error("The desktop didn't answer in time (${lastError?.message ?: "no socket"}).\n\n${svc.desktopOutput()}")
}
