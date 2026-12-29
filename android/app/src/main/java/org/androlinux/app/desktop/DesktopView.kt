package org.androlinux.app.desktop

import kotlin.math.max
import kotlin.math.min

/**
 * "auto" desktop size: 600 pixels tall, because Android counts a screen as a tablet from
 * 600dp on its shortest side, and as wide as the phone's screen shape (in landscape).
 */
fun autoDesktopSize(screenW: Int, screenH: Int): Pair<Int, Int> {
    val long = max(screenW, screenH).toFloat()
    val short = min(screenW, screenH).toFloat().coerceAtLeast(1f)
    val w = ((TABLET_HEIGHT * long / short).toInt() and 1.inv()).coerceIn(800, 2400)
    return w to TABLET_HEIGHT
}

const val TABLET_HEIGHT = 600

/**
 * Where the desktop picture sits on the phone screen: fitted to the screen, then zoomed
 * and moved by pinching. Also keeps the mouse pointer (in desktop pixels). Plain Kotlin
 * for unit tests.
 */
class DesktopView {
    var viewW = 1f; private set
    var viewH = 1f; private set
    var deskW = 1; private set
    var deskH = 1; private set
    var zoom = 1f; private set
    /** Top-left corner of the desktop picture on the screen. */
    var offsetX = 0f; private set
    var offsetY = 0f; private set
    var pointerX = 0f; private set
    var pointerY = 0f; private set
    private var savedX = 0f
    private var savedY = 0f

    val scale get() = fitScale * zoom
    private val fitScale get() = min(viewW / deskW, viewH / deskH)

    fun layout(viewW: Float, viewH: Float, deskW: Int, deskH: Int) {
        val first = this.deskW == 1
        this.viewW = max(viewW, 1f); this.viewH = max(viewH, 1f)
        this.deskW = max(deskW, 1); this.deskH = max(deskH, 1)
        if (first) { pointerX = deskW / 2f; pointerY = deskH / 2f }
        clamp()
    }

    /** Desktop pixel under a screen point. */
    fun toDesk(x: Float, y: Float) = ((x - offsetX) / scale) to ((y - offsetY) / scale)

    fun moveBy(dx: Float, dy: Float) {
        // Same finger distance moves the pointer the same distance on screen, at any zoom.
        setPointer(pointerX + dx / scale, pointerY + dy / scale)
        follow()
    }

    fun moveTo(x: Float, y: Float) {
        val (dx, dy) = toDesk(x, y)
        setPointer(dx, dy)
    }

    fun save() { savedX = pointerX; savedY = pointerY }
    fun restore() { setPointer(savedX, savedY) }

    fun zoomBy(factor: Float, fx: Float, fy: Float) {
        val old = scale
        zoom = (zoom * factor).coerceIn(1f, 4f)
        val s = scale
        offsetX = fx - (fx - offsetX) * (s / old)
        offsetY = fy - (fy - offsetY) * (s / old)
        clamp()
    }

    private fun setPointer(x: Float, y: Float) {
        pointerX = x.coerceIn(0f, deskW - 1f)
        pointerY = y.coerceIn(0f, deskH - 1f)
    }

    /** When zoomed in, slide the picture so the pointer stays on screen. */
    private fun follow() {
        val margin = 40f
        val sx = offsetX + pointerX * scale
        val sy = offsetY + pointerY * scale
        if (sx < margin) offsetX += margin - sx
        if (sx > viewW - margin) offsetX -= sx - (viewW - margin)
        if (sy < margin) offsetY += margin - sy
        if (sy > viewH - margin) offsetY -= sy - (viewH - margin)
        clamp()
    }

    private fun clamp() {
        val w = deskW * scale
        val h = deskH * scale
        offsetX = if (w <= viewW) (viewW - w) / 2 else offsetX.coerceIn(viewW - w, 0f)
        offsetY = if (h <= viewH) (viewH - h) / 2 else offsetY.coerceIn(viewH - h, 0f)
    }
}
