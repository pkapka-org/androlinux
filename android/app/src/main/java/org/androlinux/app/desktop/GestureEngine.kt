package org.androlinux.app.desktop

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Turns touches into mouse and keyboard actions, following [config]
 * (/etc/androlinux/input.conf, changed with `sudo hoodfit input set ...`).
 *
 *  - one finger, slow drag: moves the pointer (touchpad mode) or puts it under the finger (direct mode)
 *  - tap, double tap, long press, quick swipes left/right/up/down: configurable
 *  - two-finger tap, three-finger tap: configurable
 *  - two-finger drag: scroll; pinch: zoom the screen (built in)
 *
 * Plain Kotlin: times in milliseconds and positions in screen pixels come in, calls to
 * [Sink] go out, so every gesture is unit-tested on a computer.
 */
class GestureEngine(var config: InputConfig, density: Float, private val out: Sink) {

    interface Sink {
        /** Touchpad mode: move the pointer by this many screen pixels (already scaled by mouse.speed). */
        fun moveBy(dx: Float, dy: Float)
        /** Direct mode: put the pointer under this screen point. */
        fun moveTo(x: Float, y: Float)
        /** Remember / go back to where the pointer was when the gesture began (so a swipe clicks there). */
        fun savePointer()
        fun restorePointer()
        fun button(button: Int, down: Boolean)
        /** Mouse wheel: positive scrolls up. */
        fun wheel(steps: Int)
        fun zoom(factor: Float, focusX: Float, focusY: Float)
        fun toggleKeyboard()
        fun keys(combo: KeyCombo)
        fun run(command: String)
        /** Buzz for this event (haptic.<event> in the settings). */
        fun haptic(event: String)
    }

    private val slop = 10f * density
    private val swipeMin = 48f * density
    private val scrollStep = 36f * density
    private val zoomStart = 28f * density

    private class Finger(val startX: Float, val startY: Float, var x: Float, var y: Float)

    private val fingers = LinkedHashMap<Int, Finger>()
    private var downAt = 0L
    private var maxFingers = 0
    private var moved = false
    private var longPressDone = false
    private var dragging = false       // left button held by long-press drag
    private var dragLock = false       // left button held by a "drag" gesture until the next tap
    private var multi = Multi.Undecided
    private var lastDist = 0f
    private var startDist = 0f
    private var lastCx = 0f
    private var lastCy = 0f
    private var startCx = 0f
    private var startCy = 0f
    private var scrollAcc = 0f
    private var lastTapAt = -1_000L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var pendingTapAt: Long? = null

    private enum class Multi { Undecided, Scroll, Zoom }

    /** When the UI should call [timer] next (long press, delayed tap), or null. */
    fun nextTimerAt(): Long? = listOfNotNull(
        pendingTapAt?.plus(DOUBLE_TAP_MS),
        if (fingers.size == 1 && maxFingers == 1 && !moved && !longPressDone) downAt + LONG_PRESS_MS else null,
    ).minOrNull()

    fun down(id: Int, x: Float, y: Float, t: Long) {
        if (fingers.isEmpty()) {
            downAt = t; maxFingers = 0; moved = false; longPressDone = false; multi = Multi.Undecided
            out.savePointer()
            if (config.directMouse) out.moveTo(x, y)
        }
        fingers[id] = Finger(x, y, x, y)
        maxFingers = max(maxFingers, fingers.size)
        if (fingers.size >= 2) startMulti()
    }

    fun move(id: Int, x: Float, y: Float, t: Long) {
        val f = fingers[id] ?: return
        var px = f.x; var py = f.y
        f.x = x; f.y = y
        if (fingers.size == 1 && maxFingers == 1) {
            if (!moved && hypot(x - f.startX, y - f.startY) > slop) {
                // Movement inside the "still a tap" circle counts once it turns into a drag.
                moved = true; px = f.startX; py = f.startY
            }
            if (moved || dragging || dragLock) {
                if (config.directMouse) out.moveTo(x, y)
                else out.moveBy((x - px) * config.mouseSpeed, (y - py) * config.mouseSpeed)
            }
        } else if (fingers.size >= 2) {
            moveMulti()
        }
    }

    fun up(id: Int, t: Long) {
        val f = fingers.remove(id) ?: return
        if (fingers.size >= 2) { startMulti(); return }
        if (fingers.isNotEmpty()) return
        val duration = t - downAt
        when {
            dragging -> { out.button(1, false); dragging = false }
            longPressDone -> {}
            maxFingers == 1 -> oneFingerUp(f, duration, t)
            moved -> {}
            maxFingers == 2 && duration < MULTI_TAP_MS -> perform("two-finger-tap")
            maxFingers == 3 && duration < MULTI_TAP_MS -> perform("three-finger-tap")
        }
    }

    fun cancel() {
        if (dragging) out.button(1, false)
        dragging = false
        fingers.clear()
    }

    fun timer(t: Long) {
        pendingTapAt?.let { if (t - it >= DOUBLE_TAP_MS) { pendingTapAt = null; tap() } }
        if (fingers.size == 1 && maxFingers == 1 && !moved && !longPressDone && t - downAt >= LONG_PRESS_MS) {
            longPressDone = true
            if (config.gesture("long-press") == InputConfig.Action.Drag) {
                out.button(1, true); dragging = true; out.haptic("drag")
            } else {
                perform("long-press")
            }
        }
    }

    private fun oneFingerUp(f: Finger, duration: Long, t: Long) {
        val dx = f.x - f.startX; val dy = f.y - f.startY
        val swipe = when {
            duration > SWIPE_MS || max(abs(dx), abs(dy)) < swipeMin -> null
            abs(dx) > abs(dy) * 1.5f -> if (dx > 0) "swipe-right" else "swipe-left"
            abs(dy) > abs(dx) * 1.5f -> if (dy > 0) "swipe-down" else "swipe-up"
            else -> null
        }
        if (swipe != null) {
            // The flick moved the pointer on its way; click where the pointer was.
            if (config.directMouse) out.moveTo(f.startX, f.startY) else out.restorePointer()
            perform(swipe)
            return
        }
        if (moved || duration >= LONG_PRESS_MS) return
        // A tap.
        if (dragLock) { dragLock = false; out.button(1, false); out.haptic("drag"); return }
        val second = t - lastTapAt < DOUBLE_TAP_MS && hypot(f.x - lastTapX, f.y - lastTapY) < swipeMin
        lastTapAt = t; lastTapX = f.x; lastTapY = f.y
        val double = config.gesture("double-tap")
        if (double == InputConfig.Action.Click(1, 2) || double == InputConfig.Action.None) {
            // Two quick left clicks already make a double click in Linux: no waiting needed.
            tap()
        } else if (second && pendingTapAt != null) {
            pendingTapAt = null
            perform("double-tap")
        } else {
            pendingTapAt = t   // wait to see whether a second tap comes
        }
    }

    private fun tap() = perform("tap")

    private fun startMulti() {
        val (cx, cy, d) = centroid()
        lastCx = cx; lastCy = cy; startCx = cx; startCy = cy
        lastDist = d; startDist = d
        scrollAcc = 0f
    }

    private fun moveMulti() {
        val (cx, cy, d) = centroid()
        if (multi == Multi.Undecided) {
            multi = when {
                abs(d - startDist) > zoomStart -> Multi.Zoom
                hypot(cx - startCx, cy - startCy) > slop -> Multi.Scroll
                else -> Multi.Undecided
            }
            if (multi != Multi.Undecided) moved = true
        }
        when (multi) {
            Multi.Zoom -> if (lastDist > 0f && d > 0f) out.zoom(d / lastDist, cx, cy)
            Multi.Scroll -> {
                scrollAcc += cy - lastCy
                // Like a touchscreen: pushing the fingers up moves the page up (scrolls down).
                while (scrollAcc >= scrollStep) { out.wheel(1); scrollAcc -= scrollStep }
                while (scrollAcc <= -scrollStep) { out.wheel(-1); scrollAcc += scrollStep }
            }
            Multi.Undecided -> {}
        }
        lastCx = cx; lastCy = cy; lastDist = d
    }

    private fun centroid(): Triple<Float, Float, Float> {
        val fs = fingers.values.take(2)
        if (fs.size < 2) return Triple(fs.first().x, fs.first().y, 0f)
        val (a, b) = fs
        return Triple((a.x + b.x) / 2, (a.y + b.y) / 2, hypot(a.x - b.x, a.y - b.y))
    }

    /** Do what the settings say for [gesture]. */
    fun perform(gesture: String) {
        when (val action = config.gesture(gesture)) {
            is InputConfig.Action.Click -> {
                repeat(action.times) { out.button(action.button, true); out.button(action.button, false) }
                out.haptic(when {
                    action.times == 2 -> "double-click"
                    action.button == 3 -> "right-click"
                    action.button == 2 -> "middle-click"
                    else -> "left-click"
                })
            }
            InputConfig.Action.Drag -> { dragLock = true; out.button(1, true); out.haptic("drag") }
            InputConfig.Action.Keyboard -> { out.toggleKeyboard(); out.haptic("keyboard") }
            is InputConfig.Action.Keys -> { out.keys(action.combo); out.haptic("shortcut") }
            is InputConfig.Action.Run -> { out.run(action.command); out.haptic("shortcut") }
            InputConfig.Action.None -> {}
        }
    }

    companion object {
        const val LONG_PRESS_MS = 500L
        const val DOUBLE_TAP_MS = 300L
        const val SWIPE_MS = 300L
        const val MULTI_TAP_MS = 400L
    }
}
