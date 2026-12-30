package org.androlinux.app.linux

import android.system.Os
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

@Serializable
data class RootfsManifest(
    val name: String,
    val version: String,
    val arch: String,
    val file: String,
    val size: Long,
    val sha256: String,
)

/**
 * Downloads (or takes from a local file, e.g. shared by another phone, a PC or an SD card),
 * verifies and unpacks the Linux image made by rootfs/build_rootfs.py.
 */
class RootfsInstaller(private val paths: LinuxPaths, private val downloadDir: File) {

    sealed interface Progress {
        data class Downloading(val done: Long, val total: Long) : Progress
        data object Verifying : Progress
        data class Unpacking(val files: Int) : Progress
        data object Done : Progress
    }

    /** The Linux files are unpacked. */
    val isInstalled get() = File(paths.rootfs, "etc/androlinux-release").exists()

    /** Unpacked and first-run setup finished (base tools installed). */
    val isSetUp get() = isInstalled && File(paths.rootfs, "var/lib/androlinux/firstrun.done").exists()

    private val json = Json { ignoreUnknownKeys = true }

    fun fetchManifest(url: String): RootfsManifest =
        json.decodeFromString(RootfsManifest.serializer(), open(url).bufferedReader().use { it.readText() })

    /** Download the image named by [manifest], resuming a partial download. */
    fun download(manifestUrl: String, manifest: RootfsManifest, onProgress: (Progress) -> Unit): File {
        val target = File(downloadDir, manifest.file)
        if (target.exists() && target.length() == manifest.size) return target
        val part = File(downloadDir, manifest.file + ".part")
        downloadDir.mkdirs()
        val url = URL(URL(manifestUrl), manifest.file)
        val conn = url.openConnection() as HttpURLConnection
        if (part.exists()) conn.setRequestProperty("Range", "bytes=${part.length()}-")
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        val resumed = conn.responseCode == HttpURLConnection.HTTP_PARTIAL
        if (!resumed) part.delete()
        var done = part.length()
        conn.inputStream.use { input ->
            java.io.FileOutputStream(part, resumed).use { out ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    onProgress(Progress.Downloading(done, manifest.size))
                }
            }
        }
        check(part.renameTo(target)) { "could not save download" }
        return target
    }

    /** Verify [archive] against [sha256] (if given) and unpack it as the Linux world. */
    fun install(archive: File, sha256: String?, cpuCount: Int, onProgress: (Progress) -> Unit) {
        if (sha256 != null) {
            onProgress(Progress.Verifying)
            val actual = sha256(archive)
            check(actual.equals(sha256, ignoreCase = true)) {
                "the Linux image is damaged (checksum mismatch). Please download it again."
            }
        }
        val staging = File(paths.rootfs.parentFile, "rootfs.staging")
        staging.deleteRecursively()
        staging.mkdirs()
        archive.inputStream().buffered().use { unpack(it, staging, onProgress) }

        // Fake /proc files for programs that need what Android hides.
        paths.procFakes.mkdirs()
        ProotCommand.procFakeContents(cpuCount).forEach { (name, text) ->
            File(paths.procFakes, name).writeText(text)
        }
        File(staging, "tmp").apply { mkdirs(); Os.chmod(absolutePath, "1777".toInt(8)) }

        paths.rootfs.deleteRecursively()
        check(staging.renameTo(paths.rootfs)) { "could not move Linux into place" }
        onProgress(Progress.Done)
    }

    private fun unpack(input: InputStream, dest: File, onProgress: (Progress) -> Unit) {
        val hardLinks = mutableListOf<Pair<File, File>>()
        var count = 0
        TarArchiveInputStream(XZCompressorInputStream(BufferedInputStream(input))).use { tar ->
            while (true) {
                val e: TarArchiveEntry = tar.nextEntry ?: break
                val name = e.name.removePrefix("./").trimEnd('/')
                if (name.isEmpty() || name == ".") continue
                // Check the name itself, not canonical paths: the image legitimately
                // contains absolute symlinks that point into Linux's own /usr.
                check(!name.startsWith("/") && name.split('/').none { it == ".." }) {
                    "unsafe path in image: ${e.name}"
                }
                val out = File(dest, name)
                out.parentFile?.mkdirs()
                when {
                    e.isDirectory -> { out.mkdirs(); chmod(out, e.mode) }
                    e.isSymbolicLink -> { out.delete(); Os.symlink(e.linkName, out.absolutePath) }
                    e.isLink -> hardLinks += out to File(dest, e.linkName.removePrefix("./"))
                    e.isFile -> {
                        out.outputStream().use { tar.copyTo(it) }
                        chmod(out, e.mode)
                    }
                    // Device nodes, FIFOs: skipped. /dev comes from Android via proot -b /dev.
                    else -> {}
                }
                if (++count % 500 == 0) onProgress(Progress.Unpacking(count))
            }
        }
        // Android forbids hard links for apps; copy instead.
        for ((link, target) in hardLinks) {
            if (target.exists()) target.copyTo(link, overwrite = true).also { chmod(it, 0b111_101_101) }
        }
        onProgress(Progress.Unpacking(count))
    }

    private fun chmod(f: File, mode: Int) = runCatching { Os.chmod(f.absolutePath, mode and 0b111_111_111) }

    private fun open(url: String): InputStream =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000; readTimeout = 30_000
        }.inputStream

    companion object {
        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
