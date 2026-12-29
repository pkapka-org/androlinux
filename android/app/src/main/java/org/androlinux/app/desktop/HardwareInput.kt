package org.androlinux.app.desktop

import android.view.KeyEvent

/**
 * A real keyboard (USB-C, Bluetooth, or a keyboard case) and mouse plugged into the phone.
 * Keys go to Linux as X keysyms; what each key types is decided by the keyboard layout
 * Android uses, so non-US keyboards type the right characters.
 */
object HardwareKeys {
    /** Keys that don't type a character, by Android key code. */
    private val SPECIAL: Map<Int, Int> = buildMap {
        put(KeyEvent.KEYCODE_ENTER, Keysym.ENTER); put(KeyEvent.KEYCODE_NUMPAD_ENTER, Keysym.ENTER)
        put(KeyEvent.KEYCODE_TAB, Keysym.TAB); put(KeyEvent.KEYCODE_ESCAPE, Keysym.ESC)
        put(KeyEvent.KEYCODE_DEL, Keysym.BACKSPACE); put(KeyEvent.KEYCODE_FORWARD_DEL, Keysym.DELETE)
        put(KeyEvent.KEYCODE_INSERT, Keysym.INSERT)
        put(KeyEvent.KEYCODE_MOVE_HOME, Keysym.HOME); put(KeyEvent.KEYCODE_MOVE_END, Keysym.END)
        put(KeyEvent.KEYCODE_PAGE_UP, Keysym.PAGE_UP); put(KeyEvent.KEYCODE_PAGE_DOWN, Keysym.PAGE_DOWN)
        put(KeyEvent.KEYCODE_DPAD_LEFT, Keysym.LEFT); put(KeyEvent.KEYCODE_DPAD_RIGHT, Keysym.RIGHT)
        put(KeyEvent.KEYCODE_DPAD_UP, Keysym.UP); put(KeyEvent.KEYCODE_DPAD_DOWN, Keysym.DOWN)
        put(KeyEvent.KEYCODE_SHIFT_LEFT, Keysym.SHIFT); put(KeyEvent.KEYCODE_SHIFT_RIGHT, 0xffe2)
        put(KeyEvent.KEYCODE_CTRL_LEFT, Keysym.CTRL); put(KeyEvent.KEYCODE_CTRL_RIGHT, 0xffe4)
        put(KeyEvent.KEYCODE_ALT_LEFT, Keysym.ALT); put(KeyEvent.KEYCODE_ALT_RIGHT, 0xffea)
        put(KeyEvent.KEYCODE_META_LEFT, Keysym.SUPER); put(KeyEvent.KEYCODE_META_RIGHT, 0xffec)
        put(KeyEvent.KEYCODE_CAPS_LOCK, 0xffe5)
        put(KeyEvent.KEYCODE_MENU, Keysym.MENU); put(KeyEvent.KEYCODE_SYSRQ, Keysym.PRINT)
        put(KeyEvent.KEYCODE_SPACE, 0x20)
        for (i in 0 until 12) put(KeyEvent.KEYCODE_F1 + i, Keysym.F1 + i)
    }

    /** Keys the phone itself must keep (Back leaves the desktop, volume stays volume). */
    private val PHONE: Set<Int> = setOf(
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
        KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_HOME,
        KeyEvent.KEYCODE_APP_SWITCH,
    )

    /**
     * The keysym to send for a key, or null to leave the key to Android.
     * [unicode] is what the key types with only Shift / Caps Lock applied (so Ctrl+C sends
     * Ctrl and "c", the way Linux expects); 0 if it types nothing.
     */
    fun keysym(keyCode: Int, unicode: Int): Int? {
        if (keyCode in PHONE) return null
        SPECIAL[keyCode]?.let { return it }
        // Dead keys (accents waiting for the next letter) come with the top bit set: skip them.
        return if (unicode > 0) Keysym.forChar(unicode) else null
    }

    /** RFB button bits for Android's mouse buttons: left 1, middle 2, right 4. */
    fun mouseButtons(androidButtons: Int): Int {
        var b = 0
        if (androidButtons and android.view.MotionEvent.BUTTON_PRIMARY != 0) b = b or 1
        if (androidButtons and android.view.MotionEvent.BUTTON_TERTIARY != 0) b = b or 2
        if (androidButtons and android.view.MotionEvent.BUTTON_SECONDARY != 0) b = b or 4
        return b
    }
}

/**
 * Remembers which keysym each held key sent, so its release lets go of the same keysym
 * even if Shift changed in between (press "a", press Shift, release "a").
 */
class HeldKeys {
    private val held = HashMap<Int, Int>()

    /** Returns the keysym to press, or null if Android should handle the key. */
    fun down(keyCode: Int, unicode: Int): Int? {
        val sym = held[keyCode] ?: HardwareKeys.keysym(keyCode, unicode) ?: return null
        held[keyCode] = sym
        return sym
    }

    fun up(keyCode: Int): Int? = held.remove(keyCode)

    /** Everything still held, to release when the screen goes away. */
    fun releaseAll(): List<Int> = held.values.toList().also { held.clear() }
}
