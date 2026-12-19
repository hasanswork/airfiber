package app.airfiber.tv

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Environment
import android.provider.Settings
import app.airfiber.core.Proto
import app.airfiber.core.wifiLink
import app.airfiber.core.localAddresses
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong

/** One file that is arriving right now. */
class Transfer(val name: String, val from: String, val size: Long) {
    @Volatile var done = 0L
    @Volatile var speed = 0L
}

/** A device nobody has allowed yet is asking to send; the screen answers through [latch]. */
class Approval(val key: String, val name: String) {
    val latch = CountDownLatch(1)
    @Volatile var allowed = false
}

/** Everything the server and the screen share: settings, allowed devices, live transfers. */
object Hub {
    private lateinit var app: Context
    private lateinit var prefs: SharedPreferences
    private val ids = AtomicLong()

    val active = ConcurrentHashMap<Long, Transfer>()
    @Volatile var uiVisible = false
    @Volatile var pending: Approval? = null
    /** Goes up whenever the list of received files changes. */
    @Volatile var filesVersion = 0
    @Volatile var lastEvent: String? = null
    @Volatile var serverError: String? = null
    @Volatile private var cachedDir: File? = null

    fun init(c: Context) {
        if (::app.isInitialized) return
        app = c.applicationContext
        prefs = app.getSharedPreferences("airfiber", Context.MODE_PRIVATE)
    }

    fun nextId() = ids.incrementAndGet()

    var name: String
        get() = prefs.getString("name", null) ?: defaultName()
        set(v) = prefs.edit().putString("name", v.trim().take(40)).apply()

    val id: String
        get() = prefs.getString("id", null) ?: randomHex(8).also { prefs.edit().putString("id", it).apply() }

    var askNew: Boolean
        get() = prefs.getBoolean("askNew", true)
        set(v) = prefs.edit().putBoolean("askNew", v).apply()

    var autoStart: Boolean
        get() = prefs.getBoolean("autoStart", true)
        set(v) = prefs.edit().putBoolean("autoStart", v).apply()

    private fun defaultName(): String {
        val set = try { Settings.Global.getString(app.contentResolver, "device_name") } catch (_: Exception) { null }
        return set?.takeIf { it.isNotBlank() } ?: Build.MODEL ?: "Android TV"
    }

    private fun randomHex(bytes: Int): String {
        val b = ByteArray(bytes)
        SecureRandom().nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    // Allowed devices: "key<TAB>name" lines.
    private fun trustedSet(): Set<String> = prefs.getStringSet("trusted", emptySet()) ?: emptySet()

    fun isTrusted(key: String) = trustedSet().any { it.substringBefore('\t') == key }

    fun trust(key: String, name: String) {
        if (isTrusted(key)) return
        prefs.edit().putStringSet("trusted", trustedSet() + "$key\t$name").apply()
    }

    fun trustedNames(): List<String> = trustedSet().map { it.substringAfter('\t') }.sorted()

    fun forgetAll() = prefs.edit().remove("trusted").apply()

    /**
     * Where files are saved: Download/AirFiber, which every file manager and player can see.
     * If Android will not let us write there, the app's own folder is used instead.
     */
    fun dir(): File {
        cachedDir?.let { return it }
        val pub = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AirFiber")
        val chosen = if (writable(pub)) pub else File(app.getExternalFilesDir(null) ?: app.filesDir, "AirFiber").also { it.mkdirs() }
        if (chosen == pub) cachedDir = chosen // the fallback is tried again later (a permission may arrive)
        return chosen
    }

    fun resetDir() {
        cachedDir = null
    }

    private fun writable(d: File): Boolean = try {
        if (!d.isDirectory && !d.mkdirs()) false
        else {
            val t = File(d, ".write-test${Proto.PART}")
            t.writeBytes(ByteArray(1))
            t.delete()
            true
        }
    } catch (_: Exception) {
        false
    }

    fun files(): List<File> = try {
        dir().walkTopDown().maxDepth(6)
            .filter { it.isFile && !it.name.endsWith(Proto.PART) }
            .sortedByDescending { it.lastModified() }.take(300).toList()
    } catch (_: Exception) {
        emptyList()
    }

    /** The Wi-Fi band and speed, or null on a cable. */
    fun link() = wifiLink(app)

    fun ip(): String? = localAddresses().firstOrNull()?.first?.hostAddress
}
