package org.androlinux.app.phone

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PhoneProtocolTest {
    private class FakePhone : Phone {
        var clip = ""
        val calls = mutableListOf<String>()
        override fun clipboardGet() = clip
        override fun clipboardSet(text: String) { clip = text }
        override fun notify(id: Int?, title: String, text: String): Int { calls += "notify $title|$text"; return id ?: 1000 }
        override fun openUri(uri: String) { calls += "uri $uri" }
        override fun openFile(file: File, mime: String?) { calls += "file ${file.name} $mime" }
        override fun shareText(text: String) { calls += "share-text $text" }
        override fun shareFile(file: File, mime: String?) { calls += "share-file ${file.name} $mime" }
    }

    private lateinit var tmp: File
    private lateinit var rootfs: File
    private lateinit var storage: File
    private val phone = FakePhone()
    private lateinit var protocol: PhoneProtocol

    @Before fun setUp() {
        tmp = Files.createTempDirectory("phone").toFile()
        rootfs = File(tmp, "rootfs").apply { mkdirs() }
        storage = File(tmp, "storage").apply { mkdirs() }
        File(rootfs, "root").mkdirs()
        File(rootfs, "root/report.pdf").writeText("pdf")
        File(storage, "Download").mkdirs()
        File(storage, "Download/photo.jpg").writeText("jpg")
        protocol = PhoneProtocol(phone, LinuxFiles(rootfs, storage))
    }

    @After fun tearDown() { tmp.deleteRecursively() }

    private fun call(json: String): JsonObject = Json.parseToJsonElement(protocol.handleLine(json)).jsonObject
    private fun JsonObject.ok() = this["ok"]!!.jsonPrimitive.content == "true"
    private fun JsonObject.code() = this["code"]?.jsonPrimitive?.content

    @Test fun ping() {
        val r = call("""{"op":"ping"}""")
        assertTrue(r.ok())
        assertEquals("1", r["version"]!!.jsonPrimitive.content)
    }

    @Test fun clipboardRoundTrip() {
        assertTrue(call("""{"op":"clipboard_set","text":"héllo\nworld"}""").ok())
        assertEquals("héllo\nworld", call("""{"op":"clipboard_get"}""")["text"]!!.jsonPrimitive.content)
    }

    @Test fun notifications() {
        val r = call("""{"op":"notify","title":"Build done","text":"0 errors"}""")
        assertTrue(r.ok()); assertEquals("1000", r["id"]!!.jsonPrimitive.content)
        assertEquals("7", call("""{"op":"notify","title":"x","id":7}""")["id"]!!.jsonPrimitive.content)
        assertEquals("bad_request", call("""{"op":"notify","title":"  "}""").code())
        assertEquals("notify Build done|0 errors", phone.calls.first())
    }

    @Test fun openLinksAndFiles() {
        assertTrue(call("""{"op":"open","target":"https://example.org/a?b=1"}""").ok())
        assertTrue(call("""{"op":"open","target":"mailto:someone@example.org"}""").ok())
        assertTrue(call("""{"op":"open","target":"/root/report.pdf"}""").ok())
        assertTrue(call("""{"op":"open","target":"/sdcard/Download/photo.jpg"}""").ok())
        assertEquals(listOf("uri https://example.org/a?b=1", "uri mailto:someone@example.org",
            "file report.pdf application/pdf", "file photo.jpg image/jpeg"), phone.calls)
    }

    @Test fun share() {
        assertTrue(call("""{"op":"share","text":"look at this"}""").ok())
        assertTrue(call("""{"op":"share","path":"/root/report.pdf"}""").ok())
        assertEquals(listOf("share-text look at this", "share-file report.pdf application/pdf"), phone.calls)
    }

    @Test fun refusesPathsOutsideLinux() {
        // Climbing out of Linux with ".." is refused.
        assertEquals("bad_path", call("""{"op":"open","target":"/root/../../../../etc/hosts"}""").code())
        assertEquals("bad_path", call("""{"op":"open","target":"/proc/self/environ"}""").code())
        assertEquals("bad_path", call("""{"op":"open","target":"relative.txt"}""").code())
        assertEquals("not_found", call("""{"op":"open","target":"/root"}""").code())   // a folder
        assertEquals("bad_path", call("""{"op":"open","target":"file:///etc/hosts"}""").code())
        // A symlink in the rootfs pointing at the phone's own files.
        val secret = File(tmp, "app-secret.txt").apply { writeText("x") }
        Files.createSymbolicLink(File(rootfs, "root/link.txt").toPath(), secret.toPath())
        assertEquals("bad_path", call("""{"op":"open","target":"/root/link.txt"}""").code())
        assertTrue(phone.calls.isEmpty())
    }

    @Test fun noSharedStorage() {
        val p = PhoneProtocol(phone, LinuxFiles(rootfs, null))
        val r = Json.parseToJsonElement(p.handleLine("""{"op":"open","target":"/sdcard/Download/photo.jpg"}""")).jsonObject
        assertEquals("no_storage", r.code())
    }

    @Test fun badRequests() {
        assertEquals("protocol", call("not json").code())
        assertEquals("unknown_op", call("""{"op":"format_disk"}""").code())
        assertEquals("bad_request", call("""{"op":"clipboard_set"}""").code())
        assertEquals("too_big", call("""{"op":"clipboard_set","text":"${"a".repeat(PhoneProtocol.MAX_TEXT + 1)}"}""").code())
    }

    @Test fun serialRequests() {
        val calls = mutableListOf<String>()
        val serial = object : org.androlinux.app.serial.SerialService {
            override fun list() = listOf(org.androlinux.app.serial.SerialDeviceInfo("usb-7", "usb", "CH340", "1a86:7523", false)) to "off"
            override fun control(id: String, dtr: Boolean?, rts: Boolean?, pulseMs: Int?) { calls += "$id $dtr $rts $pulseMs" }
        }
        val p = PhoneProtocol(phone, LinuxFiles(rootfs, storage), serial)
        val list = Json.parseToJsonElement(p.handleLine("""{"op":"serial_list"}""")).jsonObject
        assertEquals("off", list["bluetooth"]!!.jsonPrimitive.content)
        assertTrue(list.toString().contains("\"id\":\"usb-7\""))
        p.handleLine("""{"op":"serial_control","id":"usb-7","dtr":false,"rts":false,"pulse_ms":250}""")
        assertEquals(listOf("usb-7 false false 250"), calls)
        // Without serial support (and for the plain protocol test above) it says so.
        assertEquals("unavailable", call("""{"op":"serial_list"}""").code())
    }

    @Test fun uriDetection() {
        assertTrue(PhoneProtocol.isUri("https://x.org")); assertTrue(PhoneProtocol.isUri("tel:+123"))
        assertFalse(PhoneProtocol.isUri("/root/a.txt")); assertFalse(PhoneProtocol.isUri("file:///a"))
        assertFalse(PhoneProtocol.isUri("content://x/y"))
    }
}
