package app.airfiber.phone

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import app.airfiber.core.Device
import app.airfiber.core.Proto
import app.airfiber.core.wifiLink
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList

/** One file in the list, before, during and after sending. */
class Item(val uri: Uri, val name: String, val size: Long) {
    @Volatile var sent = 0L
    @Volatile var speed = 0L
    @Volatile var state = WAITING
    @Volatile var note: String? = null

    companion object {
        const val READY = 0     // chosen, not yet told to send
        const val WAITING = 1
        const val SENDING = 2
        const val DONE = 3
        const val FAILED = 4
    }
}

/** What the screen and the sending service share, plus the few things remembered between runs. */
object SendHub {
    private lateinit var app: Context
    private lateinit var prefs: SharedPreferences

    val items = CopyOnWriteArrayList<Item>()
    @Volatile var target: Device? = null
    @Volatile var running = false
    @Volatile var cancel = false
    @Volatile var message: String? = null

    fun init(c: Context) {
        if (::app.isInitialized) return
        app = c.applicationContext
        prefs = app.getSharedPreferences("airfiber", Context.MODE_PRIVATE)
        val host = prefs.getString("lastHost", null)
        if (host != null) target = Device(prefs.getString("lastId", "") ?: "", prefs.getString("lastName", host) ?: host, host, Proto.PORT)
    }

    /** This phone's secret pass: the TV remembers it once you allow the phone. */
    val key: String
        get() = prefs.getString("key", null) ?: ByteArray(16).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }.also { prefs.edit().putString("key", it).apply() }

    /** How this phone is connected (band and speed), or null when not on Wi-Fi. */
    fun link() = wifiLink(app)

    val myName: String
        get() {
            val set = try { Settings.Global.getString(app.contentResolver, "device_name") } catch (_: Exception) { null }
            return set?.takeIf { it.isNotBlank() } ?: Build.MODEL ?: "Android phone"
        }

    fun choose(d: Device) {
        target = d
        prefs.edit().putString("lastHost", d.host).putString("lastName", d.name).putString("lastId", d.id).apply()
    }

    var manualHosts: Set<String>
        get() = prefs.getStringSet("hosts", emptySet()) ?: emptySet()
        set(v) = prefs.edit().putStringSet("hosts", v).apply()

    /** Reads a shared or picked file's name and size. */
    fun describe(uri: Uri): Item {
        var name: String? = null
        var size = -1L
        try {
            app.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val s = c.getColumnIndex(OpenableColumns.SIZE)
                    if (n >= 0) name = c.getString(n)
                    if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                }
            }
        } catch (_: Exception) {
        }
        if (size < 0) {
            try {
                app.contentResolver.openFileDescriptor(uri, "r")?.use { size = it.statSize }
            } catch (_: Exception) {
            }
        }
        val item = Item(uri, name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file", size)
        item.state = Item.READY
        return item
    }
}
