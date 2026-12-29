package org.androlinux.app

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.androlinux.app.linux.LinuxSessionService
import org.androlinux.app.linux.ProotCommand
import org.androlinux.app.linux.RootfsInstaller
import java.io.File

enum class Screen { Setup, Home, Terminal, Desktop, Hardware, Settings }

@Serializable
data class HardwareRow(val name: String, val type: String, val where: String, val state: String)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val la get() = getApplication<AndroLinuxApp>()

    var screen by mutableStateOf(if (la.installer.isSetUp) Screen.Home else Screen.Setup)
    var setupLog by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var hardware by mutableStateOf<List<HardwareRow>>(emptyList())
        private set
    var hardwareMessage by mutableStateOf("")
        private set

    var service: LinuxSessionService? = null

    val packs = listOf("coding", "web", "notebooks", "office", "desktop")

    private fun log(line: String) { setupLog = (setupLog + line + "\n").takeLast(20_000) }

    /** Download (or take from [localFile]) the Linux image, unpack it, then run first-time setup. */
    fun install(chosenPacks: List<String>, localFile: Uri?) = viewModelScope.launch {
        busy = true
        try {
            if (la.installer.isInstalled) log("Linux is already unpacked. Finishing setup…")
            else withContext(Dispatchers.IO) {
                val installer = la.installer
                val cores = Runtime.getRuntime().availableProcessors()
                val onProgress: (RootfsInstaller.Progress) -> Unit = { p ->
                    when (p) {
                        is RootfsInstaller.Progress.Downloading ->
                            if (p.done % (8L shl 20) < (1 shl 16)) log("Downloading… ${p.done shr 20} / ${p.total shr 20} MB")
                        RootfsInstaller.Progress.Verifying -> log("Checking the download…")
                        is RootfsInstaller.Progress.Unpacking -> if (p.files % 5000 == 0) log("Unpacking… ${p.files} files")
                        RootfsInstaller.Progress.Done -> log("Linux unpacked.")
                    }
                }
                if (localFile != null) {
                    log("Using the Linux image you picked.")
                    val copy = File(la.cacheDir, "picked-rootfs.tar.xz")
                    la.contentResolver.openInputStream(localFile)!!.use { i -> copy.outputStream().use { i.copyTo(it) } }
                    installer.install(copy, null, cores, onProgress)
                    copy.delete()
                } else {
                    log("Getting the Linux image details…")
                    val arch = la.linuxArch ?: error("This device's processor isn't supported yet")
                    val manifest = installer.fetchManifest(la.manifestUrl)
                    if (manifest.arch != arch) error("Image is for ${manifest.arch}, this device needs $arch")
                    log("Linux ${manifest.version} for $arch (${manifest.size shr 20} MB)")
                    val file = installer.download(la.manifestUrl, manifest, onProgress)
                    installer.install(file, manifest.sha256, cores, onProgress)
                }
            }
            LinuxSessionService.start(la)
            var code = runInLinux(ProotCommand.firstRun(la.paths, chosenPacks))
            if (code != 0 && !la.compatMode && lastRunProotCrashed) {
                // proot itself crashed (not apt): some devices need seccomp acceleration off.
                log("Linux stopped unexpectedly. Trying again in compatibility mode…")
                la.compatMode = true
                code = runInLinux(ProotCommand.firstRun(la.paths, chosenPacks))
            }
            if (code != 0 || !la.installer.isSetUp) {
                log("Setup didn't finish (code $code). Check the internet connection and tap the button to try again.")
            } else {
                screen = Screen.Home
            }
        } catch (e: Exception) {
            log("Setup stopped: ${e.message}")
        } finally {
            busy = false
        }
    }

    /** True if [line] shows proot itself failing, rather than a Linux program. */
    private fun isProotCrash(line: String) =
        line.startsWith("proot warning: signal") || line.startsWith("proot error:") || "assertion \"" in line

    /** Whether proot itself crashed during the last [runInLinux]. */
    private var lastRunProotCrashed = false

    /** Run a command in Linux and stream its output into the setup log. Returns the exit code. */
    private suspend fun runInLinux(spec: ProotCommand.Spec): Int = withContext(Dispatchers.IO) {
        // The service binds asynchronously after LinuxSessionService.start().
        var waited = 0
        while (service == null && waited < 10_000) { kotlinx.coroutines.delay(100); waited += 100 }
        val svc = service ?: error("Linux service did not start")
        val proc = svc.startLinuxProcess(spec)
        lastRunProotCrashed = false
        proc.inputStream.bufferedReader().forEachLine {
            if (isProotCrash(it)) lastRunProotCrashed = true
            log(it)
        }
        proc.waitFor()
    }

    fun refreshHardware() = viewModelScope.launch {
        hardwareMessage = "Checking…"
        val svc = service ?: run { hardwareMessage = "Linux is not running"; return@launch }
        val out = withContext(Dispatchers.IO) {
            val p = svc.startLinuxProcess(ProotCommand.hoodfit(la.paths, listOf("status", "--json")))
            p.inputStream.bufferedReader().readText().also { p.waitFor() }
        }
        val json = out.substring(out.indexOf('[').coerceAtLeast(0))
        hardware = runCatching {
            Json.decodeFromString(ListSerializer(HardwareRow.serializer()), json)
        }.getOrElse { emptyList() }
        hardwareMessage = if (hardware.isEmpty())
            "Nothing plugged in. Everything runs on this phone." else ""
    }

    var compatMode: Boolean
        get() = la.compatMode
        set(value) { la.compatMode = value }

    fun setPin(newPin: String, currentPin: String): Boolean =
        la.vault.setPin(newPin.ifEmpty { null }, currentPin.ifEmpty { null })
}
