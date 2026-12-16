package dev.watchlab.netcore

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL

/** mDNS / DNS-SD browser using legacy-unicast queries (replies come straight back to our port). */
class Mdns(private val net: NetBinder) {
    data class Service(val type: String, val instance: String, val port: Int = 0, val txt: Map<String, String> = emptyMap())

    class Device(val ip: InetAddress) {
        var hostname: String? = null
        val services = linkedMapOf<String, Service>()

        fun friendly(): String? {
            services.values.firstNotNullOfOrNull { it.txt["fn"] }?.let { return it }
            // Only service types whose instance name describes the device itself (not an app on it).
            val preferred = listOf("_googlecast", "_airplay", "_raop", "_ipp", "_printer", "_hap", "_sonos", "_companion-link", "_device-info", "_smb")
            for (p in preferred) {
                val s = services.values.firstOrNull { it.type.startsWith("$p.") } ?: continue
                return s.instance.substringAfter('@').ifBlank { null }
            }
            return null
        }

        fun model(): String? = services.values.firstNotNullOfOrNull { s ->
            s.txt["md"] ?: s.txt["model"] ?: s.txt["ty"] ?: s.txt["am"] ?: s.txt["product"]
        }

        fun types(): List<String> = services.values.map { it.type.removeSuffix(".local") }.distinct()
    }

    fun browse(timeoutMs: Int = 3500): Map<InetAddress, Device> {
        val devices = HashMap<InetAddress, Device>()
        val group = InetAddress.getByName("224.0.0.251")
        val asked = HashSet<String>()
        net.datagram().use { s ->
            s.soTimeout = 200
            fun ask(qs: List<Pair<String, Int>>) {
                qs.chunked(12).forEach { chunk ->
                    val q = Dns.query(0, chunk, recursion = false, unicastResponse = true)
                    runCatching { s.send(DatagramPacket(q, q.size, group, 5353)) }
                }
            }
            val initial = listOf(META) + COMMON_TYPES
            asked += initial
            ask(initial.map { it to Dns.PTR })
            val pending = mutableListOf<String>()
            val t0 = System.currentTimeMillis()
            var resent = false
            val buf = ByteArray(9000)
            while (System.currentTimeMillis() - t0 < timeoutMs) {
                if (!resent && System.currentTimeMillis() - t0 > timeoutMs / 3) {
                    resent = true
                    ask(asked.map { it to Dns.PTR })
                }
                if (pending.isNotEmpty()) {
                    ask(pending.map { it to Dns.PTR }); pending.clear()
                }
                val p = DatagramPacket(buf, buf.size)
                try {
                    s.receive(p)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val m = runCatching { Dns.parse(buf, p.length) }.getOrNull() ?: continue
                if (!m.isResponse) continue
                val dev = devices.getOrPut(p.address) { Device(p.address) }
                for (r in m.all) when (r.type) {
                    Dns.PTR -> {
                        val target = r.target ?: continue
                        if (r.name.equals(META, true)) {
                            if (asked.add(target)) pending += target
                        } else if (!r.name.endsWith("in-addr.arpa", true)) {
                            dev.services.getOrPut(target) { Service(r.name, label(target, r.name)) }
                        }
                    }
                    Dns.SRV -> {
                        val type = typeOf(r.name) ?: continue
                        val old = dev.services[r.name] ?: Service(type, label(r.name, type))
                        dev.services[r.name] = old.copy(port = r.port)
                        if (dev.hostname == null) dev.hostname = r.target
                    }
                    Dns.TXT -> {
                        val type = typeOf(r.name) ?: continue
                        val old = dev.services[r.name] ?: Service(type, label(r.name, type))
                        dev.services[r.name] = old.copy(txt = old.txt + parseTxt(r.txt))
                    }
                    Dns.A -> if (r.addr == p.address || dev.hostname == null) dev.hostname = r.name
                }
            }
        }
        return devices.filterValues { it.services.isNotEmpty() || it.hostname != null }
    }

    companion object {
        const val META = "_services._dns-sd._udp.local"
        val COMMON_TYPES = listOf(
            "_googlecast._tcp.local", "_airplay._tcp.local", "_raop._tcp.local", "_ipp._tcp.local",
            "_ipps._tcp.local", "_printer._tcp.local", "_pdl-datastream._tcp.local", "_uscan._tcp.local",
            "_hap._tcp.local", "_hue._tcp.local", "_matter._tcp.local", "_smb._tcp.local",
            "_workstation._tcp.local", "_http._tcp.local", "_ssh._tcp.local", "_spotify-connect._tcp.local",
            "_companion-link._tcp.local", "_device-info._tcp.local", "_sonos._tcp.local",
            "_androidtvremote2._tcp.local", "_amzn-wplay._tcp.local", "_esphomelib._tcp.local",
            "_home-assistant._tcp.local", "_mqtt._tcp.local", "_adisk._tcp.local", "_afpovertcp._tcp.local",
            "_shelly._tcp.local", "_wled._tcp.local", "_rfb._tcp.local", "_nvstream._tcp.local",
        )

        fun typeOf(instanceName: String): String? =
            Regex("(_[^.]+\\._(tcp|udp)\\.local)\\.?$", RegexOption.IGNORE_CASE).find(instanceName)?.groupValues?.get(1)

        fun label(instanceName: String, type: String): String = instanceName.removeSuffix(".").removeSuffix(".$type").removeSuffix(type)

        fun parseTxt(list: List<String>): Map<String, String> = list.mapNotNull {
            val i = it.indexOf('=')
            if (i <= 0) null else it.substring(0, i).lowercase() to it.substring(i + 1)
        }.toMap()

        private val NICE = mapOf(
            "_googlecast" to "Google Cast", "_airplay" to "AirPlay", "_raop" to "AirPlay audio",
            "_ipp" to "Printer (IPP)", "_ipps" to "Printer (IPPS)", "_printer" to "Printer (LPD)",
            "_pdl-datastream" to "Printer (raw)", "_uscan" to "Scanner", "_hap" to "HomeKit", "_hue" to "Philips Hue",
            "_matter" to "Matter", "_smb" to "File sharing (SMB)", "_workstation" to "Workstation", "_http" to "Web page",
            "_ssh" to "SSH", "_spotify-connect" to "Spotify Connect", "_companion-link" to "Apple device",
            "_device-info" to "Device info", "_sonos" to "Sonos", "_androidtvremote2" to "Android TV remote",
            "_amzn-wplay" to "Amazon Fire TV", "_esphomelib" to "ESPHome", "_home-assistant" to "Home Assistant",
            "_mqtt" to "MQTT", "_adisk" to "Time Machine", "_afpovertcp" to "AFP file sharing", "_shelly" to "Shelly",
            "_wled" to "WLED", "_rfb" to "Screen sharing (VNC)", "_nvstream" to "NVIDIA GameStream",
        )

        fun niceType(type: String): String = NICE[type.substringBefore('.')] ?: type.removeSuffix(".local")
    }
}

/** SSDP / UPnP discovery plus device-description lookups. */
class Ssdp(private val net: NetBinder) {
    class Device(val ip: InetAddress, var location: String?, val server: String?, val st: String?) {
        var friendlyName: String? = null
        var manufacturer: String? = null
        var model: String? = null
        var deviceType: String? = null
    }

    fun search(st: String = "ssdp:all", timeoutMs: Int = 3000): List<Pair<InetAddress, Map<String, String>>> {
        val msg = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n" +
            "ST: $st\r\nUSER-AGENT: Android/1 UPnP/1.1 NetScan/0.1\r\n\r\n").toByteArray()
        val out = mutableListOf<Pair<InetAddress, Map<String, String>>>()
        val group = InetAddress.getByName("239.255.255.250")
        net.datagram().use { s ->
            s.soTimeout = 250
            s.send(DatagramPacket(msg, msg.size, group, 1900))
            val buf = ByteArray(4096)
            val t0 = System.currentTimeMillis()
            var resent = false
            while (System.currentTimeMillis() - t0 < timeoutMs) {
                if (!resent && System.currentTimeMillis() - t0 > 400) {
                    resent = true
                    runCatching { s.send(DatagramPacket(msg, msg.size, group, 1900)) }
                }
                val p = DatagramPacket(buf, buf.size)
                try {
                    s.receive(p)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val text = String(buf, 0, p.length, Charsets.UTF_8)
                if (!text.startsWith("HTTP/", true)) continue
                out += p.address to parseHeaders(text)
            }
        }
        return out
    }

    fun discover(timeoutMs: Int = 3000, describe: Boolean = true): Map<InetAddress, Device> {
        val byIp = LinkedHashMap<InetAddress, Device>()
        for ((ip, h) in search(timeoutMs = timeoutMs)) {
            val d = byIp[ip]
            val root = h["ST"].equals("upnp:rootdevice", true)
            if (d == null) byIp[ip] = Device(ip, h["LOCATION"], h["SERVER"], h["ST"])
            else if (d.location == null || root) d.location = h["LOCATION"] ?: d.location
        }
        if (describe) Par.map(byIp.values.toList(), 8) { d ->
            val xml = d.location?.let { fetch(it) } ?: return@map
            d.friendlyName = xmlTag(xml, "friendlyName")
            d.manufacturer = xmlTag(xml, "manufacturer")
            d.model = xmlTag(xml, "modelName")
            d.deviceType = xmlTag(xml, "deviceType")
        }
        return byIp
    }

    fun fetch(url: String, timeoutMs: Int = 2000): String? = runCatching {
        val c = net.open(URL(url)) as HttpURLConnection
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.inputStream.use { readCapped(it, 256 * 1024, timeoutMs * 2) }
    }.getOrNull()

    companion object {
        fun parseHeaders(text: String): Map<String, String> = text.split("\r\n", "\n").drop(1).mapNotNull {
            val i = it.indexOf(':')
            if (i <= 0) null else it.substring(0, i).trim().uppercase() to it.substring(i + 1).trim()
        }.toMap()

        fun xmlTag(xml: String, tag: String): String? =
            Regex("<(?:[a-zA-Z0-9]+:)?$tag(?:\\s[^>]*)?>\\s*([^<]*?)\\s*</", RegexOption.IGNORE_CASE).find(xml)
                ?.groupValues?.get(1)?.let(::unescape)?.ifBlank { null }

        fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&apos;", "'").replace("&amp;", "&")
    }
}

/** NetBIOS node-status lookup (UDP 137): Windows/Samba names and, often, the MAC address. */
object NetBios {
    data class Name(val name: String, val suffix: Int, val group: Boolean)

    data class Info(val names: List<Name>, val mac: String?) {
        val computer: String? get() = (names.firstOrNull { !it.group && it.suffix == 0x00 } ?: names.firstOrNull { !it.group && it.suffix == 0x20 })?.name
        val workgroup: String? get() = names.firstOrNull { it.group && it.suffix == 0x00 }?.name
    }

    fun query(id: Int): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) {
            out.write((v ushr 8) and 255); out.write(v and 255)
        }
        u16(id); u16(0); u16(1); u16(0); u16(0); u16(0)
        out.write(0x20)
        val raw = ByteArray(16)
        raw[0] = '*'.code.toByte()
        for (b in raw) {
            val v = b.toInt() and 255
            out.write('A'.code + (v shr 4)); out.write('A'.code + (v and 15))
        }
        out.write(0)
        u16(0x21); u16(1)
        return out.toByteArray()
    }

    fun parse(b: ByteArray, len: Int): Info? {
        if (len < 12) return null
        val an = ((b[6].toInt() and 255) shl 8) or (b[7].toInt() and 255)
        if (an < 1) return null
        var p = 12
        if ((b[p].toInt() and 0xC0) == 0xC0) p += 2 else {
            while (p < len && b[p].toInt() != 0) p += (b[p].toInt() and 255) + 1
            p++
        }
        p += 2 + 2 + 4 + 2 // type, class, ttl, rdlength
        if (p >= len) return null
        val n = b[p].toInt() and 255
        p++
        val names = mutableListOf<Name>()
        for (i in 0 until n) {
            if (p + 18 > len) return Info(names, null)
            val nm = String(b, p, 15, Charsets.ISO_8859_1).trimEnd(' ', '\u0000')
            val suffix = b[p + 15].toInt() and 255
            val flags = ((b[p + 16].toInt() and 255) shl 8) or (b[p + 17].toInt() and 255)
            names += Name(nm, suffix, (flags and 0x8000) != 0)
            p += 18
        }
        val mac = if (p + 6 <= len) {
            val bytes = (0 until 6).map { b[p + it].toInt() and 255 }
            if (bytes.all { it == 0 }) null else bytes.joinToString(":") { "%02x".format(it) }
        } else null
        return Info(names, mac)
    }

    fun lookup(net: NetBinder, ip: InetAddress, timeoutMs: Int = 800): Info? = runCatching {
        net.datagram().use { s ->
            s.soTimeout = timeoutMs
            val id = (System.nanoTime() and 0x7FFF).toInt()
            val q = query(id)
            s.send(DatagramPacket(q, q.size, ip, 137))
            val buf = ByteArray(1024)
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            parse(buf, p.length)
        }
    }.getOrNull()
}

object Wol {
    fun magicPacket(mac: String): ByteArray {
        val m = mac.split(':', '-').map { it.toInt(16).toByte() }
        require(m.size == 6) { "bad MAC" }
        return ByteArray(6) { 0xFF.toByte() } + (1..16).flatMap { m }.toByteArray()
    }

    fun send(net: NetBinder, mac: String, broadcast: InetAddress) {
        val pkt = magicPacket(mac)
        net.datagram().use { s ->
            s.broadcast = true
            repeat(3) {
                s.send(DatagramPacket(pkt, pkt.size, broadcast, 9))
                s.send(DatagramPacket(pkt, pkt.size, broadcast, 7))
            }
        }
    }
}
