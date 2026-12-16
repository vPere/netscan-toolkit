package dev.watchlab.portprobe

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import dev.watchlab.netcore.Screen
import dev.watchlab.netcore.Store
import dev.watchlab.netcore.Ui
import dev.watchlab.netcore.WifiKeeper

const val ACCENT = 0xFFBA68C8.toInt()

object Recent {
    fun list(ctx: Context): List<String> = Store(ctx).str("recent", "")!!.split('\n').filter { it.isNotBlank() }
    fun add(ctx: Context, host: String) {
        val l = (listOf(host) + list(ctx).filter { it != host }).take(6)
        Store(ctx).put("recent", l.joinToString("\n"))
    }
}

class MainActivity : Activity() {
    private lateinit var scr: Screen
    private lateinit var keeper: WifiKeeper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keeper = WifiKeeper(this)
        scr = Screen(this, ACCENT, "PortProbe")
    }

    override fun onResume() {
        super.onResume()
        render(null, "Bringing up Wi-Fi…")
        keeper.acquire { link, err ->
            render(listOfNotNull(link?.gateway?.hostAddress?.let { it to "Router" }, link?.dns4?.hostAddress?.let { it to "DNS server" }), err)
        }
    }

    override fun onPause() {
        super.onPause()
        keeper.release()
    }

    private fun scan(host: String, label: String?) {
        startActivity(Intent(this, ScanActivity::class.java).putExtra("host", host).putExtra("label", label))
    }

    private fun render(targets: List<Pair<String, String>>?, note: String?) {
        scr.clear()
        scr.header("Scan the ports of one device")
        note?.let { scr.text(it, 11f, Ui.DIM) }
        scr.button("Router audit") { startActivity(Intent(this, RouterAuditActivity::class.java)) }
        targets?.distinctBy { it.first }?.forEach { (ip, label) -> scr.row("🎯", ip, label) { scan(ip, label) } }
        Recent.list(this).forEach { h -> scr.row("🕘", h, "Recent") { scan(h, null) } }
        scr.space()
        scr.text("Other address", 11f, Ui.DIM)
        val e = scr.edit("192.168.1.x or hostname", null)
        scr.button("Scan this address") {
            val h = e.text.toString().trim()
            if (h.isNotEmpty()) scan(h, null)
        }
        scr.text("Tip: LanFinder opens devices here directly.", 10.5f, Ui.DIM)
    }
}
