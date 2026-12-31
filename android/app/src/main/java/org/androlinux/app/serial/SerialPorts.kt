package org.androlinux.app.serial

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.LocalSocket
import android.os.Build
import android.util.Log
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.androlinux.app.PermissionActivity
import org.androlinux.app.phone.AppVisibility
import org.androlinux.app.phone.PhoneError
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** One serial device the phone can see. */
data class SerialDeviceInfo(val id: String, val kind: String, val name: String, val detail: String, val open: Boolean)

/** The serial side of phone access, as the protocol sees it. */
interface SerialService {
    fun list(): Pair<List<SerialDeviceInfo>, String>   // devices, and a note about Bluetooth ("ok", "off", "no_permission", "unavailable")
    fun control(id: String, dtr: Boolean?, rts: Boolean?, pulseMs: Int?)
}

/**
 * Serial devices for Linux: USB (through Android's USB host API and usb-serial-for-android),
 * paired Bluetooth serial modules, and in debug builds a loopback test device.
 */
class SerialPorts(private val context: Context, private val withLoopback: Boolean) : SerialService {
    private val usb get() = context.getSystemService(UsbManager::class.java)
    private val open = ConcurrentHashMap<String, SerialLink>()

    @SuppressLint("MissingPermission")
    override fun list(): Pair<List<SerialDeviceInfo>, String> {
        val out = mutableListOf<SerialDeviceInfo>()
        for (driver in UsbSerialProber.getDefaultProber().findAllDrivers(usb)) {
            val d = driver.device
            val id = "usb-${d.deviceId}"
            val name = listOfNotNull(d.manufacturerNameOrNull(), d.productNameOrNull()).joinToString(" ").ifBlank { "USB serial device" }
            out += SerialDeviceInfo(id, "usb", name,
                "%04x:%04x %s".format(d.vendorId, d.productId, driver.javaClass.simpleName.removeSuffix("SerialDriver")), open.containsKey(id))
        }
        var bt = "ok"
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        when {
            adapter == null -> bt = "unavailable"
            !hasBluetoothPermission() -> bt = "no_permission"
            !adapter.isEnabled -> bt = "off"
            else -> for (dev in adapter.bondedDevices.orEmpty()) {
                val id = "bt-" + dev.address.replace(":", "").lowercase()
                out += SerialDeviceInfo(id, "bluetooth", dev.name ?: dev.address, dev.address, open.containsKey(id))
            }
        }
        if (withLoopback) out += SerialDeviceInfo(LOOPBACK, "test", "Loopback test port", "debug builds only", open.containsKey(LOOPBACK))
        return out to bt
    }

    override fun control(id: String, dtr: Boolean?, rts: Boolean?, pulseMs: Int?) {
        val link = open[id] ?: throw PhoneError("not_open", "$id isn't open: run androlinux-phone serial open $id")
        if (pulseMs != null) {
            // Reset pulse: the lines go to the asked state, wait, then come back.
            link.setControl(dtr, rts)
            Thread.sleep(pulseMs.toLong().coerceIn(10, 2000))
            link.setControl(dtr?.not(), rts?.not())
        } else {
            link.setControl(dtr, rts)
        }
    }

    /**
     * Called by the bridge with the first line of a connection. For "serial_open" it takes the
     * connection over and relays the device until either side closes; otherwise returns false.
     */
    fun takeOver(line: String, socket: LocalSocket): Boolean {
        val req: JsonObject = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return false
        if ((req["op"] as? JsonPrimitive)?.contentOrNull != "serial_open") return false
        val out = socket.outputStream
        fun reply(o: JsonObject) { out.write((o.toString() + "\n").toByteArray()); out.flush() }
        val id = (req["id"] as? JsonPrimitive)?.contentOrNull ?: ""
        val link = try {
            if (open.containsKey(id)) throw PhoneError("busy", "$id is already open")
            openLink(id)
        } catch (e: PhoneError) {
            reply(buildJsonObject { put("ok", false); put("code", e.code); put("error", e.message ?: e.code) })
            return true
        } catch (e: Exception) {
            reply(buildJsonObject { put("ok", false); put("code", "failed"); put("error", e.message ?: e.javaClass.simpleName) })
            return true
        }
        open[id] = link
        try {
            socket.soTimeout = 0
            reply(buildJsonObject { put("ok", true); put("id", id) })
            Log.i(TAG, "serial $id open")
            SerialRelay(link, socket.inputStream, out).run()
        } finally {
            open.remove(id)
            runCatching { link.close() }
            Log.i(TAG, "serial $id closed")
        }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun openLink(id: String): SerialLink = when {
        id == LOOPBACK && withLoopback -> LoopbackLink()
        id.startsWith("usb-") -> {
            val driver = UsbSerialProber.getDefaultProber().findAllDrivers(usb)
                .firstOrNull { "usb-${it.device.deviceId}" == id }
                ?: throw PhoneError("not_found", "no USB serial device $id: is it still plugged in?")
            if (!usb.hasPermission(driver.device)) {
                val pi = PendingIntent.getBroadcast(context, 0, Intent(ACTION_USB).setPackage(context.packageName),
                    PendingIntent.FLAG_MUTABLE)
                usb.requestPermission(driver.device, pi)
                waitFor(60) { usb.hasPermission(driver.device) }
                    || throw PhoneError("no_permission", "access to the USB device wasn't allowed on the phone")
            }
            val conn = usb.openDevice(driver.device) ?: throw PhoneError("failed", "Android couldn't open the USB device")
            val port = driver.ports.first()
            try { port.open(conn) } catch (e: Exception) { conn.close(); throw PhoneError("failed", "couldn't open the port: ${e.message}") }
            UsbLink(port, conn)
        }
        id.startsWith("bt-") && id.length == 15 -> {
            ensureBluetoothPermission()
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                ?: throw PhoneError("unavailable", "this phone has no Bluetooth")
            if (!adapter.isEnabled) throw PhoneError("off", "Bluetooth is off: turn it on in the phone's quick settings")
            val mac = id.removePrefix("bt-").uppercase().chunked(2).joinToString(":")
            val dev = adapter.getRemoteDevice(mac)
            adapter.cancelDiscovery()
            val sock = try {
                dev.createRfcommSocketToServiceRecord(SPP).also { it.connect() }
            } catch (e: Exception) {
                // Some cheap modules only accept unauthenticated connections.
                runCatching { dev.createInsecureRfcommSocketToServiceRecord(SPP).also { it.connect() } }.getOrElse {
                    throw PhoneError("failed", "couldn't connect to ${dev.name ?: mac}: is it on and in range?")
                }
            }
            BluetoothLink(sock)
        }
        else -> throw PhoneError("not_found", "no serial device called $id (see androlinux-phone serial list)")
    }

    private fun hasBluetoothPermission() = Build.VERSION.SDK_INT < 31 ||
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Asks for Bluetooth access with Android's own dialog, and waits up to a minute for the answer. */
    private fun ensureBluetoothPermission() {
        if (hasBluetoothPermission()) return
        val ask = Intent(context, PermissionActivity::class.java)
            .putExtra(PermissionActivity.EXTRA_PERMISSIONS, arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (AppVisibility.inFront) {
            context.startActivity(ask)
        } else {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("linux-messages", "Messages from Linux", NotificationManager.IMPORTANCE_DEFAULT))
            nm.notify("linux", 999, Notification.Builder(context, "linux-messages")
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("Linux wants to use Bluetooth")
                .setContentText("Tap to allow")
                .setContentIntent(PendingIntent.getActivity(context, 999, ask, PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true).build())
        }
        if (!waitFor(60) { hasBluetoothPermission() }) {
            throw PhoneError("no_permission", "Bluetooth access wasn't allowed (Android settings > Apps > AndroLinux > Permissions > Nearby devices)")
        }
    }

    private fun waitFor(seconds: Int, ok: () -> Boolean): Boolean {
        repeat(seconds * 4) { if (ok()) return true; Thread.sleep(250) }
        return ok()
    }

    private fun android.hardware.usb.UsbDevice.manufacturerNameOrNull() = runCatching { manufacturerName }.getOrNull()
    private fun android.hardware.usb.UsbDevice.productNameOrNull() = runCatching { productName }.getOrNull()

    companion object {
        const val LOOPBACK = "test-loopback"
        private const val TAG = "SerialPorts"
        private const val ACTION_USB = "org.androlinux.app.USB_PERMISSION"
        private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
