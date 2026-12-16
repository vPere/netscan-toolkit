package dev.watchlab.netcore

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

enum class Level { GOOD, INFO, WARN, BAD }

class Check(val name: String, val level: Level, val detail: String)

/** Quick network health checks: gateway, DNS / Pi-hole, internet, DNS bypass. */
class Health(
    private val net: NetBinder,
    /** Optional ICMP pinger (Android); falls back to TCP connect times. */
    private val pinger: ((InetAddress, Int) -> List<Double?>?)? = null,
) {
    fun run(gateway: InetAddress?, dns: InetAddress?, onCheck: (Check) -> Unit = {}): List<Check> {
        val out = mutableListOf<Check>()
        fun add(c: Check) { out += c; onCheck(c) }

        // 1. Gateway latency
        if (gateway == null) add(Check("Router", Level.BAD, "No gateway on this network"))
        else {
            val s = latency(gateway, listOf(80, 53, 443))
            val lvl = when {
                s.avg == null -> Level.BAD
                s.avg < 20 && s.lossPct == 0.0 -> Level.GOOD
                s.avg < 100 && s.lossPct <= 25 -> Level.WARN
                else -> Level.BAD
            }
            add(Check("Router ${gateway.hostAddress}", lvl, s.describe()))
        }

        // 2. DNS answers
        val dc = DnsClient(net)
        if (dns == null) add(Check("DNS", Level.BAD, "No DNS server on this network"))
        else {
            // Up to 3 tries: a single lost UDP packet on weak Wi-Fi shouldn't read as "DNS is down".
            val a = (1..3).firstNotNullOfOrNull { runCatching { dc.query(dns, "example.com", Dns.A, 2000) }.getOrNull() }
            val lvl = when {
                a == null || a.addresses.isEmpty() -> Level.BAD
                a.ms < 150 -> Level.GOOD
                else -> Level.WARN
            }
            add(Check("DNS ${dns.hostAddress}", lvl, if (a == null) "No answer" else "example.com in ${fmtMs(a.ms)}"))

            // 3. Ad blocking (Pi-hole)
            val blocked = DnsClient.BLOCK_TEST.count { d ->
                (1..2).firstNotNullOfOrNull { runCatching { dc.query(dns, d, Dns.A, 1500) }.getOrNull() }?.let { DnsClient.isBlocked(it) } == true
            }
            add(
                if (blocked > 0) Check("Ad blocking", Level.GOOD, "Pi-hole is blocking ($blocked/${DnsClient.BLOCK_TEST.size} test domains)")
                else Check("Ad blocking", Level.INFO, "Not blocking: this DNS server isn't filtering ads")
            )
        }

        // 4. Internet
        val cf = InetAddress.getByName("1.1.1.1")
        val inet = Stats.of(TcpProbe.rtt(net, cf, 443, 5, 1500))
        add(
            Check(
                "Internet", when {
                    inet.avg == null -> Level.BAD
                    inet.avg < 60 && inet.lossPct == 0.0 -> Level.GOOD
                    inet.avg < 200 -> Level.WARN
                    else -> Level.BAD
                }, if (inet.avg == null) "1.1.1.1 doesn't answer" else "1.1.1.1 · ${inet.describe()}"
            )
        )

        // 5. Can devices skip Pi-hole?
        val direct = runCatching { dc.query(cf, "example.com", Dns.A, 1500) }.getOrNull()
        add(
            if (direct != null) Check("DNS bypass", Level.INFO, "Devices can skip Pi-hole by using 1.1.1.1 directly")
            else Check("DNS bypass", Level.GOOD, "Direct DNS to the internet is blocked")
        )
        return out
    }

    fun latency(ip: InetAddress, ports: List<Int>, count: Int = 8): Stats {
        pinger?.invoke(ip, count)?.let { s -> if (s.any { it != null }) return Stats.of(s) }
        val port = TcpProbe.answeringPort(net, ip, ports) ?: return Stats.of(List(count) { null })
        return Stats.of(TcpProbe.rtt(net, ip, port, count))
    }

    companion object {
        fun overall(checks: List<Check>): Level = when {
            checks.any { it.level == Level.BAD } -> Level.BAD
            checks.any { it.level == Level.WARN } -> Level.WARN
            else -> Level.GOOD
        }
    }
}

/** Pi-hole v6 REST API: the devices it has seen (MAC, vendor, hostname). */
class Pihole(private val net: NetBinder, baseUrl: String, private val password: String) {
    data class Dev(val mac: String, val vendor: String?, val ip: String, val name: String?, val lastSeenSec: Long)

    private val base = baseUrl.trim().trimEnd('/').removeSuffix("/admin").let {
        if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it"
    }

    fun devices(): List<Dev> {
        val sid = if (password.isNotEmpty()) login() else null
        try {
            val netJson = request("GET", "/api/network/devices?max_devices=200&max_addresses=4", sid, null)
            val leases = runCatching { request("GET", "/api/dhcp/leases", sid, null) }.getOrNull()
            return merge(parseNetwork(netJson), leases?.let { parseLeases(it) } ?: emptyList())
        } finally {
            if (sid != null) runCatching { request("DELETE", "/api/auth", sid, null) }
        }
    }

    private fun login(): String {
        val r = request("POST", "/api/auth", null, JSONObject().put("password", password).toString())
        return parseSid(r) ?: throw IOException("Pi-hole login failed: check the app password")
    }

    private fun request(method: String, path: String, sid: String?, body: String?): String {
        val c = net.open(URL(base + path)) as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 3000
        c.readTimeout = 5000
        c.setRequestProperty("Accept", "application/json")
        if (sid != null) c.setRequestProperty("X-FTL-SID", sid)
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else c.errorStream
        val text = stream?.use { readCapped(it, 2_000_000, 8000) } ?: ""
        if (code == 401) throw IOException("Pi-hole refused access (401): set an app password in LanFinder settings")
        if (code !in 200..299) throw IOException("Pi-hole HTTP $code")
        return text
    }

    companion object {
        private fun JSONObject.str(k: String): String? = if (!has(k) || isNull(k)) null else optString(k).ifBlank { null }

        fun parseSid(json: String): String? = runCatching {
            val s = JSONObject(json).getJSONObject("session")
            if (s.optBoolean("valid")) s.str("sid") else null
        }.getOrNull()

        fun parseNetwork(json: String): List<Dev> {
            val out = mutableListOf<Dev>()
            val arr = JSONObject(json).optJSONArray("devices") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val d = arr.getJSONObject(i)
                val mac = d.str("hwaddr") ?: continue
                if (!mac.contains(':')) continue
                val ips = d.optJSONArray("ips") ?: JSONArray()
                for (j in 0 until ips.length()) {
                    val ip = ips.getJSONObject(j)
                    val addr = ip.str("ip") ?: continue
                    if (addr.contains(':')) continue
                    out += Dev(mac.lowercase(), d.str("macVendor"), addr, ip.str("name"), ip.optLong("lastSeen", d.optLong("lastQuery", 0)))
                }
            }
            return out
        }

        fun parseLeases(json: String): List<Dev> {
            val out = mutableListOf<Dev>()
            val arr = JSONObject(json).optJSONArray("leases") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val l = arr.getJSONObject(i)
                val ip = l.str("ip") ?: continue
                val mac = l.str("hwaddr") ?: continue
                out += Dev(mac.lowercase(), null, ip, l.str("name")?.takeIf { it != "*" }, 0)
            }
            return out
        }

        fun merge(network: List<Dev>, leases: List<Dev>): List<Dev> {
            val byIp = LinkedHashMap<String, Dev>()
            for (d in network) {
                val old = byIp[d.ip]
                if (old == null || d.lastSeenSec > old.lastSeenSec) byIp[d.ip] = d
            }
            for (l in leases) {
                val old = byIp[l.ip]
                byIp[l.ip] = if (old == null) l else old.copy(name = old.name ?: l.name)
            }
            return byIp.values.toList()
        }
    }
}
