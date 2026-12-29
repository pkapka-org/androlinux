package org.androlinux.app.desktop

import org.androlinux.app.desktop.InputConfig.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class InputConfigTest {

    /** The file shipped in the Linux image, written by hoodfit's defaults. */
    private val shipped: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "rootfs/overlay/etc/androlinux/input.conf") }
        .first { it.exists() }

    @Test fun shippedFileMatchesAppDefaults() {
        val c = InputConfig.parse(shipped.readText())
        assertEquals(emptyList<String>(), c.problems)
        assertEquals(InputConfig.DEFAULTS, c.values)
        // Every setting the app knows is in the file, and the other way round.
        val keys = shipped.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { it.substringBefore('=').trim() }
        assertEquals(InputConfig.DEFAULTS.keys.toList(), keys)
    }

    @Test fun swipesAreClicksByDefault() {
        val c = InputConfig.DEFAULT
        assertEquals(Action.Click(3), c.gesture("swipe-right"))
        assertEquals(Action.Click(1), c.gesture("swipe-left"))
        assertEquals(Action.Drag, c.gesture("long-press"))
        assertEquals(Action.Keyboard, c.gesture("swipe-up"))
        assertEquals("double", c.haptic("right-click"))
    }

    @Test fun changedValuesAndCommands() {
        val c = InputConfig.parse(
            """
            gesture.swipe-right = middle-click   # mine
            gesture.swipe-down = run: thonny --x # not a comment
            gesture.three-finger-tap = key:ctrl+alt+t
            mouse.mode = direct
            desktop.size = 1280x720
            keyboard.opacity = 0.3
            """.trimIndent()
        )
        assertEquals(emptyList<String>(), c.problems)
        assertEquals(Action.Click(2), c.gesture("swipe-right"))
        assertEquals(Action.Run("thonny --x # not a comment"), c.gesture("swipe-down"))
        assertEquals(Action.Keys(KeyCombo(listOf(Keysym.CTRL, Keysym.ALT), 't'.code)), c.gesture("three-finger-tap"))
        assertTrue(c.directMouse)
        assertEquals(1280 to 720, c.desktopSize)
        assertEquals(0.3f, c.keyboardOpacity, 0.001f)
    }

    @Test fun badLinesAreSkippedNotFatal() {
        val c = InputConfig.parse("gesture.tap = fly\nhaptic.key = buzz\nnonsense\nmouse.speed = 9\ngesture.swipe-left = right-click\n")
        assertEquals(4, c.problems.size)
        assertEquals(Action.Click(1), c.gesture("tap"))           // default kept
        assertEquals(Action.Click(3), c.gesture("swipe-left"))    // good line still applied
        assertEquals(1.5f, c.mouseSpeed, 0.001f)
        assertNull(c.desktopSize)                                  // auto
    }

    @Test fun keyCombos() {
        assertEquals(KeyCombo(listOf(Keysym.CTRL), 'c'.code), KeyCombo.parse("ctrl+c"))
        assertEquals(KeyCombo(listOf(Keysym.ALT), Keysym.F1 + 3), KeyCombo.parse("alt+f4"))
        assertEquals(KeyCombo(emptyList(), Keysym.SUPER), KeyCombo.parse("super"))
        assertEquals(KeyCombo(emptyList(), Keysym.ENTER), KeyCombo.parse("Enter"))
        assertEquals(KeyCombo(listOf(Keysym.CTRL, Keysym.SHIFT), 'z'.code), KeyCombo.parse("ctrl+shift+Z"))
        for (bad in listOf("", "+", "ctrl+", "hyper+x", "ab", "f13", "ctrl+ctrl+c")) assertNull(bad, KeyCombo.parse(bad))
        assertNotNull(KeyCombo.parse("/"))
        assertEquals(0x01000000 or 0x0905, Keysym.forChar(0x0905))   // Devanagari letter
        assertEquals('é'.code, Keysym.forChar('é'.code))
    }

    @Test fun autoSizeIsTabletTall() {
        assertEquals(1332 to 600, autoDesktopSize(2400, 1080))  // 20:9 phone
        assertEquals(1066 to 600, autoDesktopSize(1080, 1920))  // 16:9, either way round
        assertEquals(800 to 600, autoDesktopSize(1000, 1000))   // never narrower than 800
    }
}
