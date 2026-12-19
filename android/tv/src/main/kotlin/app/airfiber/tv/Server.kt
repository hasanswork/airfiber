package app.airfiber.tv

import android.content.Context
import android.media.MediaScannerConnection
import app.airfiber.core.Proto
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * The receiver: a very small HTTP server (see docs/PROTOCOL.md) and the UDP answer that lets
 * senders find this TV. One connection carries one request; files are streamed straight to disk.
 */
class Server(private val ctx: Context, private val onBusy: (Boolean) -> Unit) {
    @Volatile private var running = false
    private var tcp: ServerSocket? = null
    private var udp: DatagramSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val approvalLock = Any()

    fun start() {
        if (running) return
        running = true
        thread(name = "af-accept") { acceptLoop() }
        thread(name = "af-discovery") { discoveryLoop() }
    }

    fun stop() {
        running = false
        try { tcp?.close() } catch (_: Exception) {}
        try { udp?.close() } catch (_: Exception) {}
    }

    private fun acceptLoop() {
        while (running) {
            try {
                val s = ServerSocket()
                s.reuseAddress = true
                s.receiveBufferSize = 1 shl 20
                s.bind(InetSocketAddress(Proto.PORT), 64)
                tcp = s
                Hub.serverError = null
                while (running) {
                    val c = s.accept()
                    pool.execute { handle(c) }
                }
            } catch (e: Exception) {
                if (!running) return
                Hub.serverError = "Could not listen on port ${Proto.PORT}: ${e.message}"
                Thread.sleep(2000)
            }
        }
    }

    private fun discoveryLoop() {
        while (running) {
            try {
                val s = DatagramSocket(null)
                s.reuseAddress = true
                s.broadcast = true
                s.bind(InetSocketAddress(Proto.DISCOVERY_PORT))
                udp = s
                val buf = ByteArray(512)
                while (running) {
                    val p = DatagramPacket(buf, buf.size)
                    s.receive(p)
                    if (!String(p.data, 0, p.length).startsWith(Proto.PROBE)) continue
                    val answer = info().toString().toByteArray()
                    s.send(DatagramPacket(answer, answer.size, p.address, p.port))
                }
            } catch (_: Exception) {
                if (!running) return
                Thread.sleep(2000)
            }
        }
    }

    private fun info() = JSONObject()
        .put("app", "airfiber").put("v", Proto.VERSION)
        .put("name", Hub.name).put("id", Hub.id).put("port", Proto.PORT)
        .put("link", Hub.link()?.text ?: "Cable")

    private class Request(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>)

    private fun readRequest(input: InputStream): Request? {
        val sb = StringBuilder()
        var matched = 0
        while (matched < 4) {
            val b = input.read()
            if (b < 0) return null
            sb.append(b.toChar())
            matched = if ((matched % 2 == 0 && b == '\r'.code) || (matched % 2 == 1 && b == '\n'.code)) matched + 1 else if (b == '\r'.code) 1 else 0
            if (sb.length > 16384) return null
        }
        val lines = sb.toString().split("\r\n")
        val first = lines[0].split(' ')
        if (first.size < 2) return null
        val target = first[1]
        val query = HashMap<String, String>()
        for (pair in target.substringAfter('?', "").split('&')) {
            if (pair.isEmpty()) continue
            query[dec(pair.substringBefore('='))] = dec(pair.substringAfter('=', ""))
        }
        val headers = HashMap<String, String>()
        for (l in lines.drop(1)) {
            val i = l.indexOf(':')
            if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        return Request(first[0].uppercase(), target.substringBefore('?'), query, headers)
    }

    private fun dec(s: String) = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }

    private fun handle(socket: Socket) {
        try {
            socket.soTimeout = 30_000
            val input = BufferedInputStream(socket.getInputStream(), 1 shl 16)
            val req = readRequest(input) ?: return
            when {
                req.method == "GET" && req.path == "/info" ->
                    reply(socket, input, 200, info().put("free", Hub.dir().usableSpace))
                req.method == "GET" && (req.path == "/" || req.path == "/index.html") ->
                    replyRaw(socket, input, 200, "text/html; charset=utf-8", WebPage.HTML.toByteArray())
                req.method == "POST" && req.path == "/hello" -> {
                    val refused = authorize(req)
                    if (refused == null) reply(socket, input, 200, JSONObject().put("ok", true).put("name", Hub.name))
                    else reply(socket, input, 403, err(refused))
                }
                req.method == "GET" && req.path == "/probe" -> probe(socket, input, req)
                req.method == "PUT" && req.path == "/upload" -> upload(socket, input, req)
                else -> reply(socket, input, 404, err("Not found"))
            }
        } catch (_: Exception) {
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun err(message: String) = JSONObject().put("error", message)

    private fun reply(socket: Socket, input: InputStream, code: Int, json: JSONObject) =
        replyRaw(socket, input, code, "application/json", json.toString().toByteArray())

    private fun replyRaw(socket: Socket, input: InputStream, code: Int, type: String, body: ByteArray) {
        val reason = when (code) { 200 -> "OK"; 400 -> "Bad Request"; 403 -> "Forbidden"; 404 -> "Not Found"; 409 -> "Conflict"; 507 -> "Insufficient Storage"; else -> "Error" }
        val out = socket.getOutputStream()
        out.write("HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(body)
        out.flush()
        // Closing while the sender is still writing would reset the connection and lose the answer:
        // say "no more from us", then swallow what is still on its way for a moment.
        try {
            socket.shutdownOutput()
            socket.soTimeout = 1500
            val sink = ByteArray(1 shl 16)
            var total = 0L
            while (total < (32L shl 20)) {
                val n = input.read(sink)
                if (n < 0) break
                total += n
            }
        } catch (_: Exception) {
        }
    }

    /** Null when this sender may send; otherwise the reason, in words for the person sending. */
    private fun authorize(req: Request): String? {
        val key = req.headers["x-af-key"] ?: ""
        if (key.length < 16) return "This sender did not identify itself."
        if (Hub.isTrusted(key)) return null
        val name = dec(req.headers["x-af-name"] ?: "").ifBlank { "Unknown device" }.take(60)
        if (!Hub.askNew) {
            Hub.trust(key, name)
            return null
        }
        if (!Hub.uiVisible) return "Open Air Fiber on the TV to allow this device, then send again."
        synchronized(approvalLock) {
            if (Hub.isTrusted(key)) return null
            val a = Approval(key, name)
            Hub.pending = a
            try {
                a.latch.await(60, java.util.concurrent.TimeUnit.SECONDS)
            } finally {
                Hub.pending = null
            }
            if (!a.allowed) return "The TV did not allow this device."
            Hub.trust(key, name)
            return null
        }
    }

    private fun trusted(req: Request) = Hub.isTrusted(req.headers["x-af-key"] ?: "")

    /** Turns the sender's file name (which may hold folders) into a safe path below our folder. */
    private fun safeRelative(name: String): String? {
        val parts = name.split('/', '\\').map { seg ->
            seg.trim().map { c -> if (c.code < 32 || c in "<>:\"|?*") '_' else c }.joinToString("").take(180)
        }.filter { it.isNotEmpty() && it != "." && it != ".." }
        if (parts.isEmpty() || parts.size > 12) return null
        val rel = parts.joinToString("/")
        return if (rel.endsWith(Proto.PART)) rel + "_" else rel
    }

    private fun probe(socket: Socket, input: InputStream, req: Request) {
        if (!trusted(req)) return reply(socket, input, 403, err("This device is not allowed yet."))
        val rel = safeRelative(req.query["name"] ?: "") ?: return reply(socket, input, 400, err("Bad file name"))
        val size = req.query["size"]?.toLongOrNull() ?: 0
        val dir = Hub.dir()
        val part = File(dir, rel + Proto.PART)
        val have = if (part.isFile && part.length() in 1 until size) part.length() else 0
        reply(socket, input, 200, JSONObject().put("offset", have).put("free", dir.usableSpace))
    }

    private fun upload(socket: Socket, input: InputStream, req: Request) {
        if (!trusted(req)) return reply(socket, input, 403, err("This device is not allowed yet."))
        val rel = safeRelative(req.query["name"] ?: "") ?: return reply(socket, input, 400, err("Bad file name"))
        val size = req.query["size"]?.toLongOrNull() ?: return reply(socket, input, 400, err("Missing size"))
        val offset = req.query["offset"]?.toLongOrNull() ?: 0
        val length = req.headers["content-length"]?.toLongOrNull()
        if (size < 0 || offset < 0 || offset > size || length != size - offset) return reply(socket, input, 400, err("Sizes do not add up"))
        val dir = Hub.dir()
        val part = File(dir, rel + Proto.PART)
        part.parentFile?.mkdirs()
        if (offset > 0 && part.length() != offset) return reply(socket, input, 409, err("The part on the TV has changed; send again.").put("offset", part.length()))
        if (offset == 0L) part.delete()
        if (dir.usableSpace < size - offset + (16L shl 20)) return reply(socket, input, 507, err("Not enough free space on the TV."))

        // Some senders (curl, for one) wait for this go-ahead before sending the file.
        if (req.headers["expect"]?.contains("100-continue", true) == true) {
            socket.getOutputStream().apply { write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); flush() }
        }
        val from = dec(req.headers["x-af-name"] ?: "").ifBlank { "a device" }
        val shown = rel.substringAfterLast('/')
        val t = Transfer(shown, from, size)
        t.done = offset
        val id = Hub.nextId()
        Hub.active[id] = t
        onBusy(true)
        try {
            FileOutputStream(part, offset > 0).use { out ->
                val buf = ByteArray(1 shl 19)
                var done = offset
                var markTime = System.nanoTime()
                var markDone = done
                while (done < size) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), size - done).toInt())
                    if (n < 0) throw EOFException()
                    out.write(buf, 0, n)
                    done += n
                    t.done = done
                    val now = System.nanoTime()
                    if (now - markTime > 700_000_000L) {
                        t.speed = (done - markDone) * 1_000_000_000L / (now - markTime)
                        markTime = now
                        markDone = done
                    }
                }
            }
            val target = unique(File(dir, rel))
            if (!part.renameTo(target)) throw IOException("Could not finish the file")
            MediaScannerConnection.scanFile(ctx, arrayOf(target.absolutePath), null, null)
            Hub.lastEvent = "Received ${target.name} from $from"
            Hub.filesVersion++
            reply(socket, input, 200, JSONObject().put("ok", true).put("saved", target.name))
        } catch (e: IOException) {
            // The part stays on disk, so the sender can continue where it stopped.
            Hub.lastEvent = "$shown from $from did not finish"
            try { reply(socket, input, 500, err("The TV could not save the file: ${e.message ?: "connection lost"}")) } catch (_: Exception) {}
        } finally {
            Hub.active.remove(id)
            onBusy(false)
        }
    }

    /** Never overwrites: "film.mkv" becomes "film (2).mkv" when the name is taken. */
    private fun unique(f: File): File {
        if (!f.exists()) return f
        val base = f.nameWithoutExtension
        val ext = if (f.extension.isEmpty()) "" else "." + f.extension
        var n = 2
        while (true) {
            val c = File(f.parentFile, "$base ($n)$ext")
            if (!c.exists()) return c
            n++
        }
    }
}
