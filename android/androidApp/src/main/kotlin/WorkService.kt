package com.seanti.gphotosfreer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps uploads going, with a progress notification, while the app is in the background or the screen is off. */
class WorkService : Service() {
    private val scope = MainScope()
    private var locks: List<() -> Unit> = emptyList()
    private val model get() = (application as PhotosApp).model
    private var tellResult = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { model.stop(); return START_NOT_STICKY }
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification(), type) else startForeground(ID, notification())
        if (locks.isEmpty()) {
            clearResult(this)
            tellResult = intent?.getBooleanExtra(TELL, false) == true
            holdLocks()
            scope.launch {
                while (model.state.busy) {
                    getSystemService(NotificationManager::class.java).notify(ID, notification())
                    delay(1000)
                }
                if (tellResult && !(application as PhotosApp).open) tellCopied()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION") // the replacement mode only works with the screen on
    private fun holdLocks() {
        val cpu = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "photosfreer:upload")
        val wifi = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "photosfreer:upload")
        cpu.acquire(24 * 3_600_000L)
        wifi.acquire()
        locks = listOf({ if (cpu.isHeld) cpu.release() }, { if (wifi.isHeld) wifi.release() })
    }

    private fun tellCopied() = when (val end = model.state.status) {
        is Status.Done -> if (end.title != "Stopped") tellCopied(end.title, end.text) else {}
        is Status.Problem -> tellCopied("Copying stopped", end.text)
        else -> {}
    }

    private fun tellCopied(title: String, text: String) =
        tell(this, 4, channel(this, "copies", "Free up space", NotificationManager.IMPORTANCE_DEFAULT), title, text)

    /** Android allows about 6 hours of this until the user opens the app again. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        model.stop()
        if (tellResult) tellCopied("Copying paused", "Android stops long work after about 6 hours. Open the app and tap Copy the rest to go on.")
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        locks.forEach { it() }
        super.onDestroy()
    }

    private fun notification(): Notification {
        val status = model.state.status as? Status.Working
        val transfer = status?.transfer
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, WorkService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, channel(this, "work", "Uploads", NotificationManager.IMPORTANCE_LOW))
            .setSmallIcon(R.drawable.ic_upload).setContentTitle(status?.text ?: "Working...")
            .setContentText(transfer?.secondsLeft?.let { "${timeText(it)} left" })
            .setProgress(100, ((transfer?.fraction ?: 0f) * 100).toInt(), transfer == null)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
    }

    companion object {
        private const val ID = 1
        private const val STOP = "stop"
        private const val TELL = "tell"

        /** Without this the work still runs, but Android may end it once the app is closed. */
        fun start(context: Context, tellResult: Boolean = false) {
            try {
                context.startForegroundService(Intent(context, WorkService::class.java).putExtra(TELL, tellResult))
            } catch (_: IllegalStateException) { // not allowed from the background right now
            }
        }

        private fun channel(context: Context, id: String, name: String, importance: Int): String {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(id, name, importance))
            return id
        }

        /** The user has seen how the last copy ended, or a new one started. */
        fun clearResult(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(4)

        /** Automatic backup needs the user. */
        fun warn(context: Context, text: String) =
            tell(context, 2, channel(context, "problems", "Backup problems", NotificationManager.IMPORTANCE_DEFAULT), "Automatic backup stopped", text)

        /** Once per version, for people who rarely open the app. */
        fun tellUpdate(context: Context, update: Update) {
            val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
            if (prefs.getString("told", null) == update.version) return
            prefs.edit().putString("told", update.version).apply()
            tell(context, 3, channel(context, "updates", "App updates", NotificationManager.IMPORTANCE_DEFAULT),
                "Update available", "Version ${update.version} of Photos Freer is out. Tap to get it.")
        }

        private fun tell(context: Context, id: Int, channel: String, title: String, text: String) {
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            context.getSystemService(NotificationManager::class.java).notify(id,
                Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_upload).setContentTitle(title).setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build())
        }
    }
}
