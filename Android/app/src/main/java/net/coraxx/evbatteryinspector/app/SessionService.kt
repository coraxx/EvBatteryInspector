package net.coraxx.evbatteryinspector.app

import net.coraxx.evbatteryinspector.i18n.L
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
                NotificationChannel(CHANNEL, L.serviceChannel, NotificationManager.IMPORTANCE_LOW).apply {
                    description = L.serviceChannelInfo
                })
        }
        val notification = sessionNotification(this, null)
        val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        // While the arrival forecast or "Record position" uses the location, the service also has
        // the location type, so Android keeps sending positions with the screen off.
        val withLocation = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            runCatching { AppModel.trip.tracking }.getOrDefault(false)
        try {
            try {
                ServiceCompat.startForeground(this, 1, notification,
                    if (withLocation) device or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else device)
            } catch (e: Exception) {
                if (!withLocation) throw e
                // Not allowed from the background: on without the location, it comes back in the foreground.
                ServiceCompat.startForeground(this, 1, notification, device)
            }
        } catch (e: Exception) {
            // Not allowed right now (e.g. missing permission): the session still runs in the foreground.
            AppModel.log("! Background recording not possible: ${e.message}")
            if (!running) stopSelf()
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
        private const val ALERT_CHANNEL = "charge"
        private var alertID = 100

        private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        /** The quiet notification of the running session; [text] replaces the default line (charge mode). */
        private fun sessionNotification(context: Context, text: String?): Notification =
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(if (text == null) "EV Battery Inspector" else L.chargeModeTag)
                .setContentText(text ?: L.serviceText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp(context))
                .build()

        private fun mayNotify(context: Context) = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

        /** Shows the charge in the session notification, or the default line again with null. */
        fun update(context: Context, text: String?) {
            if (!running || !mayNotify(context)) return
            context.getSystemService(NotificationManager::class.java).notify(1, sessionNotification(context, text))
        }

        /** A notification that sounds: charge target reached or the power fell. */
        fun alert(context: Context, title: String, text: String) {
            if (!mayNotify(context)) return
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(ALERT_CHANNEL, L.chargeChannel, NotificationManager.IMPORTANCE_HIGH).apply {
                        description = L.chargeChannelInfo
                    })
            }
            manager.notify(alertID++, NotificationCompat.Builder(context, ALERT_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(openApp(context))
                .build())
        }
        private var running = false
        private var starting = false
        private var stopRequested = false

        /** The location started or stopped: the running service takes on (or drops) the location type. */
        fun refresh(context: Context) {
            if (!running) return
            try {
                context.startService(Intent(context, SessionService::class.java))
            } catch (e: Exception) {
                AppModel.log("! Background location not possible: ${e.message}")
            }
        }

        fun start(context: Context) {
            stopRequested = false
            if (running) return
            starting = true
            try {
                ContextCompat.startForegroundService(context, Intent(context, SessionService::class.java))
            } catch (e: Exception) {
                AppModel.log("! Background recording not possible: ${e.message}")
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
