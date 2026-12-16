package dev.watchlab.netcore

import kotlin.math.abs

/** One access point from a Wi-Fi scan, platform-independent so the logic is unit-testable. */
data class Ap(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val freq: Int,
    val caps: String,
    val widthMhz: Int = 20,
    val standard: String = "",
    val rttResponder: Boolean = false,
    val ageSec: Long = 0,
) {
    val channel: Int get() = WifiMath.channel(freq)
    val band: Band get() = WifiMath.band(freq)
    val sec: Sec get() = WifiMath.security(caps)
    val label: String get() = ssid.ifEmpty { "‹hidden›" }
}

enum class Band(val label: String) { G24("2.4 GHz"), G5("5 GHz"), G6("6 GHz"), G60("60 GHz"), UNKNOWN("?") }

enum class Sec(val label: String, val rank: Int) {
    OPEN("Open", 0), WEP("WEP", 1), WPA("WPA", 2), OWE("OWE", 2),
    WPA2("WPA2", 3), WPA23("WPA2/3", 3), WPA3("WPA3", 4), ENT("802.1X", 4)
}

enum class TwinLevel { NONE, INFO, WARN, ALERT }

data class KnownAp(val bssid: String, val rank: Int)

object WifiMath {
    fun band(freq: Int): Band = when (freq) {
        in 2400..2500 -> Band.G24
        in 4900..5924 -> Band.G5
        in 5925..7125 -> Band.G6
        in 57000..71000 -> Band.G60
        else -> Band.UNKNOWN
    }

    fun channel(freq: Int): Int = when {
        freq == 2484 -> 14
        freq in 2412..2472 -> (freq - 2407) / 5
        freq in 4900..5924 -> (freq - 5000) / 5
        freq == 5935 -> 2
        freq in 5950..7125 -> (freq - 5950) / 5
        freq in 57000..71000 -> (freq - 56160) / 2160
        else -> 0
    }

    fun security(caps: String): Sec {
        val c = caps.uppercase()
        if ("EAP" in c) return Sec.ENT
        val sae = "SAE" in c
        val psk = "PSK" in c
        if (sae && psk) return Sec.WPA23
        if (sae) return Sec.WPA3
        if ("OWE" in c) return Sec.OWE
        if ("RSN" in c || "WPA2" in c) return Sec.WPA2
        if ("WPA" in c) return Sec.WPA
        if ("WEP" in c) return Sec.WEP
        return Sec.OPEN
    }

    fun hasWps(caps: String) = "[WPS]" in caps.uppercase()

    fun warnings(caps: String): List<String> {
        val out = mutableListOf<String>()
        when (security(caps)) {
            Sec.OPEN -> out += "Open: anyone nearby can read the traffic"
            Sec.WEP -> out += "WEP can be cracked in minutes"
            Sec.WPA -> out += "WPA1 is outdated"
            else -> {}
        }
        if ("TKIP" in caps.uppercase()) out += "Uses TKIP, a weak cipher"
        if (hasWps(caps)) out += "WPS is on: PIN attacks are possible"
        return out
    }

    /** Overlap-weighted crowding score for 2.4 GHz channels 1..13 (index = channel). */
    fun crowding24(aps: List<Ap>): DoubleArray {
        val score = DoubleArray(14)
        for (ap in aps) {
            if (ap.band != Band.G24) continue
            val w = ((ap.rssi + 100) / 60.0).coerceIn(0.1, 1.0)
            for (ch in 1..13) {
                val d = abs(ch - ap.channel)
                if (d <= 4) score[ch] += w * (1 - d / 5.0)
            }
        }
        return score
    }

    fun bestChannel24(aps: List<Ap>): Int {
        val s = crowding24(aps)
        return listOf(1, 6, 11).minByOrNull { s[it] } ?: 1
    }

    /** 20 MHz channels an AP occupies, given its primary channel and width. */
    fun covered5(ch: Int, width: Int): List<Int> {
        val base = when {
            ch >= 149 -> 149
            ch >= 100 -> 100
            else -> 36
        }
        val span = when {
            width >= 160 -> 8
            width >= 80 -> 4
            width >= 40 -> 2
            else -> 1
        }
        val start = base + ((ch - base) / (span * 4)) * span * 4
        return (0 until span).map { start + it * 4 }
    }

    fun crowding5(aps: List<Ap>): Map<Int, Double> {
        val score = HashMap<Int, Double>()
        for (ap in aps) {
            if (ap.band != Band.G5) continue
            val w = ((ap.rssi + 100) / 60.0).coerceIn(0.1, 1.0)
            for (c in covered5(ap.channel, ap.widthMhz)) score[c] = (score[c] ?: 0.0) + w
        }
        return score
    }

    /** Best non-DFS 5 GHz channel (36–48 are allowed indoors everywhere in the EU). */
    fun bestChannel5(aps: List<Ap>): Int {
        val s = crowding5(aps)
        return listOf(36, 40, 44, 48).minByOrNull { s[it] ?: 0.0 } ?: 36
    }

    private fun macBytes(bssid: String): IntArray? {
        val parts = bssid.split(':', '-')
        if (parts.size != 6) return null
        val v = parts.map { it.toIntOrNull(16) ?: return null }
        return v.toIntArray()
    }

    /** Vendor prefix with the "locally administered" bit cleared (routers set it on extra BSSIDs). */
    fun oui(bssid: String): String? {
        val b = macBytes(bssid) ?: return null
        return "%02x:%02x:%02x".format(b[0] and 0xFC, b[1], b[2])
    }

    /** Two BSSIDs probably belong to the same router: same vendor, or same middle bytes. */
    fun sameFamily(a: String, b: String): Boolean {
        val x = macBytes(a) ?: return false
        val y = macBytes(b) ?: return false
        if (oui(a) == oui(b)) return true
        return (1..4).all { x[it] == y[it] }
    }

    /**
     * Evil-twin check against networks you've connected to before.
     * ALERT: same name as a known network but weaker security.
     * WARN: same name, hardware from an unrelated maker.
     * INFO: same name, same maker, not seen before (likely the router's other band or a mesh node).
     */
    fun twinCheck(ap: Ap, known: Map<String, Set<KnownAp>>): Pair<TwinLevel, String> {
        if (ap.ssid.isEmpty()) return TwinLevel.NONE to ""
        val mine = known[ap.ssid].orEmpty()
        if (mine.isEmpty()) return TwinLevel.NONE to ""
        val bssid = ap.bssid.lowercase()
        if (mine.any { it.bssid.lowercase() == bssid }) return TwinLevel.NONE to ""
        val minRank = mine.minOf { it.rank }
        if (ap.sec.rank < minRank) return TwinLevel.ALERT to "Same name as your network, but weaker security (${ap.sec.label}). Possible fake access point."
        if (mine.none { sameFamily(it.bssid, bssid) }) return TwinLevel.WARN to "Same name as your network, but hardware from a different maker."
        return TwinLevel.INFO to "New access point from the same maker: probably your router's other band. Trust it to silence this."
    }

    fun signalBars(rssi: Int): String = when {
        rssi >= -55 -> "▂▄▆█"
        rssi >= -67 -> "▂▄▆_"
        rssi >= -78 -> "▂▄__"
        else -> "▂___"
    }

    fun quality(rssi: Int): String = when {
        rssi >= -55 -> "Excellent"
        rssi >= -67 -> "Good"
        rssi >= -75 -> "Fair"
        rssi >= -85 -> "Weak"
        else -> "Unusable"
    }
}
