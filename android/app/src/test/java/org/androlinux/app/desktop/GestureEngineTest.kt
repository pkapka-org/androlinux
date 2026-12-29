package org.androlinux.app.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureEngineTest {

    private class Rec : GestureEngine.Sink {
        val log = mutableListOf<String>()
        var px = 0f; var py = 0f
        override fun moveBy(dx: Float, dy: Float) { px += dx; py += dy }
        override fun moveTo(x: Float, y: Float) { log += "to ${x.toInt()},${y.toInt()}" }
        override fun savePointer() {}
        override fun restorePointer() { log += "restore" }
        override fun button(button: Int, down: Boolean) { log += "b$button${if (down) "v" else "^"}" }
        override fun wheel(steps: Int) { log += "wheel $steps" }
        override fun zoom(factor: Float, focusX: Float, focusY: Float) { log += "zoom" }
        override fun toggleKeyboard() { log += "keyboard" }
        override fun keys(combo: KeyCombo) { log += "keys ${combo.modifiers.size}+${combo.key}" }
        override fun run(command: String) { log += "run $command" }
        override fun haptic(event: String) { log += "haptic $event" }
        fun clicks() = log.filter { !it.startsWith("zoom") && it != "restore" && !it.startsWith("to ") }
    }

    private fun engine(conf: String = "", rec: Rec = Rec()) =
        GestureEngine(InputConfig.parse(conf), 1f, rec) to rec

    private fun GestureEngine.flick(x0: Float, y0: Float, x1: Float, y1: Float, t0: Long, ms: Long = 120) {
        down(0, x0, y0, t0)
        for (i in 1..4) move(0, x0 + (x1 - x0) * i / 4, y0 + (y1 - y0) * i / 4, t0 + ms * i / 4)
        up(0, t0 + ms)
    }

    @Test fun tapIsLeftClickWithTick() {
        val (e, r) = engine()
        e.down(0, 100f, 100f, 0); e.up(0, 80)
        assertEquals(listOf("b1v", "b1^", "haptic left-click"), r.clicks())
    }

    @Test fun swipeRightIsRightClickWithDoubleBuzz() {
        val (e, r) = engine()
        e.flick(100f, 100f, 260f, 110f, 0)
        assertEquals(listOf("b3v", "b3^", "haptic right-click"), r.clicks())
        assertTrue("pointer goes back to where the swipe began", "restore" in r.log)
    }

    @Test fun swipeLeftIsLeftClick() {
        val (e, r) = engine()
        e.flick(300f, 100f, 150f, 95f, 0)
        assertEquals(listOf("b1v", "b1^", "haptic left-click"), r.clicks())
    }

    @Test fun swipeUpShowsKeyboard() {
        val (e, r) = engine()
        e.flick(300f, 400f, 300f, 200f, 0)
        assertEquals(listOf("keyboard", "haptic keyboard"), r.clicks())
    }

    @Test fun slowDragMovesPointerOnly() {
        val (e, r) = engine()
        e.down(0, 100f, 100f, 0)
        for (i in 1..20) e.move(0, 100f + i * 10, 100f, i * 50L)
        e.up(0, 1050)
        assertEquals(emptyList<String>(), r.clicks())
        assertEquals(200f * 1.5f, r.px, 0.01f)   // mouse.speed 1.5
    }

    @Test fun changedFromTerminal() {
        val (e, r) = engine("gesture.swipe-right = key:ctrl+c\ngesture.swipe-left = run:thonny\nhaptic.shortcut = heavy")
        e.flick(100f, 100f, 260f, 100f, 0)
        e.flick(300f, 100f, 100f, 100f, 1000)
        assertEquals(listOf("keys 1+${'c'.code}", "haptic shortcut", "run thonny", "haptic shortcut"), r.clicks())
    }

    @Test fun longPressDragsUntilLift() {
        val (e, r) = engine()
        e.down(0, 100f, 100f, 0)
        e.timer(300); assertEquals(emptyList<String>(), r.clicks())
        e.timer(520)
        assertEquals(listOf("b1v", "haptic drag"), r.clicks())
        e.move(0, 200f, 150f, 700)
        e.up(0, 900)
        assertEquals(listOf("b1v", "haptic drag", "b1^"), r.clicks())
        assertEquals(150f, r.px, 0.01f)
    }

    @Test fun twoFingerTapIsRightClick() {
        val (e, r) = engine()
        e.down(0, 100f, 100f, 0); e.down(1, 160f, 100f, 20)
        e.up(0, 120); e.up(1, 130)
        assertEquals(listOf("b3v", "b3^", "haptic right-click"), r.clicks())
    }

    @Test fun twoFingerDragScrolls() {
        val (e, r) = engine()
        e.down(0, 100f, 300f, 0); e.down(1, 160f, 300f, 10)
        for (i in 1..10) { e.move(0, 100f, 300f - i * 10, 10L + i * 20); e.move(1, 160f, 300f - i * 10, 10L + i * 20) }
        e.up(0, 300); e.up(1, 310)
        assertTrue(r.log.toString(), r.log.count { it == "wheel -1" } >= 2)
        assertTrue("no click after scrolling", r.log.none { it.startsWith("b") })
    }

    @Test fun pinchZooms() {
        val (e, r) = engine()
        e.down(0, 200f, 300f, 0); e.down(1, 260f, 300f, 10)
        for (i in 1..10) { e.move(0, 200f - i * 8, 300f, 10L + i * 20); e.move(1, 260f + i * 8, 300f, 10L + i * 20) }
        e.up(0, 300); e.up(1, 310)
        assertTrue(r.log.contains("zoom"))
        assertTrue(r.log.none { it.startsWith("b") || it.startsWith("wheel") })
    }

    @Test fun threeFingerTapOpensMenu() {
        val (e, r) = engine()
        e.down(0, 100f, 100f, 0); e.down(1, 150f, 100f, 5); e.down(2, 200f, 100f, 10)
        e.up(0, 100); e.up(1, 105); e.up(2, 110)
        assertEquals(listOf("keys 1+${Keysym.F1}", "haptic shortcut"), r.clicks())
    }

    @Test fun customDoubleTapWaitsForSecondTap() {
        val (e, r) = engine("gesture.double-tap = key:enter")
        e.down(0, 100f, 100f, 0); e.up(0, 50)
        e.timer(100); assertEquals(emptyList<String>(), r.clicks())
        e.down(0, 102f, 101f, 150); e.up(0, 200)
        assertEquals(listOf("keys 0+${Keysym.ENTER}", "haptic shortcut"), r.clicks())
        // A lone tap still clicks, after the wait.
        e.down(0, 100f, 100f, 1000); e.up(0, 1050)
        e.timer(1400)
        assertEquals("b1v", r.clicks()[2])
    }

    @Test fun directModeClicksUnderFinger() {
        val (e, r) = engine("mouse.mode = direct")
        e.down(0, 120f, 80f, 0); e.up(0, 60)
        assertEquals("to 120,80", r.log.first())
        assertEquals(listOf("b1v", "b1^", "haptic left-click"), r.clicks())
    }

    @Test fun dragGestureLocksButtonUntilNextTap() {
        val (e, r) = engine("gesture.swipe-down = drag")
        e.flick(100f, 100f, 100f, 260f, 0)
        assertEquals(listOf("b1v", "haptic drag"), r.clicks())
        e.down(0, 100f, 100f, 1000); e.up(0, 1050)
        assertEquals(listOf("b1v", "haptic drag", "b1^", "haptic drag"), r.clicks())
    }
}
