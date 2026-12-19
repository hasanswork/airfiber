package app.airfiber.phone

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
import android.os.IBinder
import android.os.PowerManager
import app.airfiber.core.Cancelled
import app.airfiber.core.Client
import app.airfiber.core.Device
import app.airfiber.core.humanSize
import java.io.IOException
import kotlin.concurrent.thread

/** Sends the waiting files one after another, and keeps going when the app is not on screen. */
class SendService : Service() {
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        SendHub.init(this)
        val n = notification("Sending…", 0, 0)
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(1, n)
        if (worker?.isAlive != true) {
            SendHub.running = true
            SendHub.cancel = false
            worker = thread(name = "af-send") { work() }
        }
        return START_NOT_STICKY
    }

    private fun notification(text: String, done: Int, total: Int): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("send", "Sending files", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "send") else Notification.Builder(this)
        b.setContentTitle("Air Fiber").setContentText(text).setSmallIcon(R.drawable.ic_stat).setOngoing(true).setContentIntent(open).setOnlyAlertOnce(true)
        if (total > 0) b.setProgress(total, done, false)
        return b.build()
    }

    private fun work() {
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val wifiLock = try { wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "airfiber:send")?.apply { acquire() } } catch (_: Exception) { null }
        val wake = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "airfiber:send")
        try { wake.acquire(6 * 60 * 60 * 1000L) } catch (_: Exception) {}
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            val dev = SendHub.target
            if (dev == null) {
                failAll("No TV chosen")
                return
            }
            SendHub.message = "Asking ${dev.name}… If this is the first time, press Allow on the TV."
            val hello = try {
                Client.hello(dev, SendHub.key, SendHub.myName)
            } catch (e: IOException) {
                failAll("Could not reach ${dev.name}. Is the TV on, and on the same Wi-Fi?")
                return
            }
            if (!hello.ok) {
                failAll(hello.error)
                return
            }
            SendHub.message = null
            // Several files travel at once: together they fill the Wi-Fi link better than one
            // after another, and a folder of small files goes many times faster.
            val senders = (1..STREAMS).map { n ->
                thread(name = "af-send-$n") {
                    while (!SendHub.cancel) {
                        val item = synchronized(SendHub) {
                            SendHub.items.firstOrNull { it.state == Item.WAITING }?.also { it.state = Item.SENDING }
                        } ?: break
                        sendOne(dev, item) {
                            val all = SendHub.items
                            val total = all.sumOf { maxOf(0, it.size) }
                            val sent = all.sumOf { if (it.state == Item.DONE) maxOf(0, it.size) else it.sent }
                            val left = all.count { it.state == Item.WAITING || it.state == Item.SENDING }
                            nm.notify(1, notification("$left ${if (left == 1) "file" else "files"} to go → ${dev.name}", (sent * 100 / maxOf(1, total)).toInt(), 100))
                        }
                    }
                }
            }
            senders.forEach { it.join() }
            if (SendHub.cancel) for (i in SendHub.items) if (i.state == Item.WAITING || i.state == Item.SENDING) { i.state = Item.FAILED; i.note = "Cancelled" }
        } finally {
            SendHub.message = null
            SendHub.running = false
            try { wifiLock?.release() } catch (_: Exception) {}
            try { wake.release() } catch (_: Exception) {}
            @Suppress("DEPRECATION") stopForeground(true)
            stopSelf()
        }
    }

    private fun failAll(why: String) {
        for (i in SendHub.items) if (i.state == Item.WAITING) { i.state = Item.FAILED; i.note = why }
    }

    private fun sendOne(dev: Device, item: Item, tick: () -> Unit) {
        item.state = Item.SENDING
        if (item.size < 0) {
            item.state = Item.FAILED
            item.note = "Could not read this file's size"
            return
        }
        var attempt = 0
        while (true) {
            attempt++
            try {
                val probe = Client.probe(dev, SendHub.key, SendHub.myName, item.name, item.size)
                if (!probe.ok) throw Refused(probe.error)
                val offset = probe.json.optLong("offset", 0).coerceIn(0, item.size)
                val free = probe.json.optLong("free", Long.MAX_VALUE)
                if (free < item.size - offset) throw Refused("Not enough free space on the TV (${humanSize(free)} free)")
                item.sent = offset
                val input = contentResolver.openInputStream(item.uri) ?: throw Refused("Could not open the file")
                val result = input.use { stream ->
                    var skipped = 0L
                    while (skipped < offset) {
                        val n = stream.skip(offset - skipped)
                        if (n <= 0) throw IOException("Could not continue the file")
                        skipped += n
                    }
                    var markTime = System.nanoTime()
                    var markSent = offset
                    Client.upload(dev, SendHub.key, SendHub.myName, item.name, item.size, offset, stream, { SendHub.cancel }) { sent ->
                        item.sent = sent
                        val now = System.nanoTime()
                        if (now - markTime > 700_000_000L) {
                            item.speed = (sent - markSent) * 1_000_000_000L / (now - markTime)
                            markTime = now
                            markSent = sent
                            tick()
                        }
                    }
                }
                if (!result.ok) throw Refused(result.error)
                item.sent = item.size
                item.state = Item.DONE
                item.note = null
                return
            } catch (_: Cancelled) {
                item.state = Item.FAILED
                item.note = "Cancelled"
                return
            } catch (e: Refused) {
                item.state = Item.FAILED
                item.note = e.message
                return
            } catch (e: Exception) {
                // A dropped connection: wait a moment and continue from where the TV got to.
                if (attempt >= 4 || SendHub.cancel) {
                    item.state = Item.FAILED
                    item.note = "The connection was lost. Send again to continue."
                    return
                }
                item.note = "Connection lost, trying again…"
                Thread.sleep(2000L * attempt)
            }
        }
    }

    private class Refused(message: String) : Exception(message)

    companion object {
        /** How many files are sent at the same time. */
        const val STREAMS = 3
    }
}
