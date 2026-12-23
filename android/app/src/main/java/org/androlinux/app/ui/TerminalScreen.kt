package org.androlinux.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import org.androlinux.app.linux.ProotCommand

/** A full terminal into the Linux world (real PTY, colours, keyboard). */
@Composable
fun TerminalScreen(spec: ProotCommand.Spec, cwd: String, onExit: () -> Unit) {
    val context = LocalContext.current
    val holder = remember { arrayOfNulls<TerminalView>(1) }
    val client = remember { TerminalClient(context, holder, onExit) }
    val session = remember {
        val env = spec.env.map { (k, v) -> "$k=$v" }.toTypedArray()
        TerminalSession(spec.argv[0], cwd, spec.argv.toTypedArray(), env, 3000, client)
    }
    DisposableEffect(Unit) { onDispose { session.finishIfRunning() } }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            TerminalView(ctx, null).apply {
                holder[0] = this
                setTerminalViewClient(client)
                setTextSize(28)
                isFocusable = true
                isFocusableInTouchMode = true
                attachSession(session)
                requestFocus()
            }
        },
    )
}

private class TerminalClient(
    private val context: Context,
    private val view: Array<TerminalView?>,
    private val onExit: () -> Unit,
) : TerminalSessionClient, TerminalViewClient {
    private var fontSize = 28

    // --- TerminalSessionClient ---
    override fun onTextChanged(changedSession: TerminalSession) { view[0]?.onScreenUpdated() }
    override fun onTitleChanged(changedSession: TerminalSession) {}
    override fun onSessionFinished(finishedSession: TerminalSession) = onExit()
    override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("AndroLinux", text ?: ""))
    }
    override fun onPasteTextFromClipboard(session: TerminalSession?) {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip ?: return
        val text = clip.getItemAt(0)?.coerceToText(context)?.toString() ?: return
        session?.emulator?.paste(text)
    }
    override fun onBell(session: TerminalSession) {}
    override fun onColorsChanged(session: TerminalSession) {}
    override fun onTerminalCursorStateChange(state: Boolean) {}
    override fun getTerminalCursorStyle(): Int? = null

    // --- TerminalViewClient ---
    override fun onScale(scale: Float): Float {
        if (scale < 0.9f || scale > 1.1f) {
            fontSize = (fontSize * scale).toInt().coerceIn(14, 72)
            view[0]?.setTextSize(fontSize)
            return 1.0f
        }
        return scale
    }
    override fun onSingleTapUp(e: MotionEvent?) {
        val v = view[0] ?: return
        v.requestFocus()
        context.getSystemService(InputMethodManager::class.java).showSoftInput(v, 0)
    }
    override fun shouldBackButtonBeMappedToEscape() = false
    override fun shouldEnforceCharBasedInput() = true
    override fun shouldUseCtrlSpaceWorkaround() = false
    override fun isTerminalViewSelected() = true
    override fun copyModeChanged(copyMode: Boolean) {}
    override fun onKeyDown(keyCode: Int, e: KeyEvent?, session: TerminalSession?) = false
    override fun onKeyUp(keyCode: Int, e: KeyEvent?) = false
    override fun onLongPress(event: MotionEvent?) = false
    override fun readControlKey() = false
    override fun readAltKey() = false
    override fun readShiftKey() = false
    override fun readFnKey() = false
    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?) = false
    override fun onEmulatorSet() {}

    // --- logging (both interfaces) ---
    override fun logError(tag: String?, message: String?) { android.util.Log.e(tag, message ?: "") }
    override fun logWarn(tag: String?, message: String?) { android.util.Log.w(tag, message ?: "") }
    override fun logInfo(tag: String?, message: String?) { android.util.Log.i(tag, message ?: "") }
    override fun logDebug(tag: String?, message: String?) { android.util.Log.d(tag, message ?: "") }
    override fun logVerbose(tag: String?, message: String?) { android.util.Log.v(tag, message ?: "") }
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
        android.util.Log.e(tag, message, e)
    }
    override fun logStackTrace(tag: String?, e: Exception?) { android.util.Log.e(tag, "error", e) }
}
