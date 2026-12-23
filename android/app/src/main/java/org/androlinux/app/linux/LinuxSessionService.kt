package org.androlinux.app.linux

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import org.androlinux.app.AndroLinuxApp
import org.androlinux.app.MainActivity
import org.androlinux.app.R
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Keeps the Linux world alive while the user works: a foreground service, so
 * Android treats Linux as something the user is actively using and doesn't
 * freeze or kill it. Also starts the key vault bridge and keeps DNS in sync.
 */
class LinuxSessionService : Service() {

    inner class LocalBinder : Binder() {
        val service get() = this@LinuxSessionService
    }

    private val binder = LocalBinder()
    private var wakeLock: PowerManager.WakeLock? = null
    private val app get() = application as AndroLinuxApp

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        startInForeground()
        writeResolvConf()
        app.vaultServer.start()
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "androlinux:session")
            .apply { setReferenceCounted(false); acquire(TimeUnit.HOURS.toMillis(4)) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        app.vaultServer.stop()
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    /** Start a process inside Linux (used for first-run setup and hoodfit calls from the GUI). */
    fun startLinuxProcess(spec: ProotCommand.Spec): Process =
        ProcessBuilder(spec.argv)
            .apply { environment().putAll(spec.env) }
            .redirectErrorStream(true)
            .directory(app.paths.rootfs)
            .start()

    /** Put the phone's current DNS servers into Linux's /etc/resolv.conf. */
    fun writeResolvConf() {
        val cm = getSystemService(ConnectivityManager::class.java)
        val servers = cm.getLinkProperties(cm.activeNetwork)?.dnsServers
            ?.mapNotNull { it.hostAddress?.substringBefore('%') }.orEmpty()
            .ifEmpty { listOf("1.1.1.1", "8.8.8.8") }
        val file = File(app.paths.rootfs, "etc/resolv.conf")
        if (file.parentFile?.isDirectory == true) {
            file.delete() // may be a symlink in the base image
            file.writeText(servers.joinToString("") { "nameserver $it\n" })
        }
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, LinuxSessionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notif_text))
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop Linux", stop).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL = "linux"
        private const val NOTIF_ID = 1
        const val ACTION_STOP = "org.androlinux.STOP"

        fun start(context: Context) =
            context.startForegroundService(Intent(context, LinuxSessionService::class.java))
    }
}
