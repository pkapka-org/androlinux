package org.androlinux.app.desktop

/**
 * Touch, gesture, haptic and keyboard settings, read from /etc/androlinux/input.conf
 * inside Linux. People change them from the terminal (`sudo hoodfit input set KEY VALUE`)
 * and share the file. hoodfit/hoodfit/input.py holds the same rules; the unit tests read
 * the file shipped in the Linux image, so the two stay in step.
 *
 * A bad line is skipped (and reported) instead of failing: a typo must never leave a
 * child without a working mouse.
 */
data class InputConfig(val values: Map<String, String>, val problems: List<String> = emptyList()) {

    operator fun get(key: String): String = values[key] ?: DEFAULTS.getValue(key)

    val desktopSize: Pair<Int, Int>? get() =
        SIZE_RE.matchEntire(this["desktop.size"])?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
    val dpi: Int get() = this["desktop.dpi"].toInt()
    val directMouse: Boolean get() = this["mouse.mode"] == "direct"
    val mouseSpeed: Float get() = this["mouse.speed"].toFloat()
    val keyboardOpacity: Float get() = this["keyboard.opacity"].toFloat()
    val keyboardHeight: Float get() = this["keyboard.height"].toFloat()

    fun gesture(name: String): Action = Action.parse(this["gesture.$name"])
    fun haptic(event: String): String = this["haptic.$event"]

    /** What a gesture does. */
    sealed interface Action {
        data class Click(val button: Int, val times: Int = 1) : Action
        data object Drag : Action
        data object Keyboard : Action
        data object None : Action
        data class Keys(val combo: KeyCombo) : Action
        data class Run(val command: String) : Action

        companion object {
            fun parse(v: String): Action = when {
                v == "left-click" -> Click(1)
                v == "middle-click" -> Click(2)
                v == "right-click" -> Click(3)
                v == "double-click" -> Click(1, 2)
                v == "drag" -> Drag
                v == "keyboard" -> Keyboard
                v.startsWith("key:") -> KeyCombo.parse(v.removePrefix("key:"))?.let { Keys(it) } ?: None
                v.startsWith("run:") -> Run(v.removePrefix("run:").trim())
                else -> None
            }
        }
    }

    companion object {
        val GESTURES = listOf(
            "tap", "double-tap", "long-press", "swipe-left", "swipe-right", "swipe-up", "swipe-down",
            "two-finger-tap", "three-finger-tap",
        )
        val HAPTICS = listOf("none", "tick", "click", "double", "heavy")
        private val SIMPLE = listOf("left-click", "right-click", "middle-click", "double-click", "drag", "keyboard", "none")
        private val SIZE_RE = Regex("""(\d+)x(\d+)""")

        val DEFAULTS: Map<String, String> = linkedMapOf(
            "desktop.size" to "auto",
            "desktop.dpi" to "96",
            "mouse.mode" to "touchpad",
            "mouse.speed" to "1.5",
            "keyboard.opacity" to "0.45",
            "keyboard.height" to "0.4",
            "gesture.tap" to "left-click",
            "gesture.double-tap" to "double-click",
            "gesture.long-press" to "drag",
            "gesture.swipe-right" to "right-click",
            "gesture.swipe-left" to "left-click",
            "gesture.swipe-up" to "keyboard",
            "gesture.swipe-down" to "none",
            "gesture.two-finger-tap" to "right-click",
            "gesture.three-finger-tap" to "key:alt+f1",
            "haptic.left-click" to "tick",
            "haptic.right-click" to "double",
            "haptic.middle-click" to "click",
            "haptic.double-click" to "click",
            "haptic.drag" to "heavy",
            "haptic.key" to "tick",
            "haptic.keyboard" to "click",
            "haptic.shortcut" to "click",
            "haptic.bell" to "heavy",
        )

        val DEFAULT = InputConfig(DEFAULTS)

        private fun number(v: String, lo: Float, hi: Float) = v.toFloatOrNull()?.let { it in lo..hi } == true

        /** Null if allowed, else what is wrong. Same rules as hoodfit's input.check(). */
        fun check(key: String, value: String): String? {
            if (key !in DEFAULTS) return "unknown setting '$key'"
            val ok = when {
                key == "desktop.size" -> value == "auto" || SIZE_RE.matchEntire(value)?.let {
                    it.groupValues[1].toInt() in 640..3840 && it.groupValues[2].toInt() in 480..2160
                } == true
                key == "desktop.dpi" -> value.toIntOrNull()?.let { it in 72..240 } == true
                key == "mouse.mode" -> value == "touchpad" || value == "direct"
                key == "mouse.speed" -> number(value, 0.5f, 4f)
                key == "keyboard.opacity" -> number(value, 0.1f, 1f)
                key == "keyboard.height" -> number(value, 0.25f, 0.6f)
                key.startsWith("haptic.") -> value in HAPTICS
                value in SIMPLE -> true
                value.startsWith("key:") -> KeyCombo.parse(value.removePrefix("key:")) != null
                value.startsWith("run:") -> value.removePrefix("run:").isNotBlank()
                else -> false
            }
            return if (ok) null else "$key: '$value' isn't allowed"
        }

        fun parse(text: String): InputConfig {
            val values = LinkedHashMap(DEFAULTS)
            val problems = mutableListOf<String>()
            text.lineSequence().forEachIndexed { i, raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
                val eq = line.indexOf('=')
                if (eq < 0) { problems += "line ${i + 1}: expected KEY = VALUE"; return@forEachIndexed }
                val key = line.substring(0, eq).trim()
                var value = line.substring(eq + 1).trim()
                if (!value.startsWith("run:")) value = value.substringBefore('#').trim()
                val problem = check(key, value)
                if (problem != null) problems += "line ${i + 1}: $problem" else values[key] = value
            }
            return InputConfig(values, problems)
        }
    }
}
