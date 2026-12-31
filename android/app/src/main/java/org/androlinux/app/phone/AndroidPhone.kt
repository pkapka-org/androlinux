package org.androlinux.app.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import org.androlinux.app.MainActivity
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Whether one of the app's screens is showing (Android only lets the app in front read the clipboard or open apps). */
object AppVisibility {
    @Volatile var started = 0
    val inFront get() = started > 0
}

/** Phone features for Linux, done the Android way. */
class AndroidPhone(private val context: Context) : Phone {
    private val main = Handler(Looper.getMainLooper())
    private val nextId = AtomicInteger(1000)
    private val nm get() = context.getSystemService(NotificationManager::class.java)

    /** Runs [block] on Android's main thread and waits for its result. */
    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var result: Result<T>? = null
        val done = CountDownLatch(1)
        main.post { result = runCatching(block); done.countDown() }
        if (!done.await(8, TimeUnit.SECONDS)) throw PhoneError("timeout", "the phone didn't answer in time")
        return result!!.getOrThrow()
    }

    override fun clipboardGet(): String = onMain {
        if (!AppVisibility.inFront) {
            throw PhoneError("not_in_front", "Android only lets the app on screen read the clipboard: open AndroLinux and try again")
        }
        val cm = context.getSystemService(ClipboardManager::class.java)
        val clip = cm.primaryClip ?: return@onMain ""
        if (clip.itemCount == 0) "" else clip.getItemAt(0).coerceToText(context).toString()
    }

    override fun clipboardSet(text: String) = onMain {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Linux", text))
    }

    override fun notify(id: Int?, title: String, text: String): Int {
        requireNotifications()
        val shown = id ?: nextId.getAndIncrement()
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        nm.notify(TAG, shown, n)
        return shown
    }

    override fun openUri(uri: String) =
        launch(Intent(Intent.ACTION_VIEW, Uri.parse(uri)), "Open $uri")

    override fun openFile(file: File, mime: String?) {
        val uri = contentUri(file)
        launch(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            "Open ${file.name}",
        )
    }

    override fun shareText(text: String) =
        launch(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null), "Share text from Linux")

    override fun shareFile(file: File, mime: String?) {
        val send = Intent(Intent.ACTION_SEND).setType(mime ?: "application/octet-stream")
            .putExtra(Intent.EXTRA_STREAM, contentUri(file))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        launch(Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share ${file.name}")
    }

    /**
     * Opens another app. Android blocks that while AndroLinux isn't on screen, so then
     * a notification appears instead, and tapping it opens the app.
     */
    private fun launch(intent: Intent, label: String) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (AppVisibility.inFront) {
            onMain {
                try {
                    context.startActivity(intent)
                } catch (e: android.content.ActivityNotFoundException) {
                    throw PhoneError("no_app", "no app on this phone can open that")
                }
            }
            return
        }
        requireNotifications()
        val pending = PendingIntent.getActivity(context, nextId.get(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(TAG, nextId.getAndIncrement(), Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(label)
            .setContentText("Tap to open (AndroLinux was in the background)")
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build())
    }

    private fun contentUri(file: File): Uri = try {
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    } catch (e: IllegalArgumentException) {
        throw PhoneError("bad_path", "can't share ${file.name} with other apps")
    }

    private fun openApp() = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    private fun requireNotifications() {
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Messages from Linux", NotificationManager.IMPORTANCE_DEFAULT))
        if (!nm.areNotificationsEnabled()) {
            throw PhoneError("no_permission", "notifications are off for AndroLinux: turn them on in Android's settings")
        }
    }

    private companion object {
        const val CHANNEL = "linux-messages"
        const val TAG = "linux"
    }
}
