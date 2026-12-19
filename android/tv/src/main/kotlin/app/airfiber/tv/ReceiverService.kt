package app.airfiber.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/** Keeps the receiver running while other apps are on screen, so the TV is always ready. */
class ReceiverService : Service() {
    private var server: Server? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Hub.init(this)
        startForeground()
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        try {
            // Full speed Wi-Fi, and let the "who is there?" broadcasts through.
            wifiLock = wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "airfiber:wifi")?.apply { setReferenceCounted(false); acquire() }
            multicastLock = wifi?.createMulticastLock("airfiber:discovery")?.apply { setReferenceCounted(false); acquire() }
        } catch (_: Exception) {
        }
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "airfiber:transfer")
        server = Server(applicationContext) { busy ->
            // Stay awake while a file is arriving (counted: one hold per transfer).
            try { if (busy) wakeLock?.acquire(6 * 60 * 60 * 1000L) else wakeLock?.release() } catch (_: Exception) {}
        }.also { it.start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        server?.stop()
        try { wifiLock?.release() } catch (_: Exception) {}
        try { multicastLock?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun startForeground() {
        val channel = "receiver"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(channel, "Receiver", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0),
        )
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel) else Notification.Builder(this)
        val n = b.setContentTitle("Air Fiber is ready").setContentText("Files sent to this TV are saved in Download/AirFiber")
            .setSmallIcon(R.drawable.ic_stat).setOngoing(true).setContentIntent(open).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(1, n)
    }

    companion object {
        fun start(c: Context) {
            val i = Intent(c, ReceiverService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
            } catch (_: Exception) {
            }
        }
    }
}

/** Starts the receiver when the TV starts, unless that was turned off on the main screen. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        Hub.init(c)
        if (Hub.autoStart) ReceiverService.start(c)
    }
}
