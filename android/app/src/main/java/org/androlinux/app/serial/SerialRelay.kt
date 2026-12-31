package org.androlinux.app.serial

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.concurrent.thread

/** Line settings a Linux program chose for the port (with termios / stty / pyserial). */
data class SerialParams(val baud: Int = 115200, val dataBits: Int = 8, val parity: Char = 'N', val stopBits: Int = 1) {
    override fun toString() = "$baud $dataBits$parity$stopBits"
}

/** A serial device the phone can talk to: a USB adapter or board, a Bluetooth module, or the test loopback. */
interface SerialLink : Closeable {
    /** Reads into [buf]; returns the count, 0 if nothing came within [timeoutMs]. Throws IOException when the device goes away. */
    fun read(buf: ByteArray, timeoutMs: Int): Int
    fun write(data: ByteArray)
    fun setParams(params: SerialParams)
    /** Modem control lines; null leaves a line as it is. Not every device has them (Bluetooth doesn't). */
    fun setControl(dtr: Boolean?, rts: Boolean?)
    fun sendBreak(ms: Int) {}
}

/** Frames on the stream between the app and Linux's relay: 1 type byte, 4-byte length, payload. */
object SerialFrames {
    const val DATA = 'D'.code.toByte()       // bytes for or from the device
    const val CONTROL = 'C'.code.toByte()    // JSON from Linux: line settings, DTR/RTS, break
    const val END = 'E'.code.toByte()        // JSON from the app: the device went away
    const val MAX = 1 shl 20

    fun write(out: OutputStream, type: Byte, payload: ByteArray, len: Int = payload.size) {
        val header = byteArrayOf(type, (len ushr 24).toByte(), (len ushr 16).toByte(), (len ushr 8).toByte(), len.toByte())
        synchronized(out) { out.write(header); out.write(payload, 0, len); out.flush() }
    }

    /** Next frame, or null at the end of the stream. */
    fun read(input: DataInputStream): Pair<Byte, ByteArray>? {
        val type = try { input.readByte() } catch (e: EOFException) { return null }
        val len = input.readInt()
        if (len < 0 || len > MAX) throw IOException("bad frame length $len")
        val payload = ByteArray(len)
        input.readFully(payload)
        return type to payload
    }
}

/** What a control frame asks for. */
data class SerialControl(val params: SerialParams?, val dtr: Boolean?, val rts: Boolean?, val breakMs: Int?) {
    companion object {
        fun parse(json: String, current: SerialParams): SerialControl {
            val o: JsonObject = Json.parseToJsonElement(json).jsonObject
            fun int(k: String) = (o[k] as? JsonPrimitive)?.intOrNull
            fun bool(k: String) = (o[k] as? JsonPrimitive)?.booleanOrNull
            val wantsParams = listOf("baud", "data_bits", "parity", "stop_bits").any { it in o }
            val params = if (!wantsParams) null else {
                val parity = (o["parity"] as? JsonPrimitive)?.contentOrNull?.uppercase()?.firstOrNull() ?: current.parity
                SerialParams(
                    baud = int("baud")?.takeIf { it in 50..12_000_000 } ?: current.baud,
                    dataBits = int("data_bits")?.takeIf { it in 5..8 } ?: current.dataBits,
                    parity = if (parity in "NOEMS") parity else current.parity,
                    stopBits = int("stop_bits")?.takeIf { it in 1..2 } ?: current.stopBits,
                )
            }
            return SerialControl(params, bool("dtr"), bool("rts"), int("break"))
        }
    }
}

/**
 * Moves bytes both ways between a device and Linux's relay until either side ends.
 * The calling thread reads from Linux; a second thread reads from the device.
 */
class SerialRelay(
    private val link: SerialLink,
    private val fromLinux: InputStream,
    private val toLinux: OutputStream,
    initial: SerialParams = SerialParams(),
) {
    @Volatile var params: SerialParams = initial
        private set
    @Volatile private var running = true

    fun run() {
        link.setParams(params)
        val reader = thread(name = "serial-device", isDaemon = true) {
            val buf = ByteArray(16 * 1024)
            try {
                while (running) {
                    val n = link.read(buf, 200)
                    if (n > 0) SerialFrames.write(toLinux, SerialFrames.DATA, buf, n)
                }
            } catch (e: IOException) {
                if (running) end("the device went away (${e.message ?: "disconnected"})")
            }
        }
        val input = DataInputStream(fromLinux)
        try {
            while (running) {
                val (type, payload) = SerialFrames.read(input) ?: break
                when (type) {
                    SerialFrames.DATA -> link.write(payload)
                    SerialFrames.CONTROL -> apply(SerialControl.parse(String(payload), params))
                }
            }
        } catch (e: IOException) {
            if (running) end("write failed: ${e.message}")
        } finally {
            running = false
            runCatching { link.close() }
            reader.join(1000)
        }
    }

    private fun apply(c: SerialControl) {
        c.params?.let { if (it != params) { link.setParams(it); params = it } }
        if (c.dtr != null || c.rts != null) link.setControl(c.dtr, c.rts)
        c.breakMs?.let { link.sendBreak(it.coerceIn(1, 5000)) }
    }

    private fun end(reason: String) {
        running = false
        runCatching {
            SerialFrames.write(toLinux, SerialFrames.END, """{"reason":${JsonPrimitive(reason)}}""".toByteArray())
        }
        runCatching { link.close() }
    }

    fun stop() { running = false; runCatching { link.close() } }
}
