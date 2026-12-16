package dev.watchlab.lanfinder

import android.app.Activity
import android.os.Bundle
import android.widget.TextView
import dev.watchlab.netcore.NetBinder
import dev.watchlab.netcore.Pihole
import dev.watchlab.netcore.Screen
import dev.watchlab.netcore.Store
import dev.watchlab.netcore.Ui
import dev.watchlab.netcore.WifiKeeper

/**
 * Pi-hole lab mode. Typing a password on a watch is painful, so this screen also accepts extras:
 *   adb shell am start -n dev.watchlab.lanfinder/.SettingsActivity --es lab on --es url http://192.168.1.250 --es password <app-password>
 */
class SettingsActivity : Activity() {
    private lateinit var keeper: WifiKeeper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keeper = WifiKeeper(this)
        keeper.acquire { _, _ -> }
        val store = Store(this)
        var fromAdb = false
        intent.getStringExtra("lab")?.let { store.put("lab", it == "on" || it == "true" || it == "1"); fromAdb = true }
        intent.getStringExtra("url")?.let {
            // A new address without a password in the same intent drops the saved password, so another
            // app can't redirect the stored password to a server of its choosing.
            if (it != LabSettings.url(this) && intent.getStringExtra("password") == null) store.put("pihole_password", "")
            store.put("pihole_url", it); fromAdb = true
        }
        intent.getStringExtra("password")?.let { store.put("pihole_password", it); fromAdb = true }

        val scr = Screen(this, ACCENT, "Settings")
        scr.header()
        if (fromAdb) scr.text("Saved settings sent over adb.", 11f, Ui.GOOD)
        scr.text(
            "Pi-hole lab mode adds MAC addresses, makers and hostnames from your Pi-hole to the scan. " +
                "Use a Pi-hole app password (Settings → Web interface / API → Configure app password).",
            11f, Ui.DIM,
        )
        lateinit var toggle: TextView
        fun label() = "Lab mode: " + if (store.bool("lab")) "ON" else "OFF"
        toggle = scr.button(label()) {
            store.put("lab", !store.bool("lab"))
            toggle.text = label()
        }
        scr.text("Pi-hole address", 11f, Ui.DIM)
        val url = scr.edit("http://192.168.1.250", LabSettings.url(this))
        scr.text("App password", 11f, Ui.DIM)
        val pw = scr.edit("app password", LabSettings.password(this), password = true)
        val result = scr.text("", 11f, Ui.DIM)
        scr.buttons(
            "Save" to {
                store.put("pihole_url", url.text.toString().trim())
                store.put("pihole_password", pw.text.toString())
                result.setTextColor(Ui.GOOD); result.text = "Saved."
            },
            "Test" to {
                store.put("pihole_url", url.text.toString().trim())
                store.put("pihole_password", pw.text.toString())
                result.setTextColor(Ui.DIM); result.text = "Asking Pi-hole…"
                val net = keeper.link ?: NetBinder.DIRECT
                val u = url.text.toString().trim()
                val p = pw.text.toString()
                Ui.bg {
                    val r = runCatching { Pihole(net, u, p).devices() }
                    Ui.ui {
                        r.onSuccess { result.setTextColor(Ui.GOOD); result.text = "OK: Pi-hole knows ${it.size} addresses." }
                            .onFailure { result.setTextColor(Ui.BAD); result.text = it.message ?: "Failed" }
                    }
                }
            },
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        keeper.release()
    }
}
