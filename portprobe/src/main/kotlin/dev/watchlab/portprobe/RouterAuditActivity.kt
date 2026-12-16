package dev.watchlab.portprobe

import android.app.Activity
import android.os.Bundle
import dev.watchlab.netcore.Level
import dev.watchlab.netcore.PortState
import dev.watchlab.netcore.Ports
import dev.watchlab.netcore.Screen
import dev.watchlab.netcore.TcpProbe
import dev.watchlab.netcore.Ui
import dev.watchlab.netcore.UpnpIgd
import dev.watchlab.netcore.WifiKeeper

/** What the router exposes: UPnP port forwards (opened by devices themselves) and admin services. */
class RouterAuditActivity : Activity() {
    private lateinit var scr: Screen
    private lateinit var keeper: WifiKeeper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keeper = WifiKeeper(this)
        scr = Screen(this, ACCENT, "Router audit")
        scr.header()
        val status = scr.text("Bringing up Wi-Fi…", 12f, ACCENT)
        keeper.acquire { link, err ->
            val gw = link?.gateway
            if (link == null || gw == null) { status.text = err ?: "No router found"; return@acquire }
            status.text = "Asking ${gw.hostAddress}…"
            Ui.bg {
                val report = UpnpIgd(link).audit(gw)
                val admin = listOf(21, 22, 23, 53, 80, 443, 7547, 8080, 8443)
                    .filter { TcpProbe.probe(link, gw, it, 800).first == PortState.OPEN }
                Ui.ui {
                    if (isDestroyed) return@ui
                    status.text = listOfNotNull(report.friendly ?: report.model, gw.hostAddress).joinToString(" · ")
                    show(report, admin)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        keeper.release()
    }

    private fun show(r: UpnpIgd.Report, admin: List<Int>) {
        fun finding(level: Level, title: String, detail: String? = null) =
            scr.row(if (level == Level.GOOD) "✓" else if (level == Level.INFO) "ℹ" else "⚠", title, detail, Ui.color(level))

        scr.space(); scr.text("Port forwarding (UPnP)", 12f, Ui.DIM)
        if (!r.upnpOn) finding(Level.GOOD, "UPnP port forwarding is off", r.error)
        else {
            finding(Level.WARN, "UPnP port forwarding is ON", "Any device on your network can open ports to the internet without asking.")
            r.externalIp?.let { finding(Level.INFO, "Public IP $it") }
            if (r.mappings.isEmpty()) finding(Level.GOOD, "No ports are forwarded right now")
            for (m in r.mappings) {
                val risky = m.extPort in ScanActivity.RISKY || m.intPort in ScanActivity.RISKY
                val lvl = if (!m.enabled) Level.INFO else if (risky) Level.BAD else Level.WARN
                val name = Ports.name(m.intPort).ifEmpty { null }
                finding(
                    lvl,
                    "${m.proto} ${m.extPort} → ${m.client}:${m.intPort}",
                    listOfNotNull(name, m.desc.ifBlank { null }, if (!m.enabled) "disabled" else "open to the internet").joinToString(" · "),
                )
            }
        }

        scr.space(); scr.text("Services on the router (from inside)", 12f, Ui.DIM)
        if (admin.isEmpty()) finding(Level.GOOD, "No admin services answered")
        for (p in admin) when (p) {
            23 -> finding(Level.BAD, "Telnet (23) is open", "Unencrypted admin login. Turn it off.")
            21 -> finding(Level.WARN, "FTP (21) is open", "Unencrypted file access.")
            7547 -> finding(Level.INFO, "TR-069 (7547) is open", "Your ISP's remote management channel.")
            80, 8080 -> finding(Level.INFO, "Web admin on port $p", "Prefer the HTTPS page if there is one.")
            else -> finding(Level.INFO, "Port $p (${Ports.name(p)}) is open")
        }
    }
}
