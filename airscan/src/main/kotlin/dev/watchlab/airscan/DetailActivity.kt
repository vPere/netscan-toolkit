package dev.watchlab.airscan

import android.app.Activity
import android.os.Bundle
import dev.watchlab.netcore.Screen
import dev.watchlab.netcore.Store
import dev.watchlab.netcore.TwinLevel
import dev.watchlab.netcore.Ui
import dev.watchlab.netcore.WifiMath

class DetailActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ap = AirState.selected ?: return finish()
        val store = Store(this)
        val scr = Screen(this, ACCENT, ap.label)
        scr.header()
        scr.text("${ap.rssi} dBm", 26f, ACCENT, bold = true)
        scr.text(WifiMath.quality(ap.rssi), 12f, Ui.DIM)
        scr.space()
        val lines = listOf(
            "BSSID" to ap.bssid,
            "Band" to "${ap.band.label} · channel ${ap.channel}",
            "Frequency" to "${ap.freq} MHz · ${ap.widthMhz} MHz wide",
            "Standard" to ap.standard.ifEmpty { "unknown" },
            "Security" to ap.sec.label,
            "WPS" to if (WifiMath.hasWps(ap.caps)) "on" else "off",
            "Distance ranging" to if (ap.rttResponder) "supported (802.11mc)" else "not supported",
            "Seen" to "${ap.ageSec}s ago",
        )
        for ((k, v) in lines) scr.row(null, v, k)
        scr.text(ap.caps, 10f, Ui.DIM)

        val warnings = WifiMath.warnings(ap.caps)
        for (w in warnings) scr.row("⚠", w, null, Ui.WARN)

        val (level, msg) = WifiMath.twinCheck(ap, Known.load(store))
        if (level != TwinLevel.NONE) {
            scr.row("⚠", msg, null, if (level == TwinLevel.ALERT) Ui.BAD else if (level == TwinLevel.WARN) Ui.WARN else Ui.FG)
            scr.button("Trust this access point") {
                Known.add(store, ap.ssid, ap.bssid, ap.sec.rank)
                finish()
            }
        }
    }
}
