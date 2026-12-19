package app.airfiber.core

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Locale

/** The numbers and names every Air Fiber app agrees on. See docs/PROTOCOL.md. */
object Proto {
    /** TCP: the receiver's HTTP port. */
    const val PORT = 47820
    /** UDP: senders broadcast [PROBE] here, receivers answer with a line of JSON. */
    const val DISCOVERY_PORT = 47821
    const val PROBE = "AIRFIBER?1"
    const val VERSION = 1
    /** A file that is still arriving has this ending; it is renamed when complete. */
    const val PART = ".afpart"
}

/** [link] is how the TV says it is connected, e.g. "Wi-Fi 5 GHz · 866 Mbps". */
data class Device(val id: String, val name: String, val host: String, val port: Int, val link: String = "")

fun humanSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var v = bytes / 1024.0
    var i = 0
    while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
    return String.format(Locale.US, if (v >= 100 || i == 0) "%.0f %s" else "%.1f %s", v, units[i])
}

fun humanSpeed(bytesPerSecond: Long): String = humanSize(bytesPerSecond) + "/s"

fun humanTime(seconds: Long): String = when {
    seconds < 60 -> "$seconds s"
    seconds < 3600 -> "${seconds / 60} min ${seconds % 60} s"
    else -> "${seconds / 3600} h ${(seconds % 3600) / 60} min"
}

/** This device's addresses on the local network (Wi-Fi or cable), IPv4 only. */
fun localAddresses(): List<Pair<Inet4Address, InetAddress?>> {
    val out = ArrayList<Pair<Inet4Address, InetAddress?>>()
    try {
        for (nif in NetworkInterface.getNetworkInterfaces()) {
            if (!nif.isUp || nif.isLoopback) continue
            for (ia in nif.interfaceAddresses) {
                val a = ia.address
                if (a is Inet4Address && a.isSiteLocalAddress) out.add(a to ia.broadcast)
            }
        }
    } catch (_: Exception) {
    }
    return out
}
