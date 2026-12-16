package dev.watchlab.netcore

import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

enum class Kind(val icon: String, val label: String) {
    SELF("📍", "This device"), ROUTER("📡", "Router"), PHONE("📱", "Phone"), COMPUTER("💻", "Computer"),
    SERVER("🖥", "Server"), TV("📺", "TV / cast"), SPEAKER("🔊", "Speaker"), PRINTER("🖨", "Printer"),
    IOT("💡", "Smart home"), NAS("🗄", "NAS"), CONSOLE("🎮", "Console"), UNKNOWN("❔", "Unknown"),
}

class Host(val ip: Inet4Address) {
    var rttMs: Double? = null
    val seenBy = linkedSetOf<String>()
    var rdns: String? = null
    var netbios: NetBios.Info? = null
    var mdns: Mdns.Device? = null
    var upnp: Ssdp.Device? = null
    var mac: String? = null
    var vendor: String? = null
    var piholeName: String? = null
    val openPorts = sortedSetOf<Int>()
    var isGateway = false
    var isSelf = false
    var isDns = false
    var isNew = false

    val addr: String get() = ip.hostAddress ?: "?"

    /** Drops home-network domain suffixes ("tv.lan" -> "tv") but keeps names like "pi.hole". */
    private fun String.short(): String {
        val n = removeSuffix(".")
        for (suffix in LOCAL_SUFFIXES) if (n.endsWith(suffix, true) && n.length > suffix.length) return n.dropLast(suffix.length)
        return n
    }

    fun name(): String = listOfNotNull(
        mdns?.friendly(), upnp?.friendlyName, piholeName?.short(), netbios?.computer,
        mdns?.hostname?.removeSuffix(".")?.removeSuffix(".local"), rdns?.short(),
    ).firstOrNull { it.isNotBlank() } ?: addr

    fun kind(): Kind = Classifier.kind(this)

    companion object {
        val LOCAL_SUFFIXES = listOf(".home.arpa", ".localdomain", ".local", ".lan", ".home", ".fritz.box", ".station", ".domain")
    }

    /** Stable identity for "new device" tracking: MAC when known, else the IP (names vary between scans). */
    fun key(): String = mac ?: addr
}

object Classifier {
    fun kind(h: Host): Kind {
        if (h.isSelf) return Kind.SELF
        if (h.isGateway) return Kind.ROUTER
        val types = h.mdns?.types().orEmpty().joinToString(" ")
        val text = listOfNotNull(
            h.name(), h.vendor, h.upnp?.manufacturer, h.upnp?.model, h.upnp?.deviceType, h.upnp?.server,
            h.mdns?.model(), h.rdns, h.piholeName, h.netbios?.computer, types,
        ).joinToString(" ").lowercase()
        val p = h.openPorts
        fun has(vararg words: String) = words.any { it in text }
        return when {
            has("_ipp", "_printer", "_pdl-datastream", "_uscan", "printer", "epson", "canon", "brother", "laserjet", "deskjet") || 9100 in p -> Kind.PRINTER
            has("_googlecast", "_androidtvremote", "_amzn-wplay", "appletv", "bravia", "webos", "roku", "fire tv", "chromecast", "shield", "mediarenderer", "television", "smart tv", "samsung tv") || 8008 in p || 8009 in p -> Kind.TV
            has("_sonos", "sonos", "homepod", "nest audio", "google home", "echo", "speaker") || 1400 in p -> Kind.SPEAKER
            has("playstation", "xbox", "nintendo") -> Kind.CONSOLE
            has("synology", "qnap", "_adisk", "_afpovertcp", "diskstation") -> Kind.NAS
            has("_hap", "_hue", "_matter", "_esphomelib", "_shelly", "_wled", "hue", "tuya", "shelly", "esp32", "esp8266", "espressif", "tasmota", "tp-link smart", "home-assistant", "bridge", "sinric") || 1883 in p || 8123 in p -> Kind.IOT
            62078 in p || has("iphone", "ipad", "android", "pixel", "galaxy", "oneplus", "nothing", "xiaomi", "redmi", "huawei", "phone") -> Kind.PHONE
            3389 in p || 445 in p || 139 in p || h.netbios != null || has("macbook", "imac", "desktop", "laptop", "windows", "_workstation") -> Kind.COMPUTER
            h.isDns || 53 in p || 22 in p || 8006 in p || has("pi.hole", "proxmox", "pihole", "pi-hole", "raspberry", "ubuntu", "debian", "server", "incus") -> Kind.SERVER
            else -> Kind.UNKNOWN
        }
    }
}

/**
 * Finds devices on the local /24 without root: ICMP sweep (when available), TCP knocks,
 * mDNS, SSDP/UPnP, NetBIOS, reverse DNS and, optionally, Pi-hole's device list.
 */
class LanScanner(private val net: NetBinder) {
    class Config(
        val self: Inet4Address,
        val prefix: Int,
        val gateway: InetAddress?,
        val dns: InetAddress?,
        val pinger: ((List<Inet4Address>) -> Map<Inet4Address, Double>?)? = null,
        val pihole: (() -> List<Pihole.Dev>)? = null,
    )

    var piholeError: String? = null
        private set
    var pingWorked: Boolean = false
        private set

    fun scan(cfg: Config, cancel: AtomicBoolean = AtomicBoolean(false), progress: (String) -> Unit = {}): List<Host> {
        val targets = Subnet.hosts(cfg.self, cfg.prefix)
        val hosts = ConcurrentHashMap<String, Host>()
        fun host(ip: Inet4Address): Host = hosts.computeIfAbsent(ip.hostAddress!!) { Host(ip) }
        fun inSubnet(ip: InetAddress) = ip is Inet4Address && Subnet.contains(cfg.self, cfg.prefix.coerceAtLeast(24), ip)

        var mdns: Map<InetAddress, Mdns.Device> = emptyMap()
        var ssdp: Map<InetAddress, Ssdp.Device> = emptyMap()
        val listeners = listOf(
            Thread { mdns = runCatching { Mdns(net).browse(3500) }.getOrDefault(emptyMap()) },
            Thread { ssdp = runCatching { Ssdp(net).discover(3000, describe = true) }.getOrDefault(emptyMap()) },
        ).onEach { it.isDaemon = true; it.start() }

        progress("Pinging ${targets.size} addresses…")
        val pings = runCatching { cfg.pinger?.invoke(targets) }.getOrNull()
        pingWorked = pings != null
        pings?.forEach { (ip, rtt) -> host(ip).apply { rttMs = rtt; seenBy += "ping" } }
        if (cancel.get()) return emptyList()

        progress("Knocking on ports…")
        val rest = targets.filter { !hosts.containsKey(it.hostAddress ?: "") && it != cfg.self }
        Par.map(rest, 64, cancel) { ip ->
            for (p in Ports.KNOCK) {
                val (st, rtt) = TcpProbe.probe(net, ip, p, 400)
                if (st != PortState.FILTERED) {
                    val h = host(ip)
                    synchronized(h) {
                        if (h.rttMs == null) h.rttMs = rtt
                        h.seenBy += "tcp"
                        if (st == PortState.OPEN) h.openPorts += p
                    }
                    break
                }
            }
        }
        if (cancel.get()) return emptyList()

        progress("Listening for mDNS and UPnP…")
        listeners.forEach { it.join(7000) }
        mdns.forEach { (ip, d) -> if (inSubnet(ip)) host(ip as Inet4Address).apply { this.mdns = d; seenBy += "mdns" } }
        ssdp.forEach { (ip, d) -> if (inSubnet(ip)) host(ip as Inet4Address).apply { upnp = d; seenBy += "upnp" } }
        host(cfg.self).apply { isSelf = true; seenBy += "self" }
        (cfg.gateway as? Inet4Address)?.let { host(it).isGateway = true }
        (cfg.dns as? Inet4Address)?.takeIf { inSubnet(it) }?.let { host(it).isDns = true }

        val alive = hosts.values.filter { !it.isSelf }
        progress("Checking ${alive.size} devices…")
        val pairs = alive.flatMap { h -> Ports.FINGERPRINT.filter { it !in h.openPorts }.map { h to it } }
        Par.map(pairs, 96, cancel) { (h, p) ->
            if (TcpProbe.probe(net, h.ip, p, 500).first == PortState.OPEN) synchronized(h) { h.openPorts += p }
        }
        Par.map(alive, 32, cancel) { h ->
            NetBios.lookup(net, h.ip, 700)?.let { info ->
                synchronized(h) { h.netbios = info; if (h.mac == null) h.mac = info.mac }
            }
        }
        cfg.dns?.let { d ->
            val dc = DnsClient(net)
            Par.map(hosts.values.toList(), 32, cancel) { h -> h.rdns = dc.reverse(d, h.ip) }
        }

        cfg.pihole?.let { fetch ->
            progress("Asking Pi-hole…")
            runCatching { fetch() }.onSuccess { devs ->
                val now = System.currentTimeMillis() / 1000
                for (d in devs) {
                    val ip = runCatching { InetAddress.getByName(d.ip) }.getOrNull() ?: continue
                    if (!inSubnet(ip)) continue
                    val existing = hosts[d.ip]
                    if (existing == null && now - d.lastSeenSec > 600) continue
                    val h = existing ?: host(ip as Inet4Address).apply { seenBy += "pihole" }
                    h.mac = d.mac
                    h.vendor = d.vendor ?: h.vendor
                    h.piholeName = d.name ?: h.piholeName
                }
            }.onFailure { piholeError = it.message ?: it.javaClass.simpleName }
        }
        return hosts.values.sortedBy { Subnet.sortKey(it.ip) }
    }
}
