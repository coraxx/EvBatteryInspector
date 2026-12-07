package net.coraxx.evbatteryinspector.app

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import net.coraxx.evbatteryinspector.R
import net.coraxx.evbatteryinspector.ui.MainActivity

class InspectorApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppModel.init(this)
    }
}

/**
 * Keeps the app alive while a session runs, so recording goes on with the screen off or another
 * app in front (on iOS the MFi background mode does this). Shows a quiet notification and
 * holds a partial wake lock so the poll timer keeps running.
 */
class SessionService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Aufnahme", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Wird angezeigt, solange die App mit dem Auto verbunden ist."
                })
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("EV Battery Inspector")
            .setContentText("Verbunden – die Sitzung wird aufgenommen.")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        try {
            ServiceCompat.startForeground(
                this, 1, notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        } catch (e: Exception) {
            // Not allowed right now (e.g. missing permission): the session still runs in the foreground.
            AppModel.log("! Hintergrund-Aufnahme nicht möglich: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        // stop() came before Android got round to starting the service: go now, properly.
        if (stopRequested) {
            stopRequested = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EVBatteryInspector:session")
                .apply { acquire(12 * 60 * 60 * 1000L) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "session"
        private var running = false
        private var starting = false
        private var stopRequested = false

        fun start(context: Context) {
            stopRequested = false
            if (running) return
            starting = true
            try {
                ContextCompat.startForegroundService(context, Intent(context, SessionService::class.java))
            } catch (e: Exception) {
                AppModel.log("! Hintergrund-Aufnahme nicht möglich: ${e.message}")
            }
        }

        /**
         * A service started with startForegroundService must reach startForeground before it may
         * stop, or Android ends the app. So a stop that comes too early is left to the service.
         */
        fun stop(context: Context) {
            if (running) {
                context.stopService(Intent(context, SessionService::class.java))
            } else if (starting) {
                stopRequested = true
            }
            starting = false
        }
    }
}
