package org.androlinux.app.desktop

/** X11 keysyms (the key codes VNC sends). */
object Keysym {
    const val BACKSPACE = 0xff08
    const val TAB = 0xff09
    const val ENTER = 0xff0d
    const val ESC = 0xff1b
    const val DELETE = 0xffff
    const val HOME = 0xff50
    const val LEFT = 0xff51
    const val UP = 0xff52
    const val RIGHT = 0xff53
    const val DOWN = 0xff54
    const val PAGE_UP = 0xff55
    const val PAGE_DOWN = 0xff56
    const val END = 0xff57
    const val PRINT = 0xff61
    const val INSERT = 0xff63
    const val MENU = 0xff67
    const val F1 = 0xffbe
    const val SHIFT = 0xffe1
    const val CTRL = 0xffe3
    const val ALT = 0xffe9
    const val SUPER = 0xffeb

    val NAMED: Map<String, Int> = buildMap {
        put("enter", ENTER); put("esc", ESC); put("tab", TAB); put("space", 0x20)
        put("backspace", BACKSPACE); put("delete", DELETE); put("insert", INSERT)
        put("home", HOME); put("end", END); put("pageup", PAGE_UP); put("pagedown", PAGE_DOWN)
        put("up", UP); put("down", DOWN); put("left", LEFT); put("right", RIGHT)
        put("menu", MENU); put("print", PRINT)
        for (i in 1..12) put("f$i", F1 + i - 1)
    }
    val MODIFIERS: Map<String, Int> = mapOf("ctrl" to CTRL, "alt" to ALT, "shift" to SHIFT, "super" to SUPER)

    /** Keysym for a typed character: Latin-1 maps to itself, anything else to the Unicode range. */
    fun forChar(c: Int): Int = when {
        c == '\n'.code -> ENTER
        c == '\t'.code -> TAB
        c in 0x20..0x7e || c in 0xa0..0xff -> c
        else -> 0x01000000 or c
    }
}

/** A key combination like ctrl+alt+t: modifiers held, then one key. */
data class KeyCombo(val modifiers: List<Int>, val key: Int) {
    companion object {
        fun parse(text: String): KeyCombo? {
            val parts = text.split("+")
            if (parts.isEmpty() || parts.any { it.isEmpty() }) return null
            val mods = parts.dropLast(1).map { it.lowercase() }
            if (mods.any { it !in Keysym.MODIFIERS } || mods.toSet().size != mods.size) return null
            val last = parts.last()
            val lower = last.lowercase()
            val key = Keysym.NAMED[lower] ?: Keysym.MODIFIERS[lower]
                ?: last.takeIf { it.codePointCount(0, it.length) == 1 && !it[0].isWhitespace() }
                    ?.let { Keysym.forChar(if (mods.isEmpty()) it.codePointAt(0) else lower.codePointAt(0)) }
                ?: return null
            return KeyCombo(mods.map { Keysym.MODIFIERS.getValue(it) }, key)
        }
    }
}
