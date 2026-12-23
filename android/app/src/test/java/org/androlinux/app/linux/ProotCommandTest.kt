package org.androlinux.app.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProotCommandTest {
    private val paths = LinuxPaths(
        nativeLibDir = File("/data/app/x/lib/arm64"),
        rootfs = File("/data/data/org.androlinux.app/files/linux/rootfs"),
        prootTmp = File("/data/data/org.androlinux.app/cache/proot"),
    )

    @Test fun shellCommandShape() {
        val spec = ProotCommand.build(paths, listOf("/bin/bash", "--login")) { true }
        assertEquals("/data/app/x/lib/arm64/libproot.so", spec.argv.first())
        assertTrue("-0" in spec.argv)
        assertTrue("--link2symlink" in spec.argv)
        val r = spec.argv.indexOf("-r")
        assertEquals(paths.rootfs.absolutePath, spec.argv[r + 1])
        assertEquals(listOf("/bin/bash", "--login"), spec.argv.takeLast(2))
        assertTrue("HOODFIT_VAULT_SOCKET=/run/androlinux/vault.sock" in spec.argv)
        assertEquals("/data/app/x/lib/arm64/libproot-loader.so", spec.env["PROOT_LOADER"])
    }

    @Test fun androidEnvironmentDoesNotLeakIn() {
        val spec = ProotCommand.build(paths, listOf("true")) { true }
        val i = spec.argv.indexOf("/usr/bin/env")
        assertEquals("-i", spec.argv[i + 1])
    }

    @Test fun hiddenProcFilesAreFaked() {
        val spec = ProotCommand.build(paths, listOf("top")) { it != "stat" }
        assertTrue(spec.argv.any { it.endsWith("proc-fakes/stat:/proc/stat") })
        assertFalse(spec.argv.any { it.endsWith(":/proc/loadavg") })
    }

    @Test fun sharedStorageIsOptional() {
        assertFalse(ProotCommand.build(paths, listOf("ls")) { true }.argv.any { it.endsWith(":/sdcard") })
        val withStorage = paths.copy(sharedStorage = File("/storage/emulated/0"))
        assertTrue(ProotCommand.build(withStorage, listOf("ls")) { true }.argv.contains("/storage/emulated/0:/sdcard"))
    }

    @Test fun vaultSocketIsInsideRootfs() {
        assertEquals(File(paths.rootfs, "run/androlinux/vault.sock"), paths.vaultSocketOutside)
    }

    @Test fun firstRunPassesPacks() {
        val spec = ProotCommand.firstRun(paths, listOf("coding", "office"))
        assertEquals(listOf("/bin/sh", "/usr/local/lib/androlinux/firstrun.sh", "coding", "office"), spec.argv.takeLast(4))
    }

    @Test fun procFakesCoverEveryCore() {
        val stat = ProotCommand.procFakeContents(8)["stat"]!!
        assertTrue(stat.contains("cpu7 "))
        assertFalse(stat.contains("cpu8 "))
    }

    @Test fun loader32OnlyWhenShipped() {
        val with = ProotCommand.build(paths, listOf("ls"), hasLoader32 = { true }) { true }
        val without = ProotCommand.build(paths, listOf("ls"), hasLoader32 = { false }) { true }
        assertEquals("/data/app/x/lib/arm64/libproot-loader32.so", with.env["PROOT_LOADER_32"])
        assertFalse(without.env.containsKey("PROOT_LOADER_32"))
    }

    @Test fun compatModeTurnsOffSeccomp() {
        assertFalse(ProotCommand.build(paths, listOf("ls")) { true }.env.containsKey("PROOT_NO_SECCOMP"))
        assertEquals("1", ProotCommand.build(paths.copy(compatMode = true), listOf("ls")) { true }.env["PROOT_NO_SECCOMP"])
    }

    @Test fun archForDevice() {
        assertEquals("arm64", linuxArchFor(listOf("arm64-v8a", "armeabi-v7a")))
        assertEquals("amd64", linuxArchFor(listOf("x86_64", "x86")))
        assertEquals(null, linuxArchFor(listOf("armeabi-v7a")))
    }
}
