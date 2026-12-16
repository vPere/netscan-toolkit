package dev.watchlab.lanfinder

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import dev.watchlab.netcore.Host
import dev.watchlab.netcore.Icmp
import dev.watchlab.netcore.LanScanner
import dev.watchlab.netcore.Pihole
import dev.watchlab.netcore.Screen
import dev.watchlab.netcore.Store
import dev.watchlab.netcore.TileCache
import dev.watchlab.netcore.Ui
import dev.watchlab.netcore.WifiKeeper
import dev.watchlab.netcore.WifiLink
import dev.watchlab.netcore.fmtMs
import java.util.concurrent.atomic.AtomicBoolean

const val ACCENT = 0xFFFFB74D.toInt()

object LanState {
    var hosts: List<Host> = emptyList()
    var link: WifiLink? = null
    var lastScan = 0L
    var note: String? = null
}

/** Pi-hole lab mode settings (off by default; never ships with a password). */
object LabSettings {
    fun enabled(ctx: Context) = Store(ctx).bool("lab")
    fun url(ctx: Context) = Store(ctx).str("pihole_url", "http://192.168.1.250") ?: ""
    fun password(ctx: Context) = Store(ctx).str("pihole_password", "") ?: ""

    fun fetcher(ctx: Context, link: WifiLink): (() -> List<Pihole.Dev>)? {
        if (!enabled(ctx) || url(ctx).isBlank()) return null
        val url = url(ctx)
        val pw = password(ctx)
        return { Pihole(link, url, pw).devices() }
    }
}

class MainActivity : Activity() {
    private lateinit var scr: Screen
    private lateinit var keeper: WifiKeeper
    private val store by lazy { Store(this) }
    private var scanning = false
    private var status = "Tap Scan to find devices on your network."
    private var cancel = AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keeper = WifiKeeper(this)
        scr = Screen(this, ACCENT, "LanFinder")
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
        if (LanState.hosts.isEmpty() && !scanning) scan()
    }

    override fun onStop() {
        super.onStop()
        cancel.set(true)
        scanning = false
        keeper.release()
        LanState.link = null
    }

    private fun scan() {
        if (scanning) return
        scanning = true
        cancel = AtomicBoolean(false)
        val myCancel = cancel
        status = "Bringing up Wi-Fi…"
        render()
        keeper.acquire { link, err ->
            val self = link?.ip
            if (link == null || self == null) {
                scanning = false
                status = err ?: "Wi-Fi isn't connected."
                render()
                return@acquire
            }
            LanState.link = link
            val cfg = LanScanner.Config(
                self, link.prefix, link.gateway, link.dns4,
                // First sweep finds hosts (its times include ARP lookups); a second, warm pass gives real RTTs.
                pinger = { targets ->
                    Icmp.sweep(link, targets)?.let { first ->
                        val warm = if (first.isEmpty()) emptyMap() else Icmp.sweep(link, first.keys.toList(), 800, 1).orEmpty()
                        first + warm
                    }
                },
                pihole = LabSettings.fetcher(this, link),
            )
            Ui.bg {
                val scanner = LanScanner(link)
                val hosts = scanner.scan(cfg, myCancel) { msg -> Ui.ui { if (scanning) { status = msg; render() } } }
                if (myCancel.get()) return@bg
                markNew(hosts)
                Ui.ui {
                    scanning = false
                    LanState.hosts = hosts
                    LanState.lastScan = System.currentTimeMillis()
                    LanState.note = listOfNotNull(
                        if (!scanner.pingWorked) "Ping isn't available here; used port knocks only." else null,
                        scanner.piholeError?.let { "Pi-hole: $it" },
                    ).joinToString("\n").ifEmpty { null }
                    status = ""
                    render()
                    val newCount = hosts.count { it.isNew }
                    TileCache.put(this, "LanFinder", "${hosts.size}", "devices online" + if (newCount > 0) " · $newCount new" else "", if (newCount > 0) Ui.WARN else ACCENT)
                    Hooks.refresh(this)
                }
            }
        }
    }

    /** Flags devices never seen before. The very first scan only learns. */
    private fun markNew(hosts: List<Host>) {
        val seen = store.set("seen")
        val seeded = store.bool("seeded")
        for (h in hosts) h.isNew = seeded && h.key() !in seen && !h.isSelf
        store.put("seen", seen + hosts.map { it.key() })
        store.put("seeded", true)
    }

    private fun render() {
        scr.clear()
        val hosts = LanState.hosts
        val sub = if (LanState.lastScan > 0) "${hosts.size} devices · ${Ui.time(LanState.lastScan)}" else null
        scr.header(sub)
        if (status.isNotEmpty()) scr.text(status, 12f, if (scanning) ACCENT else Ui.DIM)
        LanState.note?.let { scr.text(it, 10.5f, Ui.WARN) }
        scr.buttons(
            (if (scanning) "Stop" else "Scan") to { if (scanning) { cancel.set(true); scanning = false; status = "Stopped."; render() } else scan() },
            "Settings" to { startActivity(Intent(this, SettingsActivity::class.java)) },
        )
        hosts.forEachIndexed { i, h ->
            val k = h.kind()
            val title = h.name() + if (h.isNew) "  • NEW" else ""
            val sub2 = listOfNotNull(h.addr, k.label, h.rttMs?.let { fmtMs(it) }).joinToString(" · ")
            scr.row(k.icon, title, sub2, if (h.isNew) ACCENT else Ui.FG) {
                startActivity(Intent(this, DeviceActivity::class.java).putExtra("index", i))
            }
        }
    }
}
