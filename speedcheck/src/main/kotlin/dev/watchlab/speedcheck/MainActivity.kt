package dev.watchlab.speedcheck

import android.app.Activity
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Bundle
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import dev.watchlab.netcore.Screen
import dev.watchlab.netcore.Store
import dev.watchlab.netcore.TileCache
import dev.watchlab.netcore.Ui
import dev.watchlab.netcore.WifiKeeper
import dev.watchlab.netcore.WifiLink
import dev.watchlab.wearkit.SimpleTileService
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

const val ACCENT = 0xFF64B5F6.toInt()

/** Internet speed test on M-Lab NDT7, over the watch's Wi-Fi (never the phone's Bluetooth link). */
class MainActivity : Activity() {
    private lateinit var scr: Screen
    private lateinit var keeper: WifiKeeper
    private lateinit var status: TextView
    private lateinit var down: TextView
    private lateinit var up: TextView
    private lateinit var ping: TextView
    private lateinit var go: TextView
    private lateinit var history: LinearLayout
    private val store by lazy { Store(this) }
    private var link: WifiLink? = null
    private var running = false
    private var cancel = AtomicBoolean(false)
    private var resumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keeper = WifiKeeper(this)
        scr = Screen(this, ACCENT, "SpeedCheck")
        scr.header()
        down = scr.text("↓ —", 24f, ACCENT, bold = true)
        up = scr.text("↑ —", 18f, Ui.FG, bold = true)
        ping = scr.text("M-Lab NDT7", 11f, Ui.DIM)
        go = roundButton("GO") { if (running) stop() else start() }
        status = scr.text("Bringing up Wi-Fi…", 11f, Ui.DIM)
        scr.space(8f)
        scr.text("History", 11f, Ui.DIM)
        history = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scr.col.addView(history)
        renderHistory()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        renderHistory()
        if (running) return
        keeper.acquire { l, err ->
            link = l
            status.text = if (l == null) (err ?: "No Wi-Fi") else "Ready. Uses ~10–40 MB of data."
        }
    }

    // Wear OS returns to the watch face after a few seconds, so a running test keeps going in the
    // background; Wi-Fi is released when it finishes. The result lands in History and on the tile.
    override fun onPause() {
        super.onPause()
        resumed = false
        if (!running) keeper.release()
    }

    override fun onDestroy() {
        super.onDestroy()
        cancel.set(true)
        keeper.release()
    }

    private fun stop() {
        cancel.set(true)
        if (running) { running = false; go.text = "GO"; status.text = "Stopped." }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun start() {
        val l = link ?: run { status.text = "Waiting for Wi-Fi…"; return }
        running = true
        cancel = AtomicBoolean(false)
        val myCancel = cancel
        go.text = "STOP"
        down.text = "↓ —"; up.text = "↑ —"; ping.text = "M-Lab NDT7"
        status.text = "Finding the nearest M-Lab server…"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val client = OkHttpClient.Builder()
            .socketFactory(l.network.socketFactory)
            .dns(object : Dns { override fun lookup(hostname: String) = l.network.getAllByName(hostname).toList() })
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
        Ui.bg {
            wifiBoost(this) {
                val ndt = Ndt7(client)
                val r = runCatching {
                    val target = ndt.locate()
                    Ui.ui { status.text = "Server: ${target.place} · downloading…" }
                    val d = ndt.download(target, myCancel) { m -> Ui.ui { if (running) down.text = "↓ %.1f".format(m) } }
                    Ui.ui { down.text = "↓ %.1f Mbps".format(d.mbps); status.text = "Server: ${target.place} · uploading…" }
                    val u = ndt.upload(target, myCancel) { m -> Ui.ui { if (running) up.text = "↑ %.1f".format(m) } }
                    Triple(target, d, u)
                }
                Ui.ui {
                    if (!resumed) keeper.release()
                    if (myCancel.get()) return@ui
                    running = false
                    go.text = "AGAIN"
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    r.onSuccess { (t, d, u) ->
                        val rtt = d.minRttMs ?: u.minRttMs
                        down.text = "↓ %.1f Mbps".format(d.mbps)
                        up.text = "↑ %.1f Mbps".format(u.mbps)
                        ping.text = rtt?.let { "ping %.0f ms".format(it) } ?: ""
                        status.text = "Server: ${t.place}"
                        save(d.mbps, u.mbps, rtt, t.city ?: t.machine)
                    }.onFailure {
                        status.text = "Test failed: ${it.message ?: it.javaClass.simpleName}"
                        android.util.Log.w("netapps", "speed test failed", it)
                    }
                }
            }
        }
    }

    /** A circular button, about a third of the screen wide, so it fits inside a round display. */
    private fun roundButton(label: String, onClick: () -> Unit): TextView {
        val size = (resources.displayMetrics.widthPixels * if (scr.watch) 0.28 else 0.3).toInt()
        val b = TextView(this).apply {
            text = label
            textSize = if (scr.watch) 16f else 20f
            setTextColor(android.graphics.Color.BLACK)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(ACCENT)
            }
            setOnClickListener { onClick() }
        }
        scr.col.addView(b, LinearLayout.LayoutParams(size, size).apply {
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            topMargin = scr.dp(6f)
        })
        return b
    }

    private fun save(downMbps: Double, upMbps: Double, rtt: Double?, where: String) {
        val line = listOf(System.currentTimeMillis(), "%.1f".format(downMbps), "%.1f".format(upMbps), rtt?.let { "%.0f".format(it) } ?: "", where).joinToString("|")
        val old = store.str("history", "")!!.split('\n').filter { it.isNotBlank() }
        store.put("history", (listOf(line) + old).take(20).joinToString("\n"))
        renderHistory()
        TileCache.put(this, "SpeedCheck", "↓ %.0f".format(downMbps), "↑ %.0f Mbps".format(upMbps) + (rtt?.let { " · %.0f ms".format(it) } ?: ""), ACCENT)
        SimpleTileService.refresh(this, SpeedTile::class.java)
    }

    private fun renderHistory() {
        history.removeAllViews()
        val rows = store.str("history", "")!!.split('\n').filter { it.isNotBlank() }
        if (rows.isEmpty()) {
            history.addView(TextView(this).apply { text = "No tests yet"; setTextColor(Ui.DIM); textSize = 11f; gravity = android.view.Gravity.CENTER })
            return
        }
        for (r in rows) {
            val p = r.split('|')
            if (p.size < 5) continue
            val time = p[0].toLongOrNull()?.let { Ui.time(it) } ?: ""
            history.addView(TextView(this).apply {
                text = "$time  ↓ ${p[1]}  ↑ ${p[2]}" + (if (p[3].isNotEmpty()) "  ${p[3]} ms" else "") + "\n${p[4]}"
                setTextColor(Ui.FG)
                textSize = 11.5f
                gravity = android.view.Gravity.CENTER
                setPadding(0, scr.dp(3f), 0, scr.dp(3f))
            })
        }
    }
}

/**
 * Takes Wi-Fi out of power-save for the test. Watches keep Wi-Fi in deep power-save, which
 * held an earlier test to ~2 Mbit/s; with these locks the same link measured ~6 Mbit/s.
 */
@Suppress("DEPRECATION")
fun <T> wifiBoost(ctx: Context, block: () -> T): T {
    val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)
    val locks = listOfNotNull(
        runCatching { wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "speedcheck:lowlat") }.getOrNull(),
        runCatching { wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "speedcheck:perf") }.getOrNull(),
    )
    locks.forEach { runCatching { it.setReferenceCounted(false); it.acquire() } }
    try {
        return block()
    } finally {
        locks.forEach { runCatching { it.release() } }
    }
}
