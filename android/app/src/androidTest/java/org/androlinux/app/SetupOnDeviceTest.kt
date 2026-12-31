package org.androlinux.app

import android.content.Intent
import android.view.KeyEvent
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.androlinux.app.linux.ProotCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runners.MethodSorters
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * End-to-end check on a real device or emulator, the way a person would use the app:
 * Linux image in place -> tap "Set up" -> home screen -> Linux commands work -> terminal opens.
 *
 * The test runs inside the app's own process, so Linux runs under the same Android
 * restrictions (seccomp filter, SELinux) as for real users.
 *
 * Then the desktop: installs the desktop pack, switches the mouse to direct mode from the
 * terminal (sudo hoodfit input set ...), opens an app from the dock with a tap, and types a
 * command into it on the see-through keyboard.
 *
 * Instrumentation arguments:
 *   rootfsFile  path readable by the shell (e.g. /data/local/tmp/rootfs.tar.xz) holding the
 *               image; if absent, the image is downloaded from the app's release address.
 *   network     "false" to skip the apt install check (offline devices).
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class SetupOnDeviceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val app get() = instrumentation.targetContext.applicationContext as AndroLinuxApp
    private val args = InstrumentationRegistry.getArguments()
    private val pkg = "org.androlinux.app"

    @Test(timeout = 50 * 60 * 1000L)
    fun a_setupThenLinuxWorks() {
        log("device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ABIs ${Build.SUPPORTED_ABIS.joinToString()}")
        allowWithoutDialogs()
        putImageInPlace()

        // Start the app and go through setup with no extra packs (keeps the test short).
        instrumentation.targetContext.startActivity(
            instrumentation.targetContext.packageManager.getLaunchIntentForPackage(pkg)!!
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        assertNotNull("setup screen not shown", waitText("Set up my Linux computer", 120))
        untickPacks()
        screenshot("01-setup")
        device.findObject(By.text("Set up my Linux computer")).click()

        val home = waitText("Your Linux computer is running.", 45 * 60, logSetup = true)
        screenshot("02-after-setup")
        assertNotNull("setup did not reach the home screen", home)
        log("compatibility mode after setup: ${app.compatMode}")

        // Linux works, inside the app's process.
        assertEquals(expectedArch(), linux("uname -m").trim())
        assertTrue(linux("python3 --version").startsWith("Python 3"))
        assertTrue(linux("realpath /etc/passwd").trim() == "/etc/passwd")
        assertTrue(linux("apt-get check; echo rc=\$?").contains("rc=0"))
        assertTrue(linux("hoodfit status --offline").contains("Nothing plugged in"))

        // Phone access: Linux uses the phone's clipboard and notifications through the app.
        val status = linux("androlinux-phone status")
        assertTrue("phone bridge: $status", status.contains("connected to the phone"))
        linux("echo -n copied-in-linux | termux-clipboard-set")
        assertEquals("copied-in-linux", linux("androlinux-phone clipboard get").trim())
        assertTrue(linux("notify-send 'Hello from Linux' 'phone bridge works'; echo rc=\$?").contains("rc=0"))
        device.openNotification()
        val shown = device.wait(Until.findObject(By.textContains("phone bridge works")), 10_000)
        screenshot("02b-notification")
        device.pressBack()
        assertNotNull("Linux notification not shown", shown)

        // Serial ports: the debug build's loopback device stands in for a USB or Bluetooth board.
        // A Linux program opens the port at 9600 baud, writes, and reads the answer back.
        File(app.paths.rootfs, "tmp/serial-test.py").writeText(
            """
            import os, select, termios, time, tty
            fd = os.open("/run/androlinux/tty/test-loopback", os.O_RDWR | os.O_NOCTTY)
            tty.setraw(fd)
            a = termios.tcgetattr(fd); a[4] = a[5] = termios.B9600; termios.tcsetattr(fd, termios.TCSANOW, a)
            time.sleep(0.8)
            def ask(msg):
                os.write(fd, msg); out = b""; end = time.time() + 10
                while b"\n" not in out and time.time() < end:
                    if select.select([fd], [], [], 0.5)[0]:
                        out += os.read(fd, 200)
                return out.decode().strip()
            print("echo:", ask(b"hello board\n"))
            print("device:", ask(b"PARAMS?\n"))
            os.close(fd)
            """.trimIndent() + "\n"
        )
        val serial = linux("androlinux-phone serial list; androlinux-phone serial open test-loopback && " +
            "python3 /tmp/serial-test.py; androlinux-phone serial close test-loopback; echo closed=\$?")
        assertTrue("serial list: $serial", serial.contains("test-loopback"))
        assertTrue("serial open: $serial", serial.contains("Serial port ready: /run/androlinux/tty/test-loopback"))
        assertTrue("serial echo: $serial", serial.contains("echo: hello board"))
        assertTrue("serial settings: $serial", serial.contains("device: params=9600 8N1 dtr=1 rts=1"))
        assertTrue("serial close: $serial", serial.contains("closed=0"))
        if (args.getString("network") != "false") {
            val out = linux("sudo apt-get install -y -q cowsay >/tmp/i.log 2>&1; echo rc=\$?; /usr/games/cowsay ok")
            assertTrue("apt install failed:\n$out", out.contains("rc=0"))
        }

        // The terminal screen opens.
        device.findObject(By.text("Terminal")).click()
        device.waitForIdle(10_000)
        Thread.sleep(15_000)
        screenshot("03-terminal")
    }

    @Test(timeout = 60 * 60 * 1000L)
    fun b_desktopWorks() {
        assumeTrue("setup didn't finish", app.installer.isSetUp)
        assumeTrue("desktop test needs the network", args.getString("network") != "false")
        allowWithoutDialogs()
        val install = linux("androlinux-pack install desktop >/tmp/desktop-install.log 2>&1; echo rc=\$?; tail -3 /tmp/desktop-install.log")
        assertTrue("desktop pack didn't install:\n$install", install.contains("rc=0"))
        // Settings are changed from the terminal, the same way people do it.
        assertTrue(linux("sudo hoodfit input set mouse.mode direct; hoodfit input show | grep mouse.mode").contains("direct"))

        instrumentation.targetContext.startActivity(
            instrumentation.targetContext.packageManager.getLaunchIntentForPackage(pkg)!!
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        assertNotNull(waitText("Desktop", 60))
        device.findObject(By.text("Desktop")).click()

        // Wait for Xfce (panel and desktop icons) to be up, then give it time to draw.
        val end = System.currentTimeMillis() + 5 * 60_000
        var up = ""
        while (System.currentTimeMillis() < end) {
            up = linux("cat /run/androlinux/display 2>/dev/null; pgrep -x xfce4-panel >/dev/null && echo panel; pgrep -x xfdesktop >/dev/null && echo icons")
            if (up.contains("panel") && up.contains("icons")) break
            device.findObject(By.text("Wait"))?.click()
            Thread.sleep(5_000)
        }
        assertTrue("desktop didn't start: $up", up.contains("panel") && up.contains("icons"))
        Thread.sleep(15_000)
        screenshot("04-desktop")

        // Tap the dock's Terminal launcher (desktop pixel 155, 577: bottom-left, after "Applications").
        val (x, y) = screenPoint(155f, 577f)
        log("tapping dock terminal at $x,$y")
        device.click(x, y)
        var term = ""
        for (i in 1..20) {
            term = linux("pgrep -x xfce4-terminal || true")
            if (term.isNotBlank()) break
            Thread.sleep(2_000)
        }
        assertTrue("tapping the dock didn't open the terminal", term.isNotBlank())
        Thread.sleep(6_000)
        screenshot("05-terminal-window")

        // Show the see-through keyboard and type a command into the terminal window.
        // Swipe up = keyboard (gesture.swipe-up). The ⌨ button is the fallback.
        val (cx, cy) = screenPoint(1000f, 400f)
        val lift = (device.displayHeight.coerceAtMost(device.displayWidth) * 0.45f).toInt()
        device.swipe(cx, cy, cx, cy - lift, 6)
        if (device.wait(Until.findObject(By.text("Enter")), 5_000) == null) {
            log("swipe up didn't show the keyboard; using the button")
            device.wait(Until.findObject(By.desc("Keyboard")), 5_000)?.click()
        }
        assertNotNull("keyboard not shown", device.wait(Until.findObject(By.text("Enter")), 10_000))
        screenshot("06-keyboard")
        for (key in listOf("t", "o", "u", "c", "h", "space", "k", "b", "o", "k", "Enter")) {
            device.findObject(By.text(key)).click()
            Thread.sleep(250)
        }
        var typed = ""
        for (i in 1..10) {
            typed = linux("test -f /root/kbok && echo typed-ok || true")
            if (typed.contains("typed-ok")) break
            Thread.sleep(1_000)
        }
        screenshot("07-typed")
        assertTrue("keyboard typing didn't reach Linux", typed.contains("typed-ok"))

        // A physical keyboard (USB-C or Bluetooth): key presses arrive as key events.
        device.findObject(By.text("⌄"))?.click()
        Thread.sleep(1_000)
        for (code in listOf(KeyEvent.KEYCODE_T, KeyEvent.KEYCODE_O, KeyEvent.KEYCODE_U, KeyEvent.KEYCODE_C,
                KeyEvent.KEYCODE_H, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_H, KeyEvent.KEYCODE_W,
                KeyEvent.KEYCODE_O, KeyEvent.KEYCODE_K)) {
            device.pressKeyCode(code)
            Thread.sleep(150)
        }
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
        var hw = ""
        for (i in 1..10) {
            hw = linux("test -f /root/hwok && echo hw-ok || true")
            if (hw.contains("hw-ok")) break
            Thread.sleep(1_000)
        }
        screenshot("07b-hardware-keys")
        assertTrue("physical keyboard keys didn't reach Linux", hw.contains("hw-ok"))

        // Swipe right = right click (the desktop menu). Checked by eye in the screenshot.
        val (mx, my) = screenPoint(900f, 300f)
        val right = (device.displayWidth.coerceAtLeast(device.displayHeight) * 0.2f).toInt()
        device.swipe(mx - right / 2, my, mx + right / 2, my, 6)
        Thread.sleep(3_000)
        screenshot("08-swipe-right-menu")
        linux("sudo hoodfit input reset mouse.mode")
    }

    /** Screen point showing desktop pixel (dx, dy): the desktop is fitted and centred, landscape. */
    private fun screenPoint(dx: Float, dy: Float): Pair<Int, Int> {
        val w = maxOf(device.displayWidth, device.displayHeight).toFloat()
        val h = minOf(device.displayWidth, device.displayHeight).toFloat()
        val desk = Regex("""(\d+)x(\d+)""").find(linux("cat /run/androlinux/desktop-size"))
        val dw = desk?.groupValues?.get(1)?.toFloat() ?: 1332f
        val dh = desk?.groupValues?.get(2)?.toFloat() ?: 600f
        val scale = minOf(w / dw, h / dh)
        val ox = (w - dw * scale) / 2; val oy = (h - dh * scale) / 2
        return (ox + dx * scale).toInt() to (oy + dy * scale).toInt()
    }

    /** Run [script] in Linux with the app's own proot command; returns combined output. */
    private fun linux(script: String): String {
        val spec = ProotCommand.build(app.paths, listOf("/bin/sh", "-c", script))
        val p = ProcessBuilder(spec.argv)
            .apply { environment().putAll(spec.env) }
            .redirectErrorStream(true)
            .directory(app.paths.rootfs)
            .start()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue("timed out: $script", p.waitFor(30, TimeUnit.MINUTES))
        log("$ $script\n$out")
        return out
    }

    private fun expectedArch() = when (app.linuxArch) {
        "arm64" -> "aarch64"
        "amd64" -> "x86_64"
        else -> error("unsupported device")
    }

    /** Grant what the setup screen would ask for, so system dialogs don't block the test. */
    private fun allowWithoutDialogs() {
        shell("dumpsys deviceidle whitelist +$pkg")
        if (Build.VERSION.SDK_INT >= 33) shell("pm grant $pkg android.permission.POST_NOTIFICATIONS")
    }

    /** Unpack the Linux image the way the setup screen does, from a test file or a download. */
    private fun putImageInPlace() {
        val installer = app.installer
        if (installer.isInstalled) return
        val cores = Runtime.getRuntime().availableProcessors()
        val path = args.getString("rootfsFile")
        val started = System.currentTimeMillis()
        if (path != null) {
            // The app can't read /data/local/tmp; the shell can, so copy through it.
            val copy = File(instrumentation.targetContext.cacheDir, "test-rootfs.tar.xz")
            instrumentation.uiAutomation.executeShellCommand("cat $path").use { pfd ->
                android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { i ->
                    copy.outputStream().use { i.copyTo(it) }
                }
            }
            assertTrue("rootfsFile $path is empty or unreadable", copy.length() > 1_000_000)
            installer.install(copy, null, cores) {}
            copy.delete()
        } else {
            val manifest = installer.fetchManifest(app.manifestUrl)
            val file = installer.download(app.manifestUrl, manifest) {}
            installer.install(file, manifest.sha256, cores) {}
        }
        log("image unpacked in ${(System.currentTimeMillis() - started) / 1000}s")
        assertTrue(installer.isInstalled)
    }

    private fun untickPacks() {
        // The Coding pack is ticked by default; untick it.
        device.findObject(By.textStartsWith("Coding"))?.click()
        device.waitForIdle(5_000)
    }

    /** Wait for [text], dismissing "isn't responding" dialogs (slow emulators). */
    private fun waitText(text: String, seconds: Int, logSetup: Boolean = false): Any? {
        val end = System.currentTimeMillis() + seconds * 1000L
        var lastLog = 0L
        while (System.currentTimeMillis() < end) {
            device.findObject(By.text(text))?.let { return it }
            device.findObject(By.text("Wait"))?.click()
            if (logSetup && System.currentTimeMillis() - lastLog > 60_000) {
                lastLog = System.currentTimeMillis()
                device.findObject(By.textContains("[androlinux]"))?.text?.takeLast(300)?.let { log("setup: $it") }
            }
            device.wait(Until.hasObject(By.text(text)), 5_000)
        }
        device.findObject(By.textContains("Setup"))?.text?.takeLast(2000)?.let { log("setup log at timeout:\n$it") }
        return null
    }

    /** Run a shell command and wait for it. The output must be read: closing early breaks the pipe. */
    private fun shell(cmd: String): String =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(cmd)
        ).bufferedReader().use { it.readText() }.also { log("shell: $cmd -> ${it.trim()}") }

    /** Screenshots go to the app's external files folder, which Test Lab can collect. */
    private fun screenshot(name: String) {
        val dir = instrumentation.targetContext.getExternalFilesDir("screenshots") ?: return
        dir.mkdirs()
        device.takeScreenshot(File(dir, "$name.png"))
        log("screenshot ${dir.absolutePath}/$name.png")
    }

    private fun log(msg: String) {
        msg.chunked(3000).forEach { Log.i("AndroLinuxTest", it) }
    }
}
