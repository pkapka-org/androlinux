package org.androlinux.app

import android.app.Application
import android.os.Build
import org.androlinux.app.bridge.KeyVault
import org.androlinux.app.bridge.VaultProtocol
import org.androlinux.app.bridge.BridgeServer
import org.androlinux.app.phone.AndroidPhone
import org.androlinux.app.phone.LinuxFiles
import org.androlinux.app.phone.PhoneProtocol
import org.androlinux.app.serial.SerialPorts
import org.androlinux.app.linux.LinuxPaths
import org.androlinux.app.linux.RootfsInstaller
import org.androlinux.app.linux.linuxArchFor
import java.io.File

class AndroLinuxApp : Application() {

    private val basePaths: LinuxPaths by lazy {
        val base = File(filesDir, "linux")
        LinuxPaths(
            nativeLibDir = File(applicationInfo.nativeLibraryDir),
            rootfs = File(base, "rootfs"),
            prootTmp = File(cacheDir, "proot").apply { mkdirs() },
        )
    }

    private val prefs by lazy { getSharedPreferences("androlinux", MODE_PRIVATE) }

    /** Compatibility mode (see [LinuxPaths.compatMode]). Applies to the next command started. */
    var compatMode: Boolean
        get() = prefs.getBoolean("compat_mode", false)
        set(value) { prefs.edit().putBoolean("compat_mode", value).apply() }

    val paths: LinuxPaths get() = basePaths.copy(compatMode = compatMode)

    /** Debian architecture name for this device's Linux image, or null if unsupported. */
    val linuxArch: String? by lazy { linuxArchFor(Build.SUPPORTED_ABIS.toList()) }

    /** Where this device's image manifest lives. */
    val manifestUrl: String get() = BuildConfig.ROOTFS_BASE_URL + "manifest-${linuxArch ?: "arm64"}.json"

    val vault: VaultProtocol by lazy { VaultProtocol(KeyVault(this)) }

    val vaultServer: BridgeServer by lazy { BridgeServer(paths.vaultSocketOutside, "vault", vault::handleLine) }

    /** Phone access for Linux: clipboard, notifications, opening links and files, sharing. */
    val phoneServer: BridgeServer by lazy {
        val serial = SerialPorts(this, withLoopback = BuildConfig.DEBUG)
        val protocol = PhoneProtocol(AndroidPhone(this), LinuxFiles(paths.rootfs, paths.sharedStorage), serial)
        BridgeServer(paths.phoneSocketOutside, "phone", protocol::handleLine, serial::takeOver)
    }

    val installer: RootfsInstaller by lazy { RootfsInstaller(paths, File(cacheDir, "downloads")) }
}
