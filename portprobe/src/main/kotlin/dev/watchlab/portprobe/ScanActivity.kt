package dev.watchlab.portprobe

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import dev.watchlab.netcore.PortResult
import dev.watchlab.netcore.PortScanner
import dev.watchlab.netcore.Ports
import dev.watchlab.netcore.Screen
import dev.watchlab.netcore.Ui
import dev.watchlab.netcore.WifiKeeper
import dev.watchlab.netcore.WifiLink
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean

/** Scans one host. Exported: LanFinder opens it with extras "host" and "label". */
class ScanActivity : Activity() {
    private lateinit var scr: Screen
    private lateinit var keeper: WifiKeeper
    private lateinit var status: TextView
    private var link: WifiLink? = null
    private var cancel = AtomicBoolean(false)
    private var running = false
    private var host = ""
    private var label: String? = null
    private var found = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        host = intent.getStringExtra("host")?.trim().orEmpty()
        label = intent.getStringExtra("label")
        if (host.isEmpty()) return finish()
        keeper = WifiKeeper(this)
        scr = Screen(this, ACCENT, label ?: host)
        scr.header(if (label != null) host else null)
        scr.buttons(
            "Quick" to { start(Ports.QUICK, "quick") },
            "Full" to { start(Ports.EXTENDED, "full") },
        )
        scr.text("Quick: ${Ports.QUICK.size} common ports · Full: ${Ports.EXTENDED.size} ports", 10.5f, Ui.DIM)
        status = scr.text("Bringing up Wi-Fi…", 12f, ACCENT)
        keeper.acquire { l, err ->
            link = l
            status.text = if (l == null) (err ?: "No Wi-Fi") else "Pick a scan."
            if (l != null) start(Ports.QUICK, "quick")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cancel.set(true)
        if (::keeper.isInitialized) keeper.release()
    }

    private fun start(ports: List<Int>, name: String) {
        val l = link ?: return
        if (running) { cancel.set(true); running = false; status.text = "Stopped."; return }
        running = true
        cancel = AtomicBoolean(false)
        val myCancel = cancel
        found = 0
        // Clear previous results (everything after the status line).
        val keep = scr.col.indexOfChild(status) + 1
        while (scr.col.childCount > keep) scr.col.removeViewAt(keep)
        status.text = "Resolving $host…"
        Recent.add(this, host)
        Ui.bg {
            val ip = runCatching { l.network.getByName(host) }.getOrElse { runCatching { InetAddress.getByName(host) }.getOrNull() }
            if (ip == null) {
                Ui.ui { running = false; status.text = "Can't find $host" }
                return@bg
            }
            val t0 = System.currentTimeMillis()
            val open = PortScanner.scan(
                l, ip, ports, threads = 32, timeoutMs = 700, cancel = myCancel,
                onProgress = { done, total -> if (done % 10 == 0 || done == total) Ui.ui { if (running) status.text = "$name scan: $done/$total · $found open" } },
                onOpen = { r -> Ui.ui { found++; addRow(r) } },
            )
            Ui.ui {
                if (myCancel.get()) return@ui
                running = false
                val secs = (System.currentTimeMillis() - t0) / 1000.0
                status.text = "${open.size} open of ${ports.size} · %.1fs".format(secs)
                if (open.isEmpty()) scr.text("No open ports. The device may have a firewall.", 11f, Ui.DIM)
            }
        }
    }

    private fun addRow(r: PortResult) {
        val risky = r.port in RISKY
        scr.row(
            if (risky) "⚠" else "●",
            "${r.port}" + (r.service.ifEmpty { null }?.let { " · $it" } ?: ""),
            r.banner ?: "open",
            if (risky) Ui.WARN else Ui.FG,
        )
    }

    companion object {
        /** Services that shouldn't normally be reachable unencrypted on a home network. */
        val RISKY = setOf(21, 23, 135, 139, 445, 1433, 2375, 3306, 3389, 5555, 5900, 6379, 7547, 9200, 11211, 27017)
    }
}
