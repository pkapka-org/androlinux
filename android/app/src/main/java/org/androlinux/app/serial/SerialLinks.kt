package org.androlinux.app.serial

import android.annotation.SuppressLint
import android.bluetooth.BluetoothSocket
import android.hardware.usb.UsbDeviceConnection
import com.hoho.android.usbserial.driver.UsbSerialPort
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** A USB serial adapter or board (CH340, CP210x, FTDI, PL2303, or CDC-ACM such as Arduino, ESP32-S3, Pico). */
class UsbLink(private val port: UsbSerialPort, private val connection: UsbDeviceConnection) : SerialLink {
    override fun read(buf: ByteArray, timeoutMs: Int): Int = port.read(buf, timeoutMs)
    override fun write(data: ByteArray) = port.write(data, 2000)
    override fun setParams(params: SerialParams) {
        val parity = when (params.parity) {
            'O' -> UsbSerialPort.PARITY_ODD; 'E' -> UsbSerialPort.PARITY_EVEN
            'M' -> UsbSerialPort.PARITY_MARK; 'S' -> UsbSerialPort.PARITY_SPACE
            else -> UsbSerialPort.PARITY_NONE
        }
        val stop = if (params.stopBits == 2) UsbSerialPort.STOPBITS_2 else UsbSerialPort.STOPBITS_1
        try {
            port.setParameters(params.baud, params.dataBits, stop, parity)
        } catch (e: UnsupportedOperationException) {
            // CDC-ACM boards with native USB ignore line settings: fine.
        }
    }
    override fun setControl(dtr: Boolean?, rts: Boolean?) {
        try { dtr?.let { port.dtr = it }; rts?.let { port.rts = it } } catch (e: UnsupportedOperationException) {}
    }
    override fun sendBreak(ms: Int) {
        try { port.setBreak(true); Thread.sleep(ms.toLong()); port.setBreak(false) } catch (e: UnsupportedOperationException) {}
    }
    override fun close() { runCatching { port.close() }; runCatching { connection.close() } }
}

/** A Bluetooth serial module (SPP / RFCOMM, e.g. HC-05, HC-06, ESP32 BluetoothSerial). No line settings or control lines. */
class BluetoothLink(private val socket: BluetoothSocket) : SerialLink {
    private val input = socket.inputStream
    private val output = socket.outputStream
    override fun read(buf: ByteArray, timeoutMs: Int): Int {
        val n = input.read(buf)   // blocks; close() wakes it
        if (n < 0) throw IOException("Bluetooth connection closed")
        return n
    }
    override fun write(data: ByteArray) { output.write(data); output.flush() }
    override fun setParams(params: SerialParams) {}
    override fun setControl(dtr: Boolean?, rts: Boolean?) {}
    @SuppressLint("MissingPermission")
    override fun close() { runCatching { socket.close() } }
}

/**
 * Debug builds only: a pretend device that sends back whatever it gets, so the device test
 * can check the whole path (Linux program -> serial port -> app -> back) without hardware.
 * The line "PARAMS?" is answered with the current settings and control lines instead.
 */
class LoopbackLink : SerialLink {
    private val queue = LinkedBlockingQueue<ByteArray>()
    @Volatile var params = SerialParams(); private set
    @Volatile var dtr = false; private set
    @Volatile var rts = false; private set
    @Volatile private var closed = false

    override fun read(buf: ByteArray, timeoutMs: Int): Int {
        if (closed) throw IOException("closed")
        val chunk = queue.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS) ?: return 0
        chunk.copyInto(buf, 0, 0, minOf(chunk.size, buf.size))
        return minOf(chunk.size, buf.size)
    }
    override fun write(data: ByteArray) {
        val text = String(data)
        if (text.trim() == "PARAMS?") {
            queue.put("params=$params dtr=${if (dtr) 1 else 0} rts=${if (rts) 1 else 0}\n".toByteArray())
        } else {
            queue.put(data.copyOf())
        }
    }
    override fun setParams(params: SerialParams) { this.params = params }
    override fun setControl(dtr: Boolean?, rts: Boolean?) { dtr?.let { this.dtr = it }; rts?.let { this.rts = it } }
    override fun close() { closed = true }
}
