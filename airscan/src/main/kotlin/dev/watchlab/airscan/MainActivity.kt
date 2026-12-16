package dev.watchlab.airscan

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import dev.watchlab.netcore.Ap
import dev.watchlab.netcore.KnownAp
import dev.watchlab.netcore.Perms
import dev.watchlab.netcore.Screen
import dev.watchlab.netcore.Store
import dev.watchlab.netcore.TileCache
import dev.watchlab.netcore.TwinLevel
import dev.watchlab.netcore.Ui
import dev.watchlab.netcore.WifiKeeper
import dev.watchlab.netcore.WifiMath

const val ACCENT = 0xFF4DD0E1.toInt()

/** Shared between screens of this app (process lifetime). */
object AirState {
    var aps: List<Ap> = emptyList()
    var selected: Ap? = null
}

/** Networks you've connected to, remembered for the fake access point check. */
object Known {
    private const val PREFIX = "known:"

    fun load(store: Store): Map<String, Set<KnownAp>> = store.keys(PREFIX).associate { k ->
        k.removePrefix(PREFIX) to store.set(k).mapNotNull {
            val parts = it.split('|')
            if (parts.size == 2) KnownAp(parts[0], parts[1].toIntOrNull() ?: 0) else null
        }.toSet()
    }

    fun add(store: Store, ssid: String, bssid: String, rank: Int) {
        val k = PREFIX + ssid
        val cur = store.set(k)
        val entry = "${bssid.lowercase()}|$rank"
        if (entry !in cur) store.put(k, cur + entry)
    }
}

class MainActivity : Activity() {
    private lateinit var scr: Screen
    private lateinit var wm: WifiManager
    private lateinit var keeper: WifiKeeper
    private val store by lazy { Store(this) }
    private var throttled = false
    private var scanning = false
    private var lastScan = 0L
    private var registered = false
    private var askedPermissions = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            scanning = false
            throttled = !i.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)
            if (!throttled) lastScan = System.currentTimeMillis()
            render()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        wm = applicationContext.getSystemService(WifiManager::class.java)
        keeper = WifiKeeper(this)
        scr = Screen(this, ACCENT, "AirScan")
    }

    override fun onResume() {
        super.onResume()
        val missing = Perms.missing(this, Perms.wifiScan())
        if (missing.isNotEmpty()) {
            render()
            if (!askedPermissions) {
                askedPermissions = true
                requestPermissions(missing.toTypedArray(), 1)
            }
        } else start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (Perms.missing(this, Perms.wifiScan()).isEmpty()) start() else render()
    }

    private fun start() {
        if (!registered) {
            val f = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(receiver, f)
            registered = true
        }
        // Bring the Wi-Fi radio up (Wear OS often has it off while paired over Bluetooth).
        keeper.acquire { _, _ -> render() }
        // Android allows only 4 scans per 2 minutes: coming back from a detail screen shouldn't use one.
        if (System.currentTimeMillis() - lastScan > 30_000) scan() else render()
    }

    override fun onPause() {
        super.onPause()
        if (registered) { unregisterReceiver(receiver); registered = false }
        keeper.release()
    }

    @Suppress("DEPRECATION")
    private fun scan() {
        scanning = wm.startScan()
        if (!scanning) throttled = true
        render()
    }

    @Suppress("DEPRECATION")
    private fun results(): List<Ap> = runCatching { wm.scanResults }.getOrDefault(emptyList()).map { it.toAp() }.sortedByDescending { it.rssi }

    /** Remember the access point we're connected to, so look-alikes can be spotted. */
    @Suppress("DEPRECATION")
    private fun learnConnected(aps: List<Ap>) {
        val info = wm.connectionInfo ?: return
        val bssid = info.bssid ?: return
        if (bssid == "02:00:00:00:00:00") return
        val ap = aps.firstOrNull { it.bssid.equals(bssid, true) } ?: return
        if (ap.ssid.isNotEmpty()) Known.add(store, ap.ssid, ap.bssid, ap.sec.rank)
    }

    private fun render() {
        scr.clear()
        scr.header()
        if (Perms.missing(this, Perms.wifiScan()).isNotEmpty()) {
            scr.text("AirScan needs the location permission: Android only shows Wi-Fi networks to apps that have it.", 12f, Ui.WARN)
            scr.button("Grant permission") { requestPermissions(Perms.wifiScan(), 1) }
            return
        }
        if (!Perms.locationOn(this)) scr.text("Location is off, so Android hides scan results. Turn it on in Settings.", 12f, Ui.WARN)
        if (!wm.isWifiEnabled) scr.text("Wi-Fi is off. Turn it on to scan.", 12f, Ui.WARN)

        val aps = results()
        AirState.aps = aps
        learnConnected(aps)
        val known = Known.load(store)
        val status = buildString {
            append("${aps.size} networks")
            if (lastScan > 0) append(" · ${Ui.time(lastScan)}")
            if (scanning) append(" · scanning…")
        }
        scr.text(status, 11f, Ui.DIM)
        if (throttled && !scanning) scr.text("Android limits scans to 4 every 2 minutes; showing the last results.", 10.5f, Ui.DIM)

        scr.buttons("Rescan" to { scan() }, "Channels" to { startActivity(Intent(this, ChannelsActivity::class.java)) })

        val twins = aps.map { it to WifiMath.twinCheck(it, known) }.filter { it.second.first >= TwinLevel.WARN }
        for ((ap, t) in twins) {
            val color = if (t.first == TwinLevel.ALERT) Ui.BAD else Ui.WARN
            scr.row("⚠", "Look-alike: ${ap.label}", t.second, color) { open(ap) }
        }

        for (ap in aps) {
            val twin = WifiMath.twinCheck(ap, known).first
            val warn = WifiMath.warnings(ap.caps).isNotEmpty()
            val color = when {
                twin == TwinLevel.ALERT -> Ui.BAD
                warn || twin == TwinLevel.WARN -> Ui.WARN
                else -> Ui.FG
            }
            val mine = known[ap.ssid]?.any { it.bssid.equals(ap.bssid, true) } == true
            scr.row(
                WifiMath.signalBars(ap.rssi),
                ap.label + if (mine) "  ✓" else "",
                "ch ${ap.channel} · ${ap.band.label} · ${ap.sec.label} · ${ap.rssi} dBm",
                color,
            ) { open(ap) }
        }

        if (aps.isNotEmpty()) {
            val warnCount = aps.count { WifiMath.warnings(it.caps).isNotEmpty() } + twins.size
            TileCache.put(
                this, "AirScan", "${aps.size}",
                "best ch ${WifiMath.bestChannel24(aps)} / ${WifiMath.bestChannel5(aps)}" + if (warnCount > 0) " · ⚠ $warnCount" else "",
                if (twins.isNotEmpty()) Ui.BAD else ACCENT,
            )
            Hooks.refresh(this)
        }
    }

    private fun open(ap: Ap) {
        AirState.selected = ap
        startActivity(Intent(this, DetailActivity::class.java))
    }
}

@Suppress("DEPRECATION")
fun ScanResult.toAp(): Ap {
    val width = when (channelWidth) {
        ScanResult.CHANNEL_WIDTH_40MHZ -> 40
        ScanResult.CHANNEL_WIDTH_80MHZ -> 80
        ScanResult.CHANNEL_WIDTH_160MHZ, ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ -> 160
        5 -> 320
        else -> 20
    }
    val std = when (wifiStandard) {
        ScanResult.WIFI_STANDARD_LEGACY -> "802.11a/b/g"
        ScanResult.WIFI_STANDARD_11N -> "Wi-Fi 4"
        ScanResult.WIFI_STANDARD_11AC -> "Wi-Fi 5"
        ScanResult.WIFI_STANDARD_11AX -> "Wi-Fi 6"
        ScanResult.WIFI_STANDARD_11AD -> "802.11ad"
        8 -> "Wi-Fi 7"
        else -> ""
    }
    val ageSec = (SystemClock.elapsedRealtime() * 1000 - timestamp) / 1_000_000
    return Ap(SSID ?: "", BSSID ?: "", level, frequency, capabilities ?: "", width, std, is80211mcResponder, ageSec.coerceAtLeast(0))
}

