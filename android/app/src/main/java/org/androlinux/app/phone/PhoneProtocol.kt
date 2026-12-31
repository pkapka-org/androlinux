package org.androlinux.app.phone

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.putJsonObject
import org.androlinux.app.serial.SerialService

/** Something the phone can't do right now, with a code Linux scripts can check. */
class PhoneError(val code: String, message: String) : Exception(message)

/** The phone features Linux can use. On the phone: [AndroidPhone]. In tests: a fake. */
interface Phone {
    fun clipboardGet(): String
    fun clipboardSet(text: String)
    /** Shows a notification; returns its id (to update or replace it later). */
    fun notify(id: Int?, title: String, text: String): Int
    fun openUri(uri: String)
    fun openFile(file: File, mime: String?)
    fun shareText(text: String)
    fun shareFile(file: File, mime: String?)
}

/**
 * Maps a path as Linux sees it to the real file on the phone, the way proot's binds do:
 * /sdcard is the phone's shared storage (if allowed), everything else lives in the rootfs.
 * Only regular files inside those two places can be handed to Android apps.
 */
class LinuxFiles(private val rootfs: File, private val sharedStorage: File?) {
    fun outside(linuxPath: String): File {
        if (!linuxPath.startsWith("/")) throw PhoneError("bad_path", "path must be absolute: $linuxPath")
        val clean = File(linuxPath).normalize().path
        val (base, rest) = when {
            clean == "/sdcard" || clean.startsWith("/sdcard/") -> {
                val storage = sharedStorage ?: throw PhoneError("no_storage", "phone storage isn't shared with Linux")
                storage to clean.removePrefix("/sdcard")
            }
            listOf("/proc", "/sys", "/dev").any { clean == it || clean.startsWith("$it/") } ->
                throw PhoneError("bad_path", "can't share $clean")
            else -> rootfs to clean
        }
        val file = File(base, rest.removePrefix("/"))
        // A symlink in the rootfs may point at the phone's own system folders: refuse those.
        val real = file.canonicalFile
        if (!real.path.startsWith(base.canonicalPath + File.separator) && real != base.canonicalFile) {
            throw PhoneError("bad_path", "$linuxPath points outside Linux")
        }
        if (!real.isFile) throw PhoneError("not_found", "no such file: $linuxPath")
        return real
    }
}

/**
 * The phone protocol spoken with `androlinux-phone` inside Linux over
 * /run/androlinux/phone.sock. One JSON object per line, one request per connection.
 * Must stay in step with rootfs/overlay/usr/lib/python3/dist-packages/androlinux/phone.py.
 */
class PhoneProtocol(private val phone: Phone, private val files: LinuxFiles, private val serial: SerialService? = null) {
    fun handleLine(line: String): String {
        val req = try {
            Json.parseToJsonElement(line).jsonObject
        } catch (e: Exception) {
            return error("protocol", "invalid request").toString()
        }
        return try {
            handle(req)
        } catch (e: PhoneError) {
            error(e.code, e.message ?: e.code)
        } catch (e: Exception) {
            error("failed", e.message ?: e.javaClass.simpleName)
        }.toString()
    }

    fun handle(req: JsonObject): JsonObject {
        fun str(key: String) = (req[key] as? JsonPrimitive)?.contentOrNull
        fun text(key: String): String {
            val t = str(key) ?: throw PhoneError("bad_request", "missing \"$key\"")
            if (t.length > MAX_TEXT) throw PhoneError("too_big", "text is over ${MAX_TEXT / 1024} KB")
            return t
        }
        return when (str("op")) {
            "ping" -> buildJsonObject {
                put("ok", true); put("version", VERSION)
                putJsonArray("features") { FEATURES.forEach { add(JsonPrimitive(it)) } }
            }
            "clipboard_get" -> buildJsonObject { put("ok", true); put("text", phone.clipboardGet()) }
            "clipboard_set" -> { phone.clipboardSet(text("text")); ok() }
            "notify" -> {
                val title = text("title")
                if (title.isBlank()) throw PhoneError("bad_request", "the notification needs a title")
                val id = (req["id"] as? JsonPrimitive)?.intOrNull
                val shown = phone.notify(id, title.take(200), (str("text") ?: "").take(4000))
                buildJsonObject { put("ok", true); put("id", shown) }
            }
            "open" -> {
                val target = text("target").trim()
                if (isUri(target)) phone.openUri(target)
                else phone.openFile(files.outside(target), mimeOf(target))
                ok()
            }
            "share" -> {
                val path = str("path")
                if (path != null) phone.shareFile(files.outside(path), mimeOf(path)) else phone.shareText(text("text"))
                ok()
            }
            "serial_list" -> {
                val s = serial ?: throw PhoneError("unavailable", "serial ports aren't available")
                val (devices, bluetooth) = s.list()
                buildJsonObject {
                    put("ok", true); put("bluetooth", bluetooth)
                    putJsonArray("devices") {
                        devices.forEach { d ->
                            add(buildJsonObject {
                                put("id", d.id); put("kind", d.kind); put("name", d.name); put("detail", d.detail); put("open", d.open)
                            })
                        }
                    }
                }
            }
            "serial_control" -> {
                val s = serial ?: throw PhoneError("unavailable", "serial ports aren't available")
                fun bool(k: String) = (req[k] as? JsonPrimitive)?.booleanOrNull
                s.control(str("id") ?: throw PhoneError("bad_request", "missing \"id\""), bool("dtr"), bool("rts"),
                    (req["pulse_ms"] as? JsonPrimitive)?.intOrNull)
                ok()
            }
            else -> throw PhoneError("unknown_op", "unknown request: ${str("op")}")
        }
    }

    private fun ok() = buildJsonObject { put("ok", true) }
    private fun error(code: String, message: String) =
        buildJsonObject { put("ok", false); put("code", code); put("error", message) }

    companion object {
        const val VERSION = 1
        const val MAX_TEXT = 1 shl 20
        val FEATURES = listOf("clipboard", "notify", "open", "share", "serial")

        /** A link with a scheme (https:, mailto:, tel:, geo:...), not a file path. */
        fun isUri(target: String): Boolean {
            val m = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):").find(target) ?: return false
            return m.groupValues[1].lowercase() !in setOf("file", "content")
        }

        fun mimeOf(path: String): String? = when (path.substringAfterLast('.', "").lowercase()) {
            "txt", "log", "md", "py", "sh", "c", "h", "cpp", "java", "kt", "js", "json", "csv", "xml", "yaml", "yml" -> "text/plain"
            "html", "htm" -> "text/html"
            "pdf" -> "application/pdf"
            "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"; "gif" -> "image/gif"; "webp" -> "image/webp"; "svg" -> "image/svg+xml"
            "mp3" -> "audio/mpeg"; "ogg" -> "audio/ogg"; "wav" -> "audio/wav"
            "mp4" -> "video/mp4"; "webm" -> "video/webm"
            "zip" -> "application/zip"
            "odt" -> "application/vnd.oasis.opendocument.text"
            "ods" -> "application/vnd.oasis.opendocument.spreadsheet"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "apk" -> "application/vnd.android.package-archive"
            else -> null
        }
    }
}
