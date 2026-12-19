package app.airfiber.core

import android.content.Context
import android.net.wifi.WifiManager

/** How this device is connected: the Wi-Fi band and the speed the radio has negotiated. */
class Link(val band: String, val mbps: Int) {
    /** 2.4 GHz is several times slower than 5 GHz; the apps say so when they see it. */
    val slow: Boolean get() = band == "2.4 GHz"
    val text: String get() = "Wi-Fi $band · $mbps Mbps"
}

/** Null when not on Wi-Fi (a network cable, or no network). */
fun wifiLink(c: Context): Link? = try {
    val wifi = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    @Suppress("DEPRECATION")
    val info = wifi?.connectionInfo
    val f = info?.frequency ?: 0
    val band = when {
        f >= 5925 -> "6 GHz"
        f >= 4900 -> "5 GHz"
        f >= 2400 -> "2.4 GHz"
        else -> null
    }
    if (info == null || band == null || info.linkSpeed <= 0) null else Link(band, info.linkSpeed)
} catch (_: Exception) {
    null
}
