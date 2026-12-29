package org.androlinux.app.desktop

import android.view.KeyEvent
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HardwareInputTest {
    @Test fun specialKeys() {
        assertEquals(Keysym.ENTER, HardwareKeys.keysym(KeyEvent.KEYCODE_ENTER, '\n'.code))
        assertEquals(Keysym.ESC, HardwareKeys.keysym(KeyEvent.KEYCODE_ESCAPE, 0))
        assertEquals(Keysym.BACKSPACE, HardwareKeys.keysym(KeyEvent.KEYCODE_DEL, 0))
        assertEquals(Keysym.CTRL, HardwareKeys.keysym(KeyEvent.KEYCODE_CTRL_LEFT, 0))
        assertEquals(Keysym.F1 + 4, HardwareKeys.keysym(KeyEvent.KEYCODE_F5, 0))
        assertEquals(Keysym.UP, HardwareKeys.keysym(KeyEvent.KEYCODE_DPAD_UP, 0))
    }

    @Test fun typedCharacters() {
        assertEquals('a'.code, HardwareKeys.keysym(KeyEvent.KEYCODE_A, 'a'.code))
        assertEquals('A'.code, HardwareKeys.keysym(KeyEvent.KEYCODE_A, 'A'.code))
        assertEquals('!'.code, HardwareKeys.keysym(KeyEvent.KEYCODE_1, '!'.code))
        assertEquals(0x01000000 or 0x0905, HardwareKeys.keysym(KeyEvent.KEYCODE_A, 0x0905))   // Devanagari
    }

    @Test fun phoneKeysStayWithAndroid() {
        assertNull(HardwareKeys.keysym(KeyEvent.KEYCODE_BACK, 0))
        assertNull(HardwareKeys.keysym(KeyEvent.KEYCODE_VOLUME_UP, 0))
        assertNull(HardwareKeys.keysym(KeyEvent.KEYCODE_UNKNOWN, 0))
    }

    @Test fun releaseSendsWhatWasPressed() {
        val held = HeldKeys()
        assertEquals('a'.code, held.down(KeyEvent.KEYCODE_A, 'a'.code))
        assertEquals('a'.code, held.down(KeyEvent.KEYCODE_A, 'A'.code))   // repeat, Shift now down
        assertEquals('a'.code, held.up(KeyEvent.KEYCODE_A))
        assertNull(held.up(KeyEvent.KEYCODE_A))
        held.down(KeyEvent.KEYCODE_SHIFT_LEFT, 0)
        assertEquals(listOf(Keysym.SHIFT), held.releaseAll())
    }

    @Test fun mouseButtons() {
        assertEquals(1, HardwareKeys.mouseButtons(MotionEvent.BUTTON_PRIMARY))
        assertEquals(4, HardwareKeys.mouseButtons(MotionEvent.BUTTON_SECONDARY))
        assertEquals(7, HardwareKeys.mouseButtons(MotionEvent.BUTTON_PRIMARY or MotionEvent.BUTTON_SECONDARY or MotionEvent.BUTTON_TERTIARY))
    }
}
