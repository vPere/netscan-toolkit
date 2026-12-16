package dev.watchlab.lanfinder

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import dev.watchlab.netcore.Mdns
import dev.watchlab.netcore.NetBinder
import dev.watchlab.netcore.Ports
import dev.watchlab.netcore.Screen
import dev.watchlab.netcore.Subnet
import dev.watchlab.netcore.Ui
import dev.watchlab.netcore.WifiKeeper
import dev.watchlab.netcore.Wol
import dev.watchlab.netcore.fmtMs
import java.net.InetAddress

class DeviceActivity : Activity() {
    // Own Wi-Fi binding: the list screen releases its own when this one covers it.
    private lateinit var keeper: WifiKeeper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keeper = WifiKeeper(this)
        keeper.acquire { _, _ -> }
        val h = LanState.hosts.getOrNull(intent.getIntExtra("index", -1)) ?: return finish()
        val k = h.kind()
        val scr = Screen(this, ACCENT, h.name())
        scr.text(k.icon, 26f)
        scr.header(k.label + if (h.isNew) " · new on your network" else "")

        scr.row(null, h.addr, "IP address" + (h.rttMs?.let { " · ${fmtMs(it)}" } ?: ""))
        h.mac?.let { scr.row(null, it, "MAC address" + (h.vendor?.let { v -> " · $v" } ?: "")) }
        val roles = listOfNotNull(
            if (h.isGateway) "router" else null, if (h.isDns) "DNS server" else null, if (h.isSelf) "this device" else null,
        )
        if (roles.isNotEmpty()) scr.row(null, roles.joinToString(", "), "Role")
        scr.row(null, h.seenBy.joinToString(", "), "Found by")

        val names = listOfNotNull(
            h.rdns?.let { "DNS: $it" },
            h.mdns?.hostname?.let { "mDNS: $it" },
            h.netbios?.computer?.let { "NetBIOS: $it" + (h.netbios?.workgroup?.let { w -> " ($w)" } ?: "") },
            h.piholeName?.let { "Pi-hole: $it" },
            h.upnp?.let { u -> listOfNotNull(u.friendlyName, u.manufacturer, u.model).joinToString(" · ").ifEmpty { null }?.let { "UPnP: $it" } },
            h.mdns?.model()?.let { "Model: $it" },
        )
        if (names.isNotEmpty()) {
            scr.space(); scr.text("Names", 12f, Ui.DIM)
            names.forEach { scr.row(null, it) }
        }

        val services = h.mdns?.services?.values.orEmpty()
        if (services.isNotEmpty()) {
            scr.space(); scr.text("Services", 12f, Ui.DIM)
            services.forEach { s ->
                scr.row(null, Mdns.niceType(s.type), listOfNotNull(s.instance.ifBlank { null }, if (s.port > 0) "port ${s.port}" else null).joinToString(" · "))
            }
        }

        if (h.openPorts.isNotEmpty()) {
            scr.space(); scr.text("Open ports (quick check)", 12f, Ui.DIM)
            scr.text(h.openPorts.joinToString(", ") { p -> Ports.name(p).ifEmpty { null }?.let { "$p $it" } ?: "$p" }, 12f)
        }

        scr.space()
        scr.button("Port scan") {
            try {
                startActivity(
                    Intent().setClassName("dev.watchlab.portprobe", "dev.watchlab.portprobe.ScanActivity")
                        .putExtra("host", h.addr).putExtra("label", h.name())
                )
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, "Install PortProbe to scan ports", Toast.LENGTH_LONG).show()
            }
        }
        val mac = h.mac
        if (mac != null && !h.isSelf) scr.button("Wake (Wake-on-LAN)") {
            val link = keeper.link
            val net: NetBinder = link ?: NetBinder.DIRECT
            val bcast: InetAddress = link?.broadcast ?: Subnet.broadcast(h.ip, 24)
            Ui.bg {
                val ok = runCatching { Wol.send(net, mac, bcast) }.isSuccess
                Ui.ui { Toast.makeText(this, if (ok) "Magic packet sent to $mac" else "Couldn't send the packet", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        keeper.release()
    }
}
