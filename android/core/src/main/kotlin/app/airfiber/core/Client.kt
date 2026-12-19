package app.airfiber.core

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class HttpResult(val code: Int, val body: String) {
    val json: JSONObject get() = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
    val ok: Boolean get() = code == 200
    /** The receiver's own words for what went wrong, or a plain fallback. */
    val error: String get() = json.optString("error").ifEmpty { "The TV answered with error $code" }
}

class Cancelled : IOException("Cancelled")

/** The sending side: find receivers and push files to them. Plain sockets, no libraries. */
object Client {
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun request(
        host: String, port: Int, method: String, path: String,
        headers: Map<String, String> = emptyMap(),
        connectMs: Int = 4000, readMs: Int = 8000,
        bodyLength: Long = 0, body: ((OutputStream) -> Unit)? = null,
    ): HttpResult {
        Socket().use { s ->
            s.sendBufferSize = 1 shl 20
            s.connect(InetSocketAddress(host, port), connectMs)
            s.soTimeout = readMs
            val out = s.getOutputStream()
            val head = StringBuilder("$method $path HTTP/1.1\r\nHost: $host:$port\r\nConnection: close\r\nContent-Length: $bodyLength\r\n")
            for ((k, v) in headers) head.append(k).append(": ").append(v).append("\r\n")
            head.append("\r\n")
            out.write(head.toString().toByteArray())
            var writeError: IOException? = null
            if (body != null) {
                try {
                    body(out)
                } catch (e: Cancelled) {
                    throw e
                } catch (e: IOException) {
                    writeError = e // the receiver may have refused and closed: its answer says why
                }
            }
            try {
                out.flush()
                val all = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                val input = s.getInputStream()
                while (all.size() < 65536) {
                    val n = input.read(buf)
                    if (n < 0) break
                    all.write(buf, 0, n)
                }
                val text = all.toString("UTF-8")
                val code = text.substringBefore("\r\n").split(' ').getOrNull(1)?.toIntOrNull()
                    ?: throw (writeError ?: IOException("The TV did not answer"))
                return HttpResult(code, text.substringAfter("\r\n\r\n", ""))
            } catch (e: IOException) {
                throw writeError ?: e
            }
        }
    }

    private fun auth(key: String, myName: String) = mapOf("X-AF-Key" to key, "X-AF-Name" to enc(myName))

    fun info(host: String, port: Int = Proto.PORT, timeoutMs: Int = 2500): Device? = try {
        val r = request(host, port, "GET", "/info", connectMs = timeoutMs, readMs = timeoutMs)
        val j = r.json
        if (r.ok && j.optString("app") == "airfiber") Device(j.optString("id"), j.optString("name", host), host, port, j.optString("link")) else null
    } catch (_: Exception) {
        null
    }

    /** Asks the receiver to accept this device. Waits while the person at the TV decides. */
    fun hello(d: Device, key: String, myName: String): HttpResult =
        request(d.host, d.port, "POST", "/hello", auth(key, myName), readMs = 75_000)

    /** How much of this file the receiver already has (to continue a broken transfer) and its free space. */
    fun probe(d: Device, key: String, myName: String, name: String, size: Long): HttpResult =
        request(d.host, d.port, "GET", "/probe?name=${enc(name)}&size=$size", auth(key, myName))

    fun upload(
        d: Device, key: String, myName: String, name: String, size: Long, offset: Long,
        input: InputStream, cancelled: () -> Boolean, progress: (Long) -> Unit,
    ): HttpResult = request(
        d.host, d.port, "PUT", "/upload?name=${enc(name)}&size=$size&offset=$offset", auth(key, myName),
        readMs = 60_000, bodyLength = size - offset,
    ) { out ->
        val buf = ByteArray(1 shl 18)
        var sent = offset
        while (sent < size) {
            if (cancelled()) throw Cancelled()
            val n = input.read(buf, 0, minOf(buf.size.toLong(), size - sent).toInt())
            if (n < 0) throw IOException("The file ended early")
            out.write(buf, 0, n)
            sent += n
            progress(sent)
        }
    }

    /** Shouts on the local network and collects the receivers that answer. */
    fun discover(waitMs: Int = 1200): List<Device> {
        val found = LinkedHashMap<String, Device>()
        try {
            DatagramSocket().use { s ->
                s.broadcast = true
                s.soTimeout = 250
                val msg = Proto.PROBE.toByteArray()
                val targets = HashSet<InetAddress>()
                targets.add(InetAddress.getByName("255.255.255.255"))
                for ((_, b) in localAddresses()) if (b != null) targets.add(b)
                val end = System.currentTimeMillis() + waitMs
                var nextSend = 0L
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < end) {
                    if (System.currentTimeMillis() >= nextSend) {
                        for (t in targets) try { s.send(DatagramPacket(msg, msg.size, t, Proto.DISCOVERY_PORT)) } catch (_: Exception) {}
                        nextSend = System.currentTimeMillis() + 400
                    }
                    val p = DatagramPacket(buf, buf.size)
                    try {
                        s.receive(p)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    try {
                        val j = JSONObject(String(p.data, 0, p.length))
                        if (j.optString("app") != "airfiber") continue
                        val host = p.address.hostAddress ?: continue
                        found[host] = Device(j.optString("id"), j.optString("name", host), host, j.optInt("port", Proto.PORT), j.optString("link"))
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
        return found.values.toList()
    }

    /** For networks that block broadcasts: knocks on every address next to ours. */
    fun scan(): List<Device> {
        val found = ConcurrentHashMap<String, Device>()
        val pool = Executors.newFixedThreadPool(64)
        for ((addr, _) in localAddresses()) {
            val b = addr.address
            for (i in 1..254) {
                if (i == (b[3].toInt() and 0xff)) continue
                val host = "${b[0].toInt() and 0xff}.${b[1].toInt() and 0xff}.${b[2].toInt() and 0xff}.$i"
                pool.execute { info(host, Proto.PORT, 500)?.let { found[host] = it } }
            }
        }
        pool.shutdown()
        pool.awaitTermination(8, TimeUnit.SECONDS)
        return found.values.sortedBy { it.host }
    }
}
