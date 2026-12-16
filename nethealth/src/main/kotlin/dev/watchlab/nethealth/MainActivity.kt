package dev.watchlab.nethealth

import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import dev.watchlab.netcore.Check
import dev.watchlab.netcore.Health
import dev.watchlab.netcore.HttpSpeed
import dev.watchlab.netcore.Icmp
import dev.watchlab.netcore.Iperf3
import dev.watchlab.netcore.Level
import dev.watchlab.netcore.Screen
import dev.watchlab.netcore.Store
import dev.watchlab.netcore.TileCache
import dev.watchlab.netcore.Ui
import dev.watchlab.netcore.WifiKeeper
import dev.watchlab.netcore.WifiLink
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean

const val ACCENT = 0xFFF06292.toInt()

/**
 * Health checks + speed tests. The iperf3 server defaults to 192.168.1.252; change it with
 *   adb shell am start -n dev.watchlab.nethealth/.MainActivity --es iperf 192.168.1.252
 */
class MainActivity : Activity() {
    private lateinit var scr: Screen
    private lateinit var keeper: WifiKeeper
    private lateinit var overall: TextView
    private lateinit var checksBox: LinearLayout
    private lateinit var speedText: TextView
    private val store by lazy { Store(this) }
    private var link: WifiLink? = null
    private var busy = false
    private val cancel = AtomicBoolean(false)

    private val iperfHost: String get() = store.str("iperf", "192.168.1.252") ?: "192.168.1.252"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringExtra("iperf")?.let { store.put("iperf", it.trim()) }
        keeper = WifiKeeper(this)
        scr = Screen(this, ACCENT, "NetHealth")
        scr.header()
        overall = scr.text("…", 22f, ACCENT, bold = true)
        checksBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scr.col.addView(checksBox)
        scr.button("Run checks again") { runChecks() }
        scr.space(10f)
        scr.text("Speed", 12f, Ui.DIM)
        speedText = scr.text("Test your internet or your home network.", 12f)
        scr.buttons("Internet" to { internetSpeed() }, "LAN" to { lanSpeed() })
        scr.text("LAN test uses the iperf3 server at $iperfHost", 10.5f, Ui.DIM)
    }

    override fun onResume() {
        super.onResume()
        cancel.set(false)
        overall.text = "Bringing up Wi-Fi…"
        keeper.acquire { l, err ->
            link = l
            if (l == null) { overall.text = "No Wi-Fi"; overall.setTextColor(Ui.BAD); speedText.text = err ?: "" }
            else runChecks()
        }
    }

    override fun onPause() {
        super.onPause()
        cancel.set(true)
        keeper.release()
    }

    private fun runChecks() {
        val l = link ?: return
        if (busy) return
        busy = true
        checksBox.removeAllViews()
        overall.text = "Checking…"
        overall.setTextColor(ACCENT)
        val pinger: (InetAddress, Int) -> List<Double?>? = { ip, n -> (ip as? Inet4Address)?.let { Icmp.ping(l, it, n, 150, 800) } }
        Ui.bg {
            val checks = Health(l, pinger).run(l.gateway, l.dns4) { c -> Ui.ui { addCheck(c) } }
            Ui.ui {
                busy = false
                val lvl = Health.overall(checks)
                overall.text = when (lvl) { Level.BAD -> "Problems found"; Level.WARN -> "Some issues"; else -> "All good" }
                overall.setTextColor(Ui.color(lvl))
                val router = checks.firstOrNull { it.name.startsWith("Router") }?.detail?.substringBefore(" ·")?.removePrefix("avg ")
                val inet = checks.firstOrNull { it.name == "Internet" }?.detail?.substringAfter("avg ", "")?.substringBefore(" ·")
                TileCache.put(this, "NetHealth", overall.text.toString(), listOfNotNull(router?.let { "router $it" }, inet?.ifBlank { null }?.let { "internet $it" }).joinToString(" · "), Ui.color(lvl))
                Hooks.refresh(this)
            }
        }
    }

    private fun addCheck(c: Check) {
        val row = TextView(this).apply {
            text = "● ${c.name}\n${c.detail}"
            setTextColor(Ui.color(c.level))
            textSize = if (scr.watch) 12f else 14f
            setPadding(0, scr.dp(3f), 0, scr.dp(3f))
        }
        checksBox.addView(row)
    }

    private fun internetSpeed() {
        val l = link ?: return
        if (busy) return
        busy = true
        speedText.text = "Downloading…"
        Ui.bg {
            val down = runCatching { HttpSpeed.download(l, 25_000_000, 8.0, cancel) { m -> Ui.ui { speedText.text = "↓ %.0f Mbps…".format(m) } } }
            Ui.ui { speedText.text = down.fold({ "↓ %.0f Mbps · uploading…".format(it) }, { "Download failed: ${it.message}" }) }
            val up = runCatching { HttpSpeed.upload(l, 10_000_000, 6.0, cancel) }
            Ui.ui {
                busy = false
                speedText.text = "Internet (Cloudflare)\n" + listOf(
                    down.fold({ "↓ %.0f Mbps".format(it) }, { "↓ failed" }),
                    up.fold({ "↑ %.0f Mbps".format(it) }, { "↑ failed" }),
                ).joinToString("   ")
            }
        }
    }

    private fun lanSpeed() {
        val l = link ?: return
        if (busy) return
        busy = true
        speedText.text = "Connecting to $iperfHost…"
        Ui.bg {
            val host = runCatching { InetAddress.getByName(iperfHost) }.getOrNull()
            if (host == null) { Ui.ui { busy = false; speedText.text = "Bad iperf3 address" }; return@bg }
            val down = runCatching { Iperf3(l).run(host, seconds = 4, reverse = true, cancel = cancel) { m -> Ui.ui { speedText.text = "↓ %.0f Mbps…".format(m) } } }
            Thread.sleep(800) // let the server reset between tests
            val up = runCatching { Iperf3(l).run(host, seconds = 4, reverse = false, cancel = cancel) { m -> Ui.ui { speedText.text = "↑ %.0f Mbps…".format(m) } } }
            Ui.ui {
                busy = false
                speedText.text = "Home network (iperf3)\n" + listOf(
                    down.fold({ "↓ %.0f Mbps".format(it.mbps) }, { "↓ ${it.message ?: "failed"}" }),
                    up.fold({ "↑ %.0f Mbps".format(it.mbps) }, { "↑ ${it.message ?: "failed"}" }),
                ).joinToString("   ")
            }
        }
    }
}
