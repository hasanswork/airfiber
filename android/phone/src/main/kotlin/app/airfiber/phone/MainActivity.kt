package app.airfiber.phone

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import app.airfiber.core.Client
import app.airfiber.core.Device
import app.airfiber.core.humanSize
import app.airfiber.core.humanSpeed
import app.airfiber.core.humanTime
import kotlin.concurrent.thread

/** The phone app: pick a TV, pick files (or share them here from any app), send. */
class MainActivity : Activity() {
    private var night = false
    private val bg get() = if (night) Color.parseColor("#0E1116") else Color.parseColor("#EEF0F4")
    private val cardColor get() = if (night) Color.parseColor("#171B22") else Color.WHITE
    private val fg get() = if (night) Color.parseColor("#F2F4F7") else Color.parseColor("#1F2733")
    private val muted get() = if (night) Color.parseColor("#9AA4B2") else Color.parseColor("#5D6878")
    private val accent get() = if (night) Color.parseColor("#5B93FF") else Color.parseColor("#2F6FED")
    private val good get() = if (night) Color.parseColor("#34D399") else Color.parseColor("#0E9F6E")
    private val bad get() = if (night) Color.parseColor("#F87171") else Color.parseColor("#D04545")

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var deviceBox: LinearLayout
    private lateinit var searchNote: TextView
    private lateinit var linkNote: TextView
    private lateinit var sendButton: TextView
    private lateinit var cancelButton: TextView
    private lateinit var clearButton: TextView
    private lateinit var message: TextView
    private lateinit var itemBox: LinearLayout
    private lateinit var itemsTitle: TextView
    private var devices: List<Device> = emptyList()
    private var searching = false
    private var shownItems: List<Item> = emptyList()
    private val rows = HashMap<Item, Row>()

    private class Row(val view: View, val sub: TextView, val bar: ProgressBar)

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun round(color: Int, radius: Int, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke > 0) setStroke(dp(stroke), strokeColor)
    }

    private fun text(s: String, sp: Float, color: Int = fg, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = sp
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun pill(label: String, filled: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setTextColor(if (filled) Color.WHITE else accent)
        background = if (filled) round(accent, 28) else round(Color.TRANSPARENT, 28, 2, accent)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun link(label: String, onClick: () -> Unit) = text(label, 14f, accent, bold = true).apply {
        setPadding(dp(4), dp(10), dp(12), dp(10))
        isClickable = true
        setOnClickListener { onClick() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SendHub.init(this)
        night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        window.statusBarColor = bg
        window.navigationBarColor = bg
        if (!night && Build.VERSION.SDK_INT >= 26) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        setContentView(build())
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        takeShared(intent)
        search()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeShared(intent)
    }

    private fun build(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(28))
        }
        col.addView(text("Air Fiber", 28f, bold = true))
        col.addView(text("Send files to your TV over Wi-Fi", 15f, muted))
        linkNote = text("", 13f, muted, bold = true).apply { setPadding(0, dp(6), 0, 0) }
        col.addView(linkNote)

        col.addView(text("SEND TO", 12f, muted, bold = true).apply { letterSpacing = 0.08f }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(24); bottomMargin = dp(8) })
        deviceBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(deviceBox)
        searchNote = text("", 14f, muted).apply { setPadding(dp(4), dp(6), 0, 0) }
        col.addView(searchNote)
        val links = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        links.addView(link("Search again") { search() })
        links.addView(link("Enter the TV's address") { enterAddress() })
        col.addView(links)

        col.addView(pill("Choose files", false) { pick() }, LinearLayout.LayoutParams(MATCH_PARENT, dp(56)).apply { topMargin = dp(16) })
        sendButton = pill("Send", true) { send() }
        col.addView(sendButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(56)).apply { topMargin = dp(12) })
        message = text("", 14f, muted).apply { setPadding(dp(4), dp(10), dp(4), 0); visibility = View.GONE }
        col.addView(message)

        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        itemsTitle = text("FILES", 12f, muted, bold = true).apply { letterSpacing = 0.08f }
        head.addView(itemsTitle, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        cancelButton = link("Cancel") { SendHub.cancel = true }
        head.addView(cancelButton)
        clearButton = link("Clear list") { SendHub.items.removeAll { it.state != Item.SENDING && it.state != Item.WAITING } }
        head.addView(clearButton)
        col.addView(head, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(18) })
        itemBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(itemBox)

        return ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
            fitsSystemWindows = true
            addView(col)
        }
    }

    // ---------------------------------------------------------------- finding TVs

    private fun search() {
        if (searching) return
        searching = true
        showDevices()
        thread {
            val found = LinkedHashMap<String, Device>()
            for (d in Client.discover()) found[d.host] = d
            for (h in SendHub.manualHosts) if (h !in found) Client.info(h)?.let { found[h] = it }
            SendHub.target?.let { t -> if (t.host !in found) Client.info(t.host)?.let { found[t.host] = it } }
            if (found.isEmpty()) for (d in Client.scan()) found[d.host] = d // broadcasts blocked: knock on every address
            handler.post {
                devices = found.values.toList()
                searching = false
                val old = SendHub.target
                val same = devices.firstOrNull { it.host == old?.host } ?: devices.firstOrNull { it.id.isNotEmpty() && it.id == old?.id }
                if (same != null) SendHub.choose(same) else if (old == null && devices.size == 1) SendHub.choose(devices[0])
                showDevices()
            }
        }
    }

    private fun showDevices() {
        deviceBox.removeAllViews()
        val target = SendHub.target
        val shown = ArrayList(devices)
        if (target != null && shown.none { it.host == target.host }) shown.add(0, target)
        for (d in shown) {
            val selected = d.host == target?.host
            val online = devices.any { it.host == d.host }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = round(cardColor, 16, if (selected) 2 else 0, accent)
                setPadding(dp(16), dp(12), dp(16), dp(12))
                isClickable = true
                setOnClickListener { SendHub.choose(d); showDevices() }
            }
            row.addView(text(d.name, 17f, bold = true))
            val state = when {
                online -> if (d.link.isEmpty()) d.host else "${d.host}  ·  ${d.link}"
                searching -> "${d.host}  ·  looking…"
                else -> "${d.host}  ·  not found right now"
            }
            row.addView(text(state, 13f, if (online || searching) muted else bad))
            deviceBox.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })
        }
        searchNote.text = when {
            searching -> "Looking for TVs on this Wi-Fi…"
            shown.isEmpty() -> "No TV found. Open Air Fiber on the TV and make sure the phone is on the same Wi-Fi, then search again. You can also enter the address the TV shows."
            else -> ""
        }
        searchNote.visibility = if (searchNote.text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun enterAddress() {
        val input = EditText(this).apply {
            hint = "192.168.1.50"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        val wrap = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) }
        AlertDialog.Builder(this).setTitle("TV address").setMessage("Type the address shown on the TV's Air Fiber screen.").setView(wrap)
            .setPositiveButton("Add") { _, _ ->
                val host = input.text.toString().trim().removePrefix("http://").substringBefore('/').substringBefore(':')
                if (host.isEmpty()) return@setPositiveButton
                thread {
                    val d = Client.info(host, timeoutMs = 4000)
                    handler.post {
                        if (d == null) Toast.makeText(this, "No Air Fiber TV answered at $host", Toast.LENGTH_LONG).show()
                        else {
                            SendHub.manualHosts = SendHub.manualHosts + host
                            devices = devices.filter { it.host != host } + d
                            SendHub.choose(d)
                            showDevices()
                        }
                    }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    // ---------------------------------------------------------------- choosing and sending files

    private fun pick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try {
            startActivityForResult(i, 7)
        } catch (_: Exception) {
            Toast.makeText(this, "This phone has no file picker.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != 7 || resultCode != RESULT_OK || data == null) return
        val uris = ArrayList<Uri>()
        data.clipData?.let { for (k in 0 until it.itemCount) it.getItemAt(k).uri?.let(uris::add) }
        if (uris.isEmpty()) data.data?.let(uris::add)
        add(uris)
    }

    /** Files shared to Air Fiber from another app (gallery, file manager…). */
    private fun takeShared(intent: Intent?) {
        if (intent == null || intent.getBooleanExtra("af_taken", false)) return
        val uris = ArrayList<Uri>()
        @Suppress("DEPRECATION")
        when (intent.action) {
            Intent.ACTION_SEND -> intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let(uris::add)
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let(uris::addAll)
        }
        intent.putExtra("af_taken", true)
        add(uris)
    }

    private fun add(uris: List<Uri>) {
        if (uris.isEmpty()) return
        thread {
            val items = uris.map { SendHub.describe(it) }
            handler.post { SendHub.items.addAll(items) }
        }
    }

    private fun send() {
        val ready = SendHub.items.filter { it.state == Item.READY || it.state == Item.FAILED }
        val target = SendHub.target
        if (target == null) {
            Toast.makeText(this, "Choose a TV first.", Toast.LENGTH_SHORT).show()
            return
        }
        if (SendHub.running) return
        if (ready.isEmpty()) {
            pick()
            return
        }
        for (i in ready) { i.state = Item.WAITING; i.note = null; i.sent = 0; i.speed = 0 }
        val service = Intent(this, SendService::class.java).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Hand the service our permission to read the chosen files.
        val clip = ClipData.newRawUri("files", ready[0].uri)
        for (i in ready.drop(1)) clip.addItem(ClipData.Item(i.uri))
        service.clipData = clip
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(service) else startService(service)
        } catch (e: Exception) {
            for (i in ready) { i.state = Item.FAILED; i.note = "Could not start sending" }
            Toast.makeText(this, "Could not start sending: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // ---------------------------------------------------------------- keeping the screen current

    override fun onResume() {
        super.onResume()
        tick.run()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tick)
    }

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 300)
        }
    }

    private fun refresh() {
        val link = SendHub.link()
        linkNote.text = when {
            link == null -> "This phone is not on Wi-Fi"
            link.slow -> "This phone: ${link.text}. That band is slow; join your 5 GHz Wi-Fi for fast transfers."
            else -> "This phone: ${link.text}"
        }
        linkNote.setTextColor(if (link == null || link.slow) bad else good)
        val items = SendHub.items.toList()
        if (items != shownItems) {
            shownItems = items
            itemBox.removeAllViews()
            rows.keys.retainAll(items.toSet())
            for (it in items) {
                val row = rows.getOrPut(it) { makeRow(it) }
                (row.view.parent as? LinearLayout)?.removeView(row.view)
                itemBox.addView(row.view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })
            }
        }
        val ready = if (SendHub.running) emptyList() else items.filter { it.state == Item.READY || it.state == Item.FAILED }
        val again = ready.isNotEmpty() && ready.all { it.state == Item.FAILED }
        val target = SendHub.target
        sendButton.text = when {
            ready.isEmpty() && SendHub.running -> "Sending…"
            ready.isEmpty() -> if (target != null) "Send to ${target.name}" else "Send"
            else -> (if (again) "Try again: " else "Send ") + "${ready.size} ${if (ready.size == 1) "file" else "files"} (${humanSize(ready.sumOf { maxOf(0, it.size) })})" + if (target != null) " to ${target.name}" else ""
        }
        sendButton.alpha = if (ready.isEmpty() || target == null) 0.45f else 1f
        val msg = SendHub.message
        message.text = msg ?: ""
        message.visibility = if (msg == null) View.GONE else View.VISIBLE
        itemsTitle.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        cancelButton.visibility = if (SendHub.running) View.VISIBLE else View.GONE
        clearButton.visibility = if (items.isNotEmpty() && !SendHub.running) View.VISIBLE else View.GONE
        for (it in items) {
            val row = rows[it] ?: continue
            val size = maxOf(1, it.size)
            when (it.state) {
                Item.READY -> { row.sub.text = "${humanSize(maxOf(0, it.size))}  ·  ready to send"; row.sub.setTextColor(muted); row.bar.visibility = View.GONE }
                Item.WAITING -> { row.sub.text = "${humanSize(it.size)}  ·  waiting"; row.sub.setTextColor(muted); row.bar.visibility = View.GONE }
                Item.SENDING -> {
                    val left = if (it.speed > 0) "  ·  ${humanTime((it.size - it.sent) / it.speed)} left" else ""
                    row.sub.text = it.note?.takeIf { _ -> it.speed == 0L } ?: "${humanSize(it.sent)} of ${humanSize(it.size)}  ·  ${humanSpeed(it.speed)}$left"
                    row.sub.setTextColor(muted)
                    row.bar.visibility = View.VISIBLE
                    row.bar.progress = (it.sent * 1000 / size).toInt()
                }
                Item.DONE -> { row.sub.text = "Sent  ·  ${humanSize(it.size)}"; row.sub.setTextColor(good); row.bar.visibility = View.GONE }
                else -> { row.sub.text = it.note ?: "Not sent"; row.sub.setTextColor(bad); row.bar.visibility = View.GONE }
            }
        }
    }

    private fun makeRow(item: Item): Row {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(cardColor, 16)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        box.addView(text(item.name, 16f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(accent)
            visibility = View.GONE
        }
        box.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(6)).apply { topMargin = dp(8); bottomMargin = dp(4) })
        val sub = text("", 13f, muted)
        box.addView(sub)
        box.setOnLongClickListener {
            if (item.state != Item.SENDING && item.state != Item.WAITING) SendHub.items.remove(item)
            true
        }
        return Row(box, sub, bar)
    }
}
