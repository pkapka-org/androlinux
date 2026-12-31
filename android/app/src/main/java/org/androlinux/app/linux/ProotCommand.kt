package org.androlinux.app.linux

import java.io.File

/**
 * Where everything lives on the phone. Built from Context in [Paths.from];
 * plain values here so the command builder can be unit-tested on a computer.
 */
data class LinuxPaths(
    /** Android's native library folder: holds libproot.so and libproot-loader.so. */
    val nativeLibDir: File,
    /** The unpacked Debian root filesystem. */
    val rootfs: File,
    /** Scratch folder for proot itself (outside the rootfs). */
    val prootTmp: File,
    /** Phone storage to show inside Linux as /sdcard, if the user allowed it. */
    val sharedStorage: File? = null,
    /**
     * Compatibility mode: turn off proot's seccomp acceleration. Slower, but some
     * Android 16 devices hang on fork without it (termux/proot issue #397).
     */
    val compatMode: Boolean = false,
) {
    val proot get() = File(nativeLibDir, "libproot.so")
    val loader get() = File(nativeLibDir, "libproot-loader.so")
    val loader32 get() = File(nativeLibDir, "libproot-loader32.so")
    val vaultSocketOutside get() = File(rootfs, VAULT_SOCKET_INSIDE.removePrefix("/"))
    val phoneSocketOutside get() = File(rootfs, PHONE_SOCKET_INSIDE.removePrefix("/"))
    val procFakes get() = File(rootfs.parentFile, "proc-fakes")

    companion object {
        const val VAULT_SOCKET_INSIDE = "/run/androlinux/vault.sock"
        const val PHONE_SOCKET_INSIDE = "/run/androlinux/phone.sock"
    }
}

/** Which Linux image architecture fits this device (Debian's names). */
fun linuxArchFor(abis: List<String>): String? = abis.firstNotNullOfOrNull {
    when (it) {
        "arm64-v8a" -> "arm64"
        "x86_64" -> "amd64"
        else -> null
    }
}

/** Builds the proot command that enters the Linux world. */
object ProotCommand {

    const val LINUX_PATH =
        "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

    /**
     * Files in /proc that Android hides from apps (since Android 8) but Linux
     * programs like `top`, `ps` and `free` read. Fake copies are bound over them.
     */
    val PROC_FAKES = listOf("loadavg", "stat", "vmstat", "uptime")

    data class Spec(val argv: List<String>, val env: Map<String, String>)

    fun build(
        paths: LinuxPaths,
        command: List<String>,
        workdir: String = "/root",
        extraEnv: Map<String, String> = emptyMap(),
        hasLoader32: (LinuxPaths) -> Boolean = { it.loader32.exists() },
        readableProc: (String) -> Boolean = { File("/proc/$it").canRead() },
    ): Spec {
        require(command.isNotEmpty()) { "command must not be empty" }
        val root = paths.rootfs.absolutePath
        val argv = mutableListOf(
            paths.proot.absolutePath,
            "--kill-on-exit",
            "--link2symlink",     // Android's filesystem forbids hard links for apps
            "-0",                 // you are root inside: sudo apt just works
            "-r", root,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "/proc/self/fd:/dev/fd",
            "-b", "$root/tmp:/dev/shm",
            "-w", workdir,
        )
        for (name in PROC_FAKES) {
            if (!readableProc(name)) {
                argv += listOf("-b", "${File(paths.procFakes, name).absolutePath}:/proc/$name")
            }
        }
        paths.sharedStorage?.let { argv += listOf("-b", "${it.absolutePath}:/sdcard") }

        // Start from a clean environment so Android's variables don't leak in.
        val linuxEnv = linkedMapOf(
            "HOME" to "/root",
            "USER" to "root",
            "LANG" to "C.UTF-8",
            "TERM" to "xterm-256color",
            "TMPDIR" to "/tmp",
            "PATH" to LINUX_PATH,
            "HOODFIT_VAULT_SOCKET" to LinuxPaths.VAULT_SOCKET_INSIDE,
            "ANDROLINUX_PHONE_SOCKET" to LinuxPaths.PHONE_SOCKET_INSIDE,
        )
        linuxEnv.putAll(extraEnv)
        argv += "/usr/bin/env"
        argv += "-i"
        argv += linuxEnv.map { (k, v) -> "$k=$v" }
        argv += command

        val prootEnv = linkedMapOf(
            "PROOT_LOADER" to paths.loader.absolutePath,
            "PROOT_TMP_DIR" to paths.prootTmp.absolutePath,
            "LD_LIBRARY_PATH" to paths.nativeLibDir.absolutePath, // libtalloc.so, libandroid-shmem.so
        )
        // 32-bit programs (armv7 on ARM phones). Not every build ships this loader.
        if (hasLoader32(paths)) prootEnv["PROOT_LOADER_32"] = paths.loader32.absolutePath
        if (paths.compatMode) prootEnv["PROOT_NO_SECCOMP"] = "1"
        return Spec(argv, prootEnv)
    }

    /** Interactive login shell. */
    fun shell(paths: LinuxPaths) = build(paths, listOf("/bin/bash", "--login"))

    /** One-time setup: apt update + base tools + chosen packs. */
    fun firstRun(paths: LinuxPaths, packs: List<String>) =
        build(paths, listOf("/bin/sh", "/usr/local/lib/androlinux/firstrun.sh") + packs)

    /** Run hoodfit (used by the Hardware screen so the GUI and CLI share one implementation). */
    fun hoodfit(paths: LinuxPaths, args: List<String>) =
        build(paths, listOf("/usr/bin/python3", "/usr/local/bin/hoodfit") + args)

    /** Contents for the fake /proc files. Values are plausible and static. */
    fun procFakeContents(cpuCount: Int): Map<String, String> {
        val cpuLines = (0 until cpuCount).joinToString("") { "cpu$it 0 0 0 0 0 0 0 0 0 0\n" }
        return mapOf(
            "loadavg" to "0.12 0.07 0.02 2/165 1000\n",
            "stat" to "cpu  0 0 0 0 0 0 0 0 0 0\n$cpuLines" +
                "intr 0\nctxt 0\nbtime 0\nprocesses 0\nprocs_running 1\nprocs_blocked 0\n",
            "vmstat" to "nr_free_pages 0\npgpgin 0\npgpgout 0\npswpin 0\npswpout 0\n",
            "uptime" to "100.00 100.00\n",
        )
    }
}
