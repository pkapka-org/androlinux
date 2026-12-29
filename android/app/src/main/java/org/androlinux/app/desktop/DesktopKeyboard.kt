package org.androlinux.app.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The see-through keyboard: drawn over the desktop at keyboard.opacity, so the windows
 * underneath stay visible while typing. Has the keys a desktop needs and a phone keyboard
 * lacks: Esc, Tab, Ctrl, Alt, Super (the Windows key) and arrows.
 */
@Composable
fun DesktopKeyboard(
    opacity: Float,
    modifier: Modifier = Modifier,
    /** Press one key while holding [modifiers] (keysyms). */
    onType: (modifiers: List<Int>, keysym: Int) -> Unit,
    onKeyHaptic: () -> Unit,
    onHide: () -> Unit,
) {
    var shift by remember { mutableStateOf(false) }
    var capsLock by remember { mutableStateOf(false) }
    var lastShiftTap by remember { mutableStateOf(0L) }
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var superKey by remember { mutableStateOf(false) }
    var symbols by remember { mutableStateOf(false) }

    fun mods() = buildList {
        if (ctrl) add(Keysym.CTRL); if (alt) add(Keysym.ALT); if (superKey) add(Keysym.SUPER)
    }
    fun afterKey() { ctrl = false; alt = false; superKey = false; if (!capsLock) shift = false }

    fun typeChar(c: String) {
        val upper = shift || capsLock
        val text = if (upper) SHIFTED[c] ?: c.uppercase() else c
        // With Ctrl/Alt/Super held, send the plain letter (ctrl+c, not ctrl+C).
        val cp = if (mods().isNotEmpty()) c.codePointAt(0) else text.codePointAt(0)
        onType(mods(), Keysym.forChar(cp))
        afterKey()
    }
    fun typeSym(sym: Int) { onType(mods() + if (shift || capsLock) listOf(Keysym.SHIFT) else emptyList(), sym); afterKey() }

    val keyColor = Color.White.copy(alpha = (opacity * 0.45f).coerceIn(0.05f, 0.6f))
    val activeColor = Color(0xFF4FC3F7).copy(alpha = (opacity + 0.25f).coerceAtMost(1f))
    val label = TextStyle(
        color = Color.White.copy(alpha = (0.55f + opacity).coerceAtMost(1f)), fontSize = 17.sp, fontWeight = FontWeight.Medium,
        shadow = Shadow(Color.Black, Offset(1.5f, 1.5f), 4f),
    )

    @Composable
    fun RowScope.Key(text: String, weight: Float = 1f, active: Boolean = false, repeat: Boolean = false, onPress: () -> Unit) {
        val scope = rememberCoroutineScope()
        Box(
            Modifier.weight(weight).fillMaxHeight().padding(2.dp).clip(RoundedCornerShape(6.dp))
                .background(if (active) activeColor else keyColor)
                .pointerInput(text, repeat) {
                    awaitEachGesture {
                        awaitFirstDown().consume()
                        onKeyHaptic(); onPress()
                        var job: Job? = null
                        if (repeat) job = scope.launch { delay(400); while (true) { onPress(); delay(55) } }
                        waitForUpOrCancellation()?.consume()
                        job?.cancel()
                    }
                },
            contentAlignment = Alignment.Center,
        ) { Text(text, style = label) }
    }

    @Composable
    fun ColumnScope.CharRow(chars: String, lead: (@Composable RowScope.() -> Unit)? = null, tail: (@Composable RowScope.() -> Unit)? = null) {
        Row(Modifier.fillMaxWidth().weight(1f)) {
            lead?.invoke(this)
            chars.forEach { ch ->
                val c = ch.toString()
                val shown = if (shift || capsLock) SHIFTED[c] ?: c.uppercase() else c
                Key(shown) { typeChar(c) }
            }
            tail?.invoke(this)
        }
    }

    Column(
        modifier.fillMaxWidth().background(Color.Black.copy(alpha = opacity * 0.35f)).padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        Row(Modifier.fillMaxWidth().weight(1f)) {
            Key("Esc") { typeSym(Keysym.ESC) }
            Key("Tab") { typeSym(Keysym.TAB) }
            Key("Ctrl", active = ctrl) { ctrl = !ctrl }
            Key("Alt", active = alt) { alt = !alt }
            Key("❖", active = superKey) { superKey = !superKey }
            Key("←", repeat = true) { typeSym(Keysym.LEFT) }
            Key("↑", repeat = true) { typeSym(Keysym.UP) }
            Key("↓", repeat = true) { typeSym(Keysym.DOWN) }
            Key("→", repeat = true) { typeSym(Keysym.RIGHT) }
            Key("Del", repeat = true) { typeSym(Keysym.DELETE) }
        }
        CharRow("1234567890")
        if (!symbols) {
            CharRow("qwertyuiop")
            CharRow("asdfghjkl'")
        } else {
            CharRow("-=[]\\;`/~|")
            CharRow("!@#$%^&*()")
        }
        CharRow(
            if (symbols) "_+{}:\"<" else "zxcvbnm",
            lead = {
                Key(if (capsLock) "⇪" else "⇧", weight = 1.5f, active = shift || capsLock) {
                    val now = System.currentTimeMillis()
                    if (now - lastShiftTap < 350) { capsLock = !capsLock; shift = capsLock } else { shift = !shift; if (!shift) capsLock = false }
                    lastShiftTap = now
                }
            },
            tail = { Key("⌫", weight = 1.5f, repeat = true) { typeSym(Keysym.BACKSPACE) } },
        )
        Row(Modifier.fillMaxWidth().weight(1f)) {
            Key(if (symbols) "abc" else "?123", weight = 1.5f, active = symbols) { symbols = !symbols }
            Key(",") { typeChar(",") }
            Key("space", weight = 4.5f, repeat = true) { typeChar(" ") }
            Key(".") { typeChar(".") }
            Key(if (symbols) ">" else "?") { typeChar(if (symbols) ">" else "?") }
            Key("Enter", weight = 2f) { typeSym(Keysym.ENTER) }
            Key("⌄", weight = 1.2f) { onHide() }
        }
    }
}

/** What the Shift key turns each key into (US layout). */
private val SHIFTED = mapOf(
    "1" to "!", "2" to "@", "3" to "#", "4" to "$", "5" to "%", "6" to "^", "7" to "&", "8" to "*",
    "9" to "(", "0" to ")", "'" to "\"", "-" to "_", "=" to "+", "[" to "{", "]" to "}", "\\" to "|",
    ";" to ":", "`" to "~", "/" to "?", "," to "<", "." to ">",
)
