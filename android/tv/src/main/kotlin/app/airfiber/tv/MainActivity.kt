package app.airfiber.tv

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import app.airfiber.core.Proto
import app.airfiber.core.humanSize
import app.airfiber.core.humanSpeed
import app.airfiber.core.humanTime
import java.io.File

/**
 * The one screen of the TV app, built for a remote: everything is reachable with the arrows and
 * OK, the focused control is always clearly lit, and text is sized to be read from the sofa.
 */
class MainActivity : Activity() {
    private val bg = Color.parseColor("#0E1116")
    private val panel = Color.parseColor("#171B22")
    private val raised = Color.parseColor("#222835")
    private val fg = Color.parseColor("#F2F4F7")
    private val muted = Color.parseColor("#9AA4B2")
    private val accent = Color.parseColor("#4F8CFF")
    private val good = Color.parseColor("#34D399")
    private val warn = Color.parseColor("#FBBF24")

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var tvName: TextView
    private lateinit var address: TextView
    private lateinit var hint: TextView
    private lateinit var linkView: TextView
    private lateinit var askButton: TextView
    private lateinit var bootButton: TextView
    private lateinit var card: LinearLayout
    private lateinit var cardTitle: TextView
    private lateinit var cardDetail: TextView
    private lateinit var bar: ProgressBar
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private lateinit var folder: TextView
    private var files: List<File> = emptyList()
    private var shownVersion = -1
    private var approvalDialog: AlertDialog? = null
    private var approvalFor: Approval? = null
    private var shownEvent: String? = null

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

    /** A button for the remote: lights up and grows a little when it has the focus. */
    private fun button(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), 0, dp(18), 0)
        isFocusable = true
        isClickable = true
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), round(accent, 12))
            addState(intArrayOf(android.R.attr.state_pressed), round(accent, 12))
            addState(intArrayOf(), round(raised, 12))
        }
        setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(Color.WHITE, fg)))
        setOnFocusChangeListener { v, has -> v.animate().scaleX(if (has) 1.03f else 1f).scaleY(if (has) 1.03f else 1f).setDuration(120).start() }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(40)).apply { topMargin = dp(7) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Hub.init(this)
        ReceiverService.start(this)
        setContentView(build())
        if (Build.VERSION.SDK_INT in 23..29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        Hub.resetDir()
        shownVersion = -1
    }

    private fun build(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(bg)
            // Keep clear of the edges: many TVs cut a little off the picture.
            setPadding(dp(48), dp(27), dp(48), dp(27))
        }

        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        brand.addView(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        brand.addView(text("Air Fiber", 24f, bold = true).apply { setPadding(dp(12), 0, 0, 0) })
        left.addView(brand)

        status = text("", 13f, good, bold = true).apply {
            setPadding(dp(14), dp(6), dp(14), dp(6))
            letterSpacing = 0.06f
        }
        left.addView(status, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(22) })
        tvName = text("", 28f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        left.addView(tvName, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        address = text("", 20f, muted).apply { typeface = Typeface.MONOSPACE }
        left.addView(address, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(2) })
        linkView = text("", 14f, good, bold = true)
        left.addView(linkView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        hint = text("", 14f, muted).apply { setLineSpacing(0f, 1.15f) }
        left.addView(hint, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) })

        left.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        left.addView(button("Rename this TV") { rename() })
        askButton = button("") { Hub.askNew = !Hub.askNew; labels() }
        left.addView(askButton)
        bootButton = button("") { Hub.autoStart = !Hub.autoStart; labels() }
        left.addView(bootButton)
        left.addView(button("Allowed devices") { devices() })
        root.addView(left, LinearLayout.LayoutParams(0, MATCH_PARENT, 4f))

        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(panel, 20)
            setPadding(dp(20), dp(18), dp(20), dp(14))
        }
        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(raised, 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            visibility = View.GONE
        }
        cardTitle = text("", 17f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }
        card.addView(cardTitle)
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#3A4252"))
        }
        card.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(8)).apply { topMargin = dp(10); bottomMargin = dp(8) })
        cardDetail = text("", 14f, muted)
        card.addView(cardDetail)
        right.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(14) })

        right.addView(text("Received files", 18f, bold = true))
        folder = text("", 13f, muted).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.START }
        right.addView(folder)

        val holder = FrameLayout(this)
        list = ListView(this).apply {
            divider = null
            // The highlight shows only while the list has the focus, so one thing is lit at a time.
            selector = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), round(Color.parseColor("#2B4A86"), 12, 2, accent))
                addState(intArrayOf(), round(Color.TRANSPARENT, 12))
            }
            setDrawSelectorOnTop(false)
            isVerticalScrollBarEnabled = false
            adapter = FilesAdapter()
            setOnItemClickListener { _, _, pos, _ -> files.getOrNull(pos)?.let { actions(it) } }
        }
        holder.addView(list, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        empty = text("Nothing here yet.\nFiles you send to this TV appear in this list.", 15f, muted).apply { gravity = Gravity.CENTER }
        holder.addView(empty, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        right.addView(holder, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })
        root.addView(right, LinearLayout.LayoutParams(0, MATCH_PARENT, 6f).apply { leftMargin = dp(36) })

        labels()
        return root
    }

    private fun labels() {
        askButton.text = "Ask before a new device can send:  " + if (Hub.askNew) "On" else "Off"
        bootButton.text = "Start when the TV starts:  " + if (Hub.autoStart) "On" else "Off"
    }

    private inner class FilesAdapter : BaseAdapter() {
        override fun getCount() = files.size
        override fun getItem(position: Int) = files[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(9), dp(14), dp(9))
                addView(text("", 16f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
                addView(text("", 13f, muted))
            }
            val f = files[position]
            (row.getChildAt(0) as TextView).text = f.name
            val whenText = DateUtils.getRelativeTimeSpanString(f.lastModified(), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            val sub = f.parentFile?.takeIf { it != Hub.dir() }?.let { it.relativeTo(Hub.dir()).path + "  ·  " } ?: ""
            (row.getChildAt(1) as TextView).text = "$sub${humanSize(f.length())}  ·  $whenText"
            return row
        }
    }

    override fun onResume() {
        super.onResume()
        Hub.uiVisible = true
        ReceiverService.start(this)
        shownVersion = -1
        tick.run()
    }

    override fun onPause() {
        super.onPause()
        Hub.uiVisible = false
        handler.removeCallbacks(tick)
        // Nobody is looking any more: a waiting request is answered "no".
        Hub.pending?.latch?.countDown()
        approvalDialog?.dismiss()
        approvalDialog = null
    }

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 400)
        }
    }

    private fun refresh() {
        val ip = Hub.ip()
        val error = Hub.serverError
        val busy = Hub.active.values.toList()
        val (label, color) = when {
            error != null -> "●  PROBLEM" to warn
            ip == null -> "●  NO NETWORK" to warn
            busy.isNotEmpty() -> "●  RECEIVING" to accent
            else -> "●  READY TO RECEIVE" to good
        }
        status.text = label
        status.setTextColor(color)
        status.background = round(Color.argb(38, Color.red(color), Color.green(color), Color.blue(color)), 99)
        tvName.text = Hub.name
        address.text = ip ?: "Not connected"
        val link = if (ip == null) null else Hub.link()
        linkView.text = when {
            ip == null -> ""
            link == null -> "Network cable"
            link.slow -> "${link.text}  ·  slow band"
            else -> link.text
        }
        linkView.setTextColor(if (link?.slow == true) warn else good)
        hint.text = when {
            error != null -> error
            ip == null -> "Connect this TV to your Wi-Fi or network cable. It must be the same network as your phone and PC."
            link?.slow == true -> "This TV is on 2.4 GHz Wi-Fi, which is several times slower. Connect it to your 5 GHz Wi-Fi or a network cable for fast transfers."
            else -> "Open Air Fiber on your phone or PC and choose this TV. Or open http://$ip:${Proto.PORT} in any browser."
        }
        val dir = Hub.dir()
        folder.text = "${dir.path}  ·  ${humanSize(dir.usableSpace)} free"

        if (busy.isEmpty()) {
            card.visibility = View.GONE
        } else {
            card.visibility = View.VISIBLE
            val total = busy.sumOf { it.size }
            val done = busy.sumOf { it.done }
            val speed = busy.sumOf { it.speed }
            val t = busy[0]
            cardTitle.text = if (busy.size == 1) "${t.name}  from ${t.from}" else "${busy.size} files from ${t.from}"
            bar.progress = if (total > 0) (done * 1000 / total).toInt() else 0
            val left = if (speed > 0) "  ·  ${humanTime((total - done) / speed)} left" else ""
            cardDetail.text = "${humanSize(done)} of ${humanSize(total)}  ·  ${humanSpeed(speed)}$left"
        }

        if (shownVersion != Hub.filesVersion) {
            shownVersion = Hub.filesVersion
            files = Hub.files()
            (list.adapter as BaseAdapter).notifyDataSetChanged()
            empty.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
            list.visibility = if (files.isEmpty()) View.INVISIBLE else View.VISIBLE
        }

        val event = Hub.lastEvent
        if (event != null && event != shownEvent) {
            shownEvent = event
            Toast.makeText(this, event, Toast.LENGTH_LONG).show()
        }

        val p = Hub.pending
        if (p != null && p !== approvalFor) {
            approvalFor = p
            approvalDialog?.dismiss()
            approvalDialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Allow “${p.name}” to send files?")
                .setMessage("It will be remembered, so you are asked only once for this device.")
                .setPositiveButton("Allow") { _, _ -> p.allowed = true; p.latch.countDown() }
                .setNegativeButton("Don't allow") { _, _ -> p.latch.countDown() }
                .setOnCancelListener { p.latch.countDown() }
                .show().also { it.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus() }
        } else if (p == null && approvalDialog != null) {
            approvalDialog?.dismiss()
            approvalDialog = null
            approvalFor = null
        }
    }

    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    private fun rename() {
        val input = EditText(this).apply {
            setText(Hub.name)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setSelection(text.length)
        }
        val wrap = FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) }
        dialog().setTitle("Name of this TV").setMessage("This is the name your phone and PC show.").setView(wrap)
            .setPositiveButton("Save") { _, _ -> if (input.text.isNotBlank()) Hub.name = input.text.toString() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun devices() {
        val names = Hub.trustedNames()
        val b = dialog().setTitle("Allowed devices")
        if (names.isEmpty()) b.setMessage("No device has been allowed yet. The first time a phone or PC sends a file, this TV asks you.")
        else b.setMessage(names.joinToString("\n")).setNeutralButton("Forget all") { _, _ -> Hub.forgetAll() }
        b.setPositiveButton("Close", null).show()
    }

    private fun actions(f: File) {
        val isApk = f.extension.equals("apk", true)
        val items = arrayOf(if (isApk) "Install" else "Open", "Delete")
        dialog().setTitle(f.name).setItems(items) { _, which ->
            if (which == 0) open(f) else confirmDelete(f)
        }.show()
    }

    private fun open(f: File) {
        val uri = if (Build.VERSION.SDK_INT >= 24) FileShare.uri(f) else Uri.fromFile(f)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, FileShare.mime(f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(i)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "No app on this TV can open this kind of file.", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not open the file: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmDelete(f: File) {
        dialog().setTitle("Delete this file?").setMessage(f.name)
            .setPositiveButton("Delete") { _, _ ->
                if (!f.delete()) Toast.makeText(this, "Could not delete the file.", Toast.LENGTH_LONG).show()
                Hub.filesVersion++
            }
            .setNegativeButton("Keep", null).show()
    }
}
