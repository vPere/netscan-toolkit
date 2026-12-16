package dev.watchlab.nethealth

import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import dev.watchlab.netcore.Check
import dev.watchlab.netcore.Health
import dev.watchlab.netcore.Icmp
import dev.watchlab.netcore.Level
import dev.watchlab.netcore.Screen
import dev.watchlab.netcore.TileCache
import dev.watchlab.netcore.Ui
import dev.watchlab.netcore.WifiKeeper
import dev.watchlab.netcore.WifiLink
import java.net.Inet4Address
import java.net.InetAddress

const val ACCENT = 0xFFF06292.toInt()

/** Network health checks: router, DNS, Pi-hole blocking, internet, DNS bypass. */
class MainActivity : Activity() {
    private lateinit var scr: Screen
    private lateinit var keeper: WifiKeeper
    private lateinit var overall: TextView
    private lateinit var checksBox: LinearLayout
    private var link: WifiLink? = null
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keeper = WifiKeeper(this)
        scr = Screen(this, ACCENT, "NetHealth")
        scr.header()
        overall = scr.text("…", 22f, ACCENT, bold = true)
        checksBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scr.col.addView(checksBox)
        scr.button("Run checks again") { runChecks() }
    }

    override fun onResume() {
        super.onResume()
        overall.text = "Bringing up Wi-Fi…"
        keeper.acquire { l, err ->
            link = l
            if (l == null) { overall.text = "No Wi-Fi"; overall.setTextColor(Ui.BAD) }
            else runChecks()
        }
    }

    override fun onPause() {
        super.onPause()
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
}
