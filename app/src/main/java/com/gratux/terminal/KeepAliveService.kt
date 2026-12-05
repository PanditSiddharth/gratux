package com.gratux.terminal

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.gratux.MainActivity
import com.gratux.R

/**
 * Keeps the app process - and with it every running shell session and whatever the user
 * started in it (a dev server, a build, ...) - alive while Gratux is in the background.
 *
 * Android is free to kill a cached background process at any time; switching to the
 * browser to look at http://localhost:3000 was enough for the whole session to be
 * recycled. A foreground service makes the process important enough to survive that.
 *
 * MainActivity starts it in onStop (only when a terminal is still running) and stops it
 * again in onStart/onDestroy, so the notification is only visible while the app is in the
 * background.
 */
class KeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())
        // START_STICKY: if the process does get killed, Android brings the service back.
        return START_STICKY
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Background session",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shown while Gratux keeps your terminals and dev servers running."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Gratux is running")
            .setContentText("Terminals and dev servers stay alive in the background.")
            .setSmallIcon(R.drawable.ic_stat_gratux)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "gratux_keepalive"
        private const val NOTIFICATION_ID = 0x6A7

        fun start(context: Context) {
            val intent = Intent(context, KeepAliveService::class.java)
            runCatching { context.startForegroundService(intent) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, KeepAliveService::class.java)) }
        }
    }
}
