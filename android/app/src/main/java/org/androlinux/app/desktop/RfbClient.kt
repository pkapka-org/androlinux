package org.androlinux.app.desktop

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors

/**
 * A small VNC (RFB 3.8) client for the desktop running inside Linux. It talks over the
 * app's private Unix socket, so it only needs the simplest parts of the protocol: no
 * password, Raw and CopyRect pictures, and the desktop-size message.
 *
 * Plain Kotlin with streams, so it is tested on a computer against a fake server and
 * against the real TigerVNC server.
 */
class RfbClient(
    input: InputStream,
    private val output: OutputStream,
    private val listener: Listener,
) : Closeable {

    interface Listener {
        /** The framebuffer was created or changed size; [RfbClient.pixels] is new. */
        fun onResize(width: Int, height: Int) {}
        /** Pixels in this rectangle changed (already written into [RfbClient.pixels]). */
        fun onUpdate(x: Int, y: Int, w: Int, h: Int) {}
        /** A full update message has been applied. */
        fun onFrame() {}
        fun onBell() {}
        fun onClipboard(text: String) {}
        fun onClosed(error: Throwable?) {}
    }

    private val inp = DataInputStream(BufferedInputStream(input, 1 shl 16))
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "rfb-writer").apply { isDaemon = true } }
    @Volatile private var closed = false

    var width = 0; private set
    var height = 0; private set
    var name = ""; private set
    /** ARGB pixels, row by row. Replaced (not resized) when the desktop size changes. */
    @Volatile var pixels = IntArray(0); private set
    private var row = ByteArray(0)

    /** Connect: version, security "None", init. Blocks; call on a background thread. */
    fun handshake() {
        val version = String(readBytes(12), Charsets.US_ASCII)
        if (!version.startsWith("RFB ")) throw IOException("not a VNC server: $version")
        send(true) { it.write("RFB 003.008\n".toByteArray(Charsets.US_ASCII)) }
        val count = inp.readUnsignedByte()
        if (count == 0) throw IOException("server refused: ${readString()}")
        val types = readBytes(count)
        if (types.none { it.toInt() == 1 }) throw IOException("server needs a password (types ${types.toList()})")
        send(true) { it.write(1) }                         // security type None
        if (inp.readInt() != 0) throw IOException("security failed: ${readString()}")
        send(true) { it.write(1) }                         // ClientInit: shared
        val w = inp.readUnsignedShort(); val h = inp.readUnsignedShort()
        readBytes(16)                                      // server pixel format (we set our own)
        name = readString()
        // 32 bits per pixel, little endian, true colour, red at bit 16, green 8, blue 0:
        // bytes arrive as B, G, R, x.
        send(true) {
            it.write(byteArrayOf(0, 0, 0, 0, 32, 24, 0, 1, 0, 255.toByte(), 0, 255.toByte(), 0, 255.toByte(), 16, 8, 0, 0, 0, 0))
        }
        val encodings = intArrayOf(ENC_COPYRECT, ENC_RAW, ENC_DESKTOP_SIZE)
        send(true) { o ->
            o.write(byteArrayOf(2, 0)); o.writeShort(encodings.size)
            encodings.forEach { o.writeInt(it) }
        }
        resize(w, h)
        requestUpdate(incremental = false)
    }

    /** Read server messages until the connection ends. Blocks; call on a background thread. */
    fun run() {
        var error: Throwable? = null
        try {
            while (!closed) {
                when (val type = inp.readUnsignedByte()) {
                    0 -> { readUpdate(); listener.onFrame(); requestUpdate(incremental = true) }
                    1 -> { readBytes(3); readBytes(inp.readUnsignedShort() * 6) } // colour map: unused in true colour
                    2 -> listener.onBell()
                    3 -> { readBytes(3); listener.onClipboard(String(readBytes(inp.readInt()), Charsets.ISO_8859_1)) }
                    else -> throw IOException("unknown server message $type")
                }
            }
        } catch (e: Throwable) {
            if (!closed) error = e
        } finally {
            close()
            listener.onClosed(error)
        }
    }

    private fun readUpdate() {
        readBytes(1)
        val rects = inp.readUnsignedShort()
        repeat(rects) {
            val x = inp.readUnsignedShort(); val y = inp.readUnsignedShort()
            val w = inp.readUnsignedShort(); val h = inp.readUnsignedShort()
            when (val enc = inp.readInt()) {
                ENC_RAW -> { readRaw(x, y, w, h); listener.onUpdate(x, y, w, h) }
                ENC_COPYRECT -> {
                    val sx = inp.readUnsignedShort(); val sy = inp.readUnsignedShort()
                    copyRect(sx, sy, x, y, w, h); listener.onUpdate(x, y, w, h)
                }
                ENC_DESKTOP_SIZE -> resize(w, h)
                else -> throw IOException("unexpected encoding $enc")
            }
        }
    }

    private fun readRaw(x: Int, y: Int, w: Int, h: Int) {
        checkRect(x, y, w, h)
        if (row.size < w * 4) row = ByteArray(w * 4)
        val px = pixels
        for (r in 0 until h) {
            inp.readFully(row, 0, w * 4)
            var o = (y + r) * width + x
            var i = 0
            repeat(w) {
                px[o++] = (0xff shl 24) or
                    ((row[i + 2].toInt() and 0xff) shl 16) or
                    ((row[i + 1].toInt() and 0xff) shl 8) or
                    (row[i].toInt() and 0xff)
                i += 4
            }
        }
    }

    private fun copyRect(sx: Int, sy: Int, x: Int, y: Int, w: Int, h: Int) {
        checkRect(x, y, w, h); checkRect(sx, sy, w, h)
        val px = pixels
        // Copy rows in the order that never overwrites rows still to be read.
        val rows = if (sy < y) (h - 1 downTo 0) else (0 until h)
        for (r in rows) System.arraycopy(px, (sy + r) * width + sx, px, (y + r) * width + x, w)
    }

    private fun checkRect(x: Int, y: Int, w: Int, h: Int) {
        if (x < 0 || y < 0 || x + w > width || y + h > height) throw IOException("rectangle outside the screen")
    }

    private fun resize(w: Int, h: Int) {
        if (w <= 0 || h <= 0 || w > 8192 || h > 8192) throw IOException("bad desktop size ${w}x$h")
        width = w; height = h
        pixels = IntArray(w * h)
        listener.onResize(w, h)
    }

    // ---- client to server ----

    fun requestUpdate(incremental: Boolean, x: Int = 0, y: Int = 0, w: Int = width, h: Int = height) = send {
        it.write(byteArrayOf(3, if (incremental) 1 else 0)); it.writeShort(x); it.writeShort(y); it.writeShort(w); it.writeShort(h)
    }

    /** Move the pointer; [buttons] is a bit mask: 1 left, 2 middle, 4 right, 8 wheel up, 16 wheel down. */
    fun pointer(x: Int, y: Int, buttons: Int) = send {
        it.write(byteArrayOf(5, buttons.toByte()))
        it.writeShort(x.coerceIn(0, maxOf(width - 1, 0))); it.writeShort(y.coerceIn(0, maxOf(height - 1, 0)))
    }

    fun key(keysym: Int, down: Boolean) = send {
        it.write(byteArrayOf(4, if (down) 1 else 0, 0, 0)); it.writeInt(keysym)
    }

    /** Press a combination: modifiers down, key down, key up, modifiers up. */
    fun combo(combo: KeyCombo) {
        combo.modifiers.forEach { key(it, true) }
        key(combo.key, true); key(combo.key, false)
        combo.modifiers.asReversed().forEach { key(it, false) }
    }

    fun clipboard(text: String) = send {
        val bytes = text.toByteArray(Charsets.ISO_8859_1)
        it.write(byteArrayOf(6, 0, 0, 0)); it.writeInt(bytes.size); it.write(bytes)
    }

    /** Messages go out in order on one writer thread, so the UI never blocks on the socket. */
    private fun send(now: Boolean = false, block: (Out) -> Unit) {
        if (closed) return
        val write = Runnable {
            try {
                val buf = Out(); block(buf)
                synchronized(output) { output.write(buf.bytes()); output.flush() }
            } catch (e: IOException) {
                close()
            }
        }
        if (now) write.run() else runCatching { writer.execute(write) }
    }

    override fun close() {
        if (closed) return
        closed = true
        writer.shutdown()
        runCatching { output.close() }
        runCatching { inp.close() }
    }

    private fun readBytes(n: Int): ByteArray {
        if (n < 0 || n > (64 shl 20)) throw IOException("bad length $n")
        return ByteArray(n).also { inp.readFully(it) }
    }

    private fun readString(): String = String(readBytes(inp.readInt()), Charsets.UTF_8)

    private class Out : java.io.ByteArrayOutputStream(32) {
        fun writeShort(v: Int) { write(v ushr 8 and 0xff); write(v and 0xff) }
        fun writeInt(v: Int) { writeShort(v ushr 16); writeShort(v and 0xffff) }
        fun bytes(): ByteArray = toByteArray()
    }

    companion object {
        const val ENC_RAW = 0
        const val ENC_COPYRECT = 1
        const val ENC_DESKTOP_SIZE = -223
    }
}
