package selfchat

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Core.init(this)
    }
}

/** Keeps the server running after the app is closed. Android requires the small notification. */
class SyncService : Service() {
    companion object {
        private const val STOP = "stop"
        private var awake: PowerManager.WakeLock? = null

        @Volatile var running = false
            private set
        @Volatile var portBusy = false
            private set

        fun start(context: Context) = context.startForegroundService(Intent(context, SyncService::class.java))

        /** Stay awake while the laptop keeps calling, and sleep normally when it stops. */
        fun keepAwake() { awake?.acquire(15_000) }
    }

    private var server: Server? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel("sync", "Sync", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        awake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SelfChat:sync").apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, notification())
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (server == null) {
            try {
                server = Server(applicationContext).also { it.start() }
                running = true
                portBusy = false
            } catch (e: java.io.IOException) {
                portBusy = true // most likely the old Termux version
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, SyncService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "sync")
            .setSmallIcon(R.drawable.bubble)
            .setContentTitle("Self Chat is ready to sync")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    override fun onDestroy() {
        server?.stop()
        running = false
        awake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null
}

/** Starts syncing again after the phone restarts or the app is updated. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            SyncService.start(context)
        }
    }
}
