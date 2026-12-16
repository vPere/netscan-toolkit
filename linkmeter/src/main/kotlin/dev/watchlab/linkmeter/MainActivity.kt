package dev.watchlab.linkmeter

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import dev.watchlab.netcore.Icmp
import dev.watchlab.netcore.Perms
import dev.watchlab.netcore.Screen
import dev.watchlab.netcore.Stats
import dev.watchlab.netcore.Store
import dev.watchlab.netcore.TcpProbe
import dev.watchlab.netcore.Ui
import dev.watchlab.netcore.WifiKeeper
import dev.watchlab.netcore.WifiLink
import dev.watchlab.netcore.WifiMath

const val ACCENT = 0xFF81C784.toInt()

fun rssiColor(rssi: Int) = when {
    rssi >= -67 -> Ui.GOOD
    rssi >= -75 -> Ui.WARN
    else -> Ui.BAD
}

class MainActivity : Activity() {
    private lateinit var scr: Screen
    private lateinit var wm: WifiManager
    private lateinit var keeper: WifiKeeper
    private lateinit var rssiText: TextView
    private lateinit var qualityText: TextView
    private lateinit var spark: SparkView
    private lateinit var details: TextView
    private lateinit var latency: TextView
    private lateinit var walkButton: TextView
    private lateinit var walkText: TextView
    private val store by lazy { Store(this) }
    private var link: WifiLink? = null
    private var ticks = 0
    private var running = false
    private var rssi = -127
    private var walking = false
    private var walkBest = -127
    private var walkWorst = 0
    private var lastComplication = 0L
    private var latencyBusy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        wm = applicationContext.getSystemService(WifiManager::class.java)
        keeper = WifiKeeper(this)
        scr = Screen(this, ACCENT, "LinkMeter")
        scr.header()
        rssiText = scr.text("—", 34f, ACCENT, bold = true)
        qualityText = scr.text("", 12f, Ui.DIM)
        spark = SparkView(this)
        scr.add(spark, 56f)
        latency = scr.text("Router latency: …", 11.5f, Ui.DIM)
        walkButton = scr.button("Start walk mode") { toggleWalk() }
        walkText = scr.text("Walk around: the watch buzzes faster where the signal is stronger.", 10.5f, Ui.DIM)
        details = scr.text("", 11.5f, Ui.FG, center = false)
        if (!Perms.hasFineLocation(this)) requestPermissions(Perms.wifiScan(), 1)
    }

    override fun onResume() {
        super.onResume()
        keeper.acquire { l, err ->
            link = l
            if (l == null) latency.text = err ?: "Wi-Fi isn't connected"
        }
        running = true
        tick.run()
    }

    override fun onPause() {
        super.onPause()
        running = false
        Ui.cancel(tick)
        if (walking) toggleWalk()
        keeper.release()
    }

    private val tick: Runnable = object : Runnable {
        override fun run() {
            if (!running) return
            update()
            ticks++
            Ui.later(1000, this)
        }
    }

    @Suppress("DEPRECATION")
    private fun update() {
        val info: WifiInfo? = wm.connectionInfo
        if (info == null || info.rssi !in -110..-1) { // -127 means not connected
            rssi = -127
            rssiText.text = "—"
            qualityText.text = "Not connected to Wi-Fi"
            return
        }
        rssi = info.rssi
        rssiText.text = "$rssi dBm"
        rssiText.setTextColor(rssiColor(rssi))
        qualityText.text = WifiMath.quality(rssi)
        spark.push(rssi)

        val ssid = info.ssid?.removeSurrounding("\"")?.takeIf { it != "<unknown ssid>" } ?: "hidden (needs location permission)"
        val l = link
        details.text = buildString {
            appendLine("Network: $ssid")
            info.bssid?.takeIf { it != "02:00:00:00:00:00" }?.let { appendLine("Access point: $it") }
            appendLine("Band: ${WifiMath.band(info.frequency).label} · ch ${WifiMath.channel(info.frequency)}")
            val std = when (info.wifiStandard) { 4 -> "Wi-Fi 4"; 5 -> "Wi-Fi 5"; 6 -> "Wi-Fi 6"; 8 -> "Wi-Fi 7"; else -> null }
            std?.let { appendLine("Standard: $it") }
            appendLine("Link: ↑ ${info.txLinkSpeedMbps} / ↓ ${info.rxLinkSpeedMbps} Mbps")
            if (l != null) {
                appendLine("IP: ${l.ip?.hostAddress}/${l.prefix}")
                appendLine("Router: ${l.gateway?.hostAddress ?: "?"}")
                append("DNS: ${l.dns.joinToString { it.hostAddress ?: "?" }}")
            }
        }

        if (walking) {
            walkBest = maxOf(walkBest, rssi)
            walkWorst = minOf(walkWorst, rssi)
            walkText.text = "Best $walkBest dBm · worst $walkWorst dBm"
        }
        if (ticks % 3 == 0) measureLatency()
        val now = System.currentTimeMillis()
        store.put("rssi", rssi.toLong()); store.put("rssi_time", now)
        if (now - lastComplication > 30_000) { lastComplication = now; Hooks.refresh(this) }
    }

    private fun measureLatency() {
        val l = link ?: return
        val gw = l.gateway ?: return
        if (latencyBusy) return
        latencyBusy = true
        Ui.bg {
            val samples = Icmp.ping(l, gw, 3, 150, 800)?.takeIf { s -> s.any { it != null } }
                ?: TcpProbe.answeringPort(l, gw, listOf(80, 53, 443))?.let { TcpProbe.rtt(l, gw, it, 3) }
            val s = Stats.of(samples ?: listOf(null))
            Ui.ui {
                latencyBusy = false
                latency.text = "Router latency: ${s.describe()}"
            }
        }
    }

    private fun toggleWalk() {
        walking = !walking
        if (walking) {
            walkBest = -127; walkWorst = 0
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            walkButton.text = "Stop walk mode"
            buzz.run()
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            walkButton.text = "Start walk mode"
            Ui.cancel(buzz)
        }
    }

    private val vibrator: Vibrator by lazy {
        if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java).defaultVibrator
        else @Suppress("DEPRECATION") getSystemService(Vibrator::class.java)
    }

    /** Geiger-counter feedback: -40 dBm buzzes every 150 ms, -90 dBm every 1.5 s. */
    private val buzz: Runnable = object : Runnable {
        override fun run() {
            if (!walking) return
            if (rssi > -127) vibrator.vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE))
            val t = ((rssi + 90) / 50.0).coerceIn(0.0, 1.0)
            Ui.later((1500 - t * 1350).toLong(), this)
        }
    }
}

/** Last 90 seconds of signal strength, scaled -100..-30 dBm, with lines at -67 (good) and -80 (weak). */
class SparkView(ctx: Context) : View(ctx) {
    private val values = ArrayDeque<Int>()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = ACCENT }
    private val grid = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = 0xFF333333.toInt(); pathEffect = DashPathEffect(floatArrayOf(8f, 8f), 0f) }

    fun push(v: Int) {
        values.addLast(v)
        while (values.size > 90) values.removeFirst()
        invalidate()
    }

    private fun y(v: Int) = height * (1 - ((v + 100) / 70f).coerceIn(0f, 1f))

    override fun onDraw(canvas: Canvas) {
        canvas.drawLine(0f, y(-67), width.toFloat(), y(-67), grid)
        canvas.drawLine(0f, y(-80), width.toFloat(), y(-80), grid)
        if (values.size < 2) return
        val step = width / 89f
        val p = Path()
        val start = 90 - values.size
        values.forEachIndexed { i, v ->
            val x = (start + i) * step
            if (i == 0) p.moveTo(x, y(v)) else p.lineTo(x, y(v))
        }
        line.color = rssiColor(values.last())
        canvas.drawPath(p, line)
    }
}
