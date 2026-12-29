package org.androlinux.app.desktop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.StandardProtocolFamily
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class RfbClientTest {

    private class Events(frameCount: Int = 2) : RfbClient.Listener {
        val frames = CountDownLatch(frameCount)
        var bells = 0
        var clip = ""
        var resized = ""
        override fun onResize(width: Int, height: Int) { resized = "${width}x$height" }
        override fun onFrame() { frames.countDown() }
        override fun onBell() { bells++ }
        override fun onClipboard(text: String) { clip = text }
    }

    /** A pretend VNC server: speaks just enough of RFB 3.8 to test the client. */
    @Test fun talksToFakeServer() {
        val toClient = PipedOutputStream(); val clientIn = PipedInputStream(toClient, 1 shl 20)
        val clientOut = PipedOutputStream(); val fromClient = PipedInputStream(clientOut, 1 shl 20)
        val events = Events()
        val client = RfbClient(clientIn, clientOut, events)
        val serverSaw = mutableListOf<Int>()
        val server = thread {
            val o = DataOutputStream(toClient); val i = DataInputStream(fromClient)
            o.write("RFB 003.008\n".toByteArray()); o.flush()
            i.readFully(ByteArray(12))
            o.write(byteArrayOf(1, 1)); o.flush()           // one security type: None
            assertEquals(1, i.readUnsignedByte())
            o.writeInt(0); o.flush()                         // security OK
            assertEquals(1, i.readUnsignedByte())            // shared
            o.writeShort(4); o.writeShort(2); o.write(ByteArray(16)); o.writeInt(4); o.write("test".toByteArray()); o.flush()
            i.readFully(ByteArray(20))                       // SetPixelFormat
            assertEquals(2, i.readUnsignedByte()); i.readUnsignedByte()
            val n = i.readUnsignedShort(); repeat(n) { serverSaw += i.readInt() }
            assertEquals(3, i.readUnsignedByte()); assertEquals(0, i.readUnsignedByte()); i.readFully(ByteArray(8))
            // Update 1: Raw 2x1 at (1,0): blue, then red (bytes B,G,R,x).
            o.write(byteArrayOf(0, 0)); o.writeShort(1)
            o.writeShort(1); o.writeShort(0); o.writeShort(2); o.writeShort(1); o.writeInt(0)
            o.write(byteArrayOf(255.toByte(), 0, 0, 0, 0, 0, 255.toByte(), 0)); o.flush()
            // Bell, clipboard, then update 2: CopyRect of (1,0) 2x1 to (1,1).
            o.write(2)
            o.write(byteArrayOf(3, 0, 0, 0)); o.writeInt(5); o.write("hello".toByteArray())
            o.write(byteArrayOf(0, 0)); o.writeShort(1)
            o.writeShort(1); o.writeShort(1); o.writeShort(2); o.writeShort(1); o.writeInt(1)
            o.writeShort(1); o.writeShort(0); o.flush()
            // Java's pipes break once the thread on one end has ended, so stay until the
            // client has read everything.
            events.frames.await(5, TimeUnit.SECONDS)
        }
        client.handshake()
        thread(isDaemon = true) { client.run() }
        assertTrue(events.frames.await(5, TimeUnit.SECONDS))
        server.join(5000)
        assertEquals("test", client.name)
        assertEquals("4x2", events.resized)
        assertEquals(listOf(RfbClient.ENC_COPYRECT, RfbClient.ENC_RAW, RfbClient.ENC_DESKTOP_SIZE), serverSaw)
        val blue = 0xff0000ff.toInt(); val red = 0xffff0000.toInt()
        assertArrayEquals(intArrayOf(0, blue, red, 0, 0, blue, red, 0), client.pixels)
        assertEquals(1, events.bells)
        assertEquals("hello", events.clip)
        client.close()
    }

    @Test fun keyAndPointerMessages() {
        val sink = java.io.ByteArrayOutputStream()
        val client = RfbClient(java.io.ByteArrayInputStream(ByteArray(0)), sink, object : RfbClient.Listener {})
        client.combo(KeyCombo(listOf(Keysym.CTRL), 'c'.code))
        val deadline = System.currentTimeMillis() + 3000
        while (sink.size() < 32 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        client.close()
        // ctrl down, c down, c up, ctrl up: four 8-byte KeyEvent messages, in order.
        val b = sink.toByteArray()
        assertEquals(32, b.size)
        fun msg(i: Int) = Triple(b[i * 8].toInt(), b[i * 8 + 1].toInt(),
            java.nio.ByteBuffer.wrap(b, i * 8 + 4, 4).int)
        assertEquals(Triple(4, 1, Keysym.CTRL), msg(0))
        assertEquals(Triple(4, 1, 'c'.code), msg(1))
        assertEquals(Triple(4, 0, 'c'.code), msg(2))
        assertEquals(Triple(4, 0, Keysym.CTRL), msg(3))
    }

    /**
     * Against the real TigerVNC server, when one is running (set ANDROLINUX_TEST_VNC_SOCKET
     * to its Unix socket, e.g. the one androlinux-desktop starts).
     */
    @Test fun talksToRealXvnc() {
        val path = System.getenv("ANDROLINUX_TEST_VNC_SOCKET")
        assumeTrue("no real VNC server to test against", path != null && File(path).exists())
        // Unix sockets in desktop Java (16+); unit tests compile against Android's library,
        // which doesn't have these classes, so reach them by name.
        val addr = Class.forName("java.net.UnixDomainSocketAddress").getMethod("of", String::class.java)
            .invoke(null, path) as java.net.SocketAddress
        val unix = java.lang.Enum.valueOf(StandardProtocolFamily::class.java, "UNIX")
        val ch = SocketChannel::class.java.getMethod("open", java.net.ProtocolFamily::class.java)
            .invoke(null, unix) as SocketChannel
        ch.connect(addr)
        val events = Events(frameCount = 1)   // an idle desktop sends one picture, then only changes
        val client = RfbClient(Channels.newInputStream(ch), Channels.newOutputStream(ch), events)
        client.handshake()
        thread(isDaemon = true) { client.run() }
        assertTrue("no picture from the server", events.frames.await(15, TimeUnit.SECONDS))
        assertEquals(600, client.height)
        // The Xfce dock sits along the bottom: its pixels aren't all the same colour as the background.
        val bottom = (client.height - 20) * client.width
        val dock = (0 until client.width).map { client.pixels[bottom + it] }.toSet()
        assertTrue("dock not drawn", dock.size > 3)
        client.pointer(client.width / 2, client.height / 2, 0)
        client.close()
    }
}
