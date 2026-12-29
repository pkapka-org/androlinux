package org.androlinux.app.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopViewTest {

    @Test fun fitsAndCentres() {
        val v = DesktopView()
        v.layout(2400f, 1080f, 1332, 600)
        assertEquals(1.8f, v.scale, 0.001f)
        assertEquals((2400 - 1332 * 1.8f) / 2, v.offsetX, 0.5f)
        assertEquals(666f, v.pointerX, 0.01f)   // pointer starts in the middle
    }

    @Test fun touchpadMoveIsSameOnScreenAtAnyZoom() {
        val v = DesktopView()
        v.layout(2000f, 1000f, 1000, 500)          // scale 2
        v.moveBy(100f, 0f)
        assertEquals(550f, v.pointerX, 0.01f)
        v.zoomBy(2f, 1000f, 500f)                  // scale 4
        v.moveBy(100f, 0f)
        assertEquals(575f, v.pointerX, 0.01f)
    }

    @Test fun pointerStaysOnDesktopAndInView() {
        val v = DesktopView()
        v.layout(1000f, 500f, 1000, 500)
        v.moveBy(-5000f, 9000f)
        assertEquals(0f, v.pointerX, 0.01f); assertEquals(499f, v.pointerY, 0.01f)
        v.zoomBy(3f, 0f, 0f)
        v.moveBy(2900f, 0f)
        val sx = v.offsetX + v.pointerX * v.scale
        assertTrue("pointer on screen after zoom: $sx", sx in 0f..1000f)
    }

    @Test fun zoomKeepsFocusPointAndClamps() {
        val v = DesktopView()
        v.layout(1000f, 500f, 1000, 500)
        val (bx, by) = v.toDesk(250f, 125f)
        v.zoomBy(2f, 250f, 125f)
        val (ax, ay) = v.toDesk(250f, 125f)
        assertEquals(bx, ax, 0.01f); assertEquals(by, ay, 0.01f)
        v.zoomBy(0.1f, 0f, 0f)
        assertEquals(1f, v.zoom, 0.001f)
        assertEquals(0f, v.offsetX, 0.01f)
    }

    @Test fun swipeRestoresPointer() {
        val v = DesktopView()
        v.layout(1000f, 500f, 1000, 500)
        v.save(); v.moveBy(200f, 0f); v.restore()
        assertEquals(500f, v.pointerX, 0.01f)
    }
}
