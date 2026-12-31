package org.androlinux.app.serial

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.concurrent.thread

class SerialRelayTest {
    /** Linux's side of the relay stream, with the relay running on a thread. */
    private class Harness(val link: LoopbackLink = LoopbackLink()) {
        private val linuxToApp = PipedOutputStream()
        private val appIn = PipedInputStream(linuxToApp, 1 shl 16)
        private val appToLinux = PipedOutputStream()
        val fromApp = DataInputStream(PipedInputStream(appToLinux, 1 shl 16))
        val relay = SerialRelay(link, appIn, appToLinux)
        val runner = thread(isDaemon = true) { relay.run() }

        fun send(type: Byte, text: String) = SerialFrames.write(linuxToApp, type, text.toByteArray())
        fun next(): Pair<Char, String> = SerialFrames.read(fromApp)!!.let { (t, p) -> t.toInt().toChar() to String(p) }
        fun closeLinux() = linuxToApp.close()
    }

    @Test fun bytesGoBothWays() {
        val h = Harness()
        h.send(SerialFrames.DATA, "hello")
        assertEquals('D' to "hello", h.next())
        h.closeLinux()
        h.runner.join(3000)
        assertTrue(!h.runner.isAlive)
    }

    @Test fun lineSettingsAndControlLines() {
        val h = Harness()
        h.send(SerialFrames.CONTROL, """{"baud":9600,"data_bits":8,"parity":"E","stop_bits":1,"dtr":true,"rts":true}""")
        h.send(SerialFrames.DATA, "PARAMS?\n")
        assertEquals('D' to "params=9600 8E1 dtr=1 rts=1\n", h.next())
        h.send(SerialFrames.CONTROL, """{"dtr":false,"rts":false}""")
        h.send(SerialFrames.DATA, "PARAMS?\n")
        assertEquals('D' to "params=9600 8E1 dtr=0 rts=0\n", h.next())
        assertEquals(SerialParams(9600, 8, 'E', 1), h.relay.params)
        h.closeLinux()
    }

    @Test fun deviceGoneTellsLinux() {
        val h = Harness()
        h.link.close()
        val (type, payload) = h.next()
        assertEquals('E', type)
        assertTrue(payload, payload.contains("the device went away"))
    }

    @Test fun parseControl() {
        val now = SerialParams()
        assertEquals(SerialControl(SerialParams(57600, 8, 'N', 1), null, null, null),
            SerialControl.parse("""{"baud":57600}""", now))
        assertEquals(SerialControl(null, true, false, null), SerialControl.parse("""{"dtr":true,"rts":false}""", now))
        assertEquals(250, SerialControl.parse("""{"break":250}""", now).breakMs)
        // Nonsense values keep the current settings.
        assertEquals(now, SerialControl.parse("""{"baud":-5,"data_bits":12,"parity":"X","stop_bits":3}""", now).params)
        assertNull(SerialControl.parse("""{}""", now).params)
    }

    @Test fun framesRejectHugeLengths() {
        val bad = DataInputStream(byteArrayOf('D'.code.toByte(), 0x7f, 0, 0, 0).inputStream())
        assertTrue(runCatching { SerialFrames.read(bad) }.exceptionOrNull() is java.io.IOException)
    }
}
