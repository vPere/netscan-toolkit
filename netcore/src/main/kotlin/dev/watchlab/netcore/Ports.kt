package dev.watchlab.netcore

import java.net.InetAddress
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

object Ports {
    val NAMES: Map<Int, String> = mapOf(
        20 to "ftp-data", 21 to "ftp", 22 to "ssh", 23 to "telnet", 25 to "smtp", 53 to "dns", 67 to "dhcp",
        80 to "http", 81 to "http-alt", 88 to "kerberos", 110 to "pop3", 111 to "rpcbind", 119 to "nntp",
        123 to "ntp", 135 to "ms-rpc", 137 to "netbios-ns", 139 to "netbios", 143 to "imap", 161 to "snmp",
        389 to "ldap", 443 to "https", 445 to "smb", 465 to "smtps", 500 to "ike", 515 to "lpd", 548 to "afp",
        554 to "rtsp", 587 to "submission", 631 to "ipp", 636 to "ldaps", 853 to "dns-over-tls", 873 to "rsync",
        902 to "vmware", 993 to "imaps", 995 to "pop3s", 1080 to "socks", 1194 to "openvpn", 1400 to "sonos",
        1433 to "mssql", 1521 to "oracle", 1723 to "pptp", 1883 to "mqtt", 1900 to "upnp", 2049 to "nfs",
        2375 to "docker", 2376 to "docker-tls", 3000 to "dev-http", 3128 to "proxy", 3306 to "mysql",
        3389 to "rdp", 3689 to "daap", 4711 to "pihole-ftl", 5000 to "upnp/http", 5001 to "https-alt",
        5060 to "sip", 5201 to "iperf3", 5222 to "xmpp", 5353 to "mdns", 5357 to "wsd", 5432 to "postgres",
        5555 to "adb", 5601 to "kibana", 5900 to "vnc", 5985 to "winrm", 6379 to "redis", 6443 to "kubernetes",
        6668 to "tuya", 7000 to "airplay", 7547 to "tr-069", 8000 to "http-alt", 8006 to "proxmox",
        8008 to "cast-http", 8009 to "cast", 8080 to "http-proxy", 8081 to "http-alt", 8083 to "http-alt",
        8086 to "influxdb", 8088 to "http-alt", 8123 to "home-assistant", 8200 to "dlna", 8443 to "https-alt",
        8554 to "rtsp-alt", 8883 to "mqtts", 8888 to "http-alt", 9000 to "http-alt", 9090 to "web-console",
        9100 to "printer", 9200 to "elasticsearch", 9443 to "https-alt", 10000 to "webmin", 11211 to "memcached",
        27017 to "mongodb", 32400 to "plex", 49152 to "upnp", 62078 to "iphone-sync",
    )

    val QUICK = listOf(
        21, 22, 23, 25, 53, 80, 81, 110, 135, 139, 143, 443, 445, 554, 631, 993, 1883, 3306, 3389, 5000,
        5001, 5201, 5432, 5555, 5900, 7000, 7547, 8000, 8008, 8009, 8080, 8123, 8443, 8888, 9000, 9100,
        32400, 49152, 62078,
    )

    /** Ports 1–1024 plus every well-known service above. */
    val EXTENDED: List<Int> = ((1..1024) + NAMES.keys).distinct().sorted()

    /** Used to find live hosts that ignore ping. */
    val KNOCK = listOf(80, 443, 22, 62078)

    /** Checked on every live host to guess what kind of device it is. */
    val FINGERPRINT = listOf(
        21, 22, 23, 53, 80, 139, 443, 445, 554, 631, 1400, 1883, 3389, 5000, 5555, 7000, 8006, 8008, 8009,
        8080, 8123, 8443, 9100, 32400, 62078,
    )

    val HTTP = setOf(80, 81, 591, 1400, 3000, 5000, 7000, 8000, 8008, 8080, 8081, 8083, 8088, 8123, 8200, 8888, 9000, 9090, 10000, 32400, 49152, 49153)
    val TLS = setOf(443, 465, 636, 853, 993, 995, 2376, 5001, 6443, 8006, 8443, 9443)

    fun name(port: Int): String = NAMES[port] ?: ""
}

object TrustAll : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
}

/** Reads what a service says about itself: HTTP server/title, TLS certificate, or a greeting line. */
object Banner {
    fun grab(net: NetBinder, ip: InetAddress, port: Int, timeoutMs: Int = 1500): String? = runCatching {
        when (port) {
            in Ports.TLS -> tls(net, ip, port, timeoutMs)
            in Ports.HTTP -> http(net, ip, port, timeoutMs)
            else -> passive(net, ip, port, timeoutMs)
        }
    }.getOrNull()?.take(140)?.ifBlank { null }

    private fun request(ip: InetAddress) =
        "GET / HTTP/1.0\r\nHost: ${ip.hostAddress}\r\nUser-Agent: PortProbe\r\nConnection: close\r\n\r\n".toByteArray()

    private fun http(net: NetBinder, ip: InetAddress, port: Int, timeoutMs: Int): String? =
        net.connect(ip, port, timeoutMs).use { s ->
            s.soTimeout = timeoutMs
            s.getOutputStream().write(request(ip))
            summarizeHttp(readCapped(s.getInputStream(), 16384, timeoutMs))
        }

    fun summarizeHttp(text: String): String? {
        val status = text.lineSequence().firstOrNull()?.trim() ?: return null
        if (!status.startsWith("HTTP/")) return firstLine(text)
        val headers = Ssdp.parseHeaders(text.substringBefore("\r\n\r\n"))
        val code = status.split(' ').getOrNull(1) ?: "?"
        val title = Regex("<title[^>]*>\\s*([^<]{1,80})", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.trim()?.ifBlank { null }
        val loc = if (code.startsWith("3")) headers["LOCATION"] else null
        return listOfNotNull("HTTP $code", headers["SERVER"], title?.let { "“$it”" }, loc?.let { "→ $it" }).joinToString(" · ")
    }

    private fun tls(net: NetBinder, ip: InetAddress, port: Int, timeoutMs: Int): String? {
        val plain = net.connect(ip, port, timeoutMs)
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf(TrustAll), SecureRandom())
        val ss = ctx.socketFactory.createSocket(plain, ip.hostAddress, port, true) as SSLSocket
        ss.use { s ->
            s.soTimeout = timeoutMs
            s.startHandshake()
            val cert = s.session.peerCertificates.firstOrNull() as? X509Certificate
            val cn = cert?.subjectX500Principal?.name?.let { Regex("CN=([^,]+)").find(it)?.groupValues?.get(1) }
            val issuer = cert?.issuerX500Principal?.name?.let { Regex("(?:O|CN)=([^,]+)").find(it)?.groupValues?.get(1) }
            var page: String? = null
            if (port in setOf(443, 5001, 8006, 8443, 9443)) runCatching {
                s.outputStream.write(request(ip))
                page = summarizeHttp(readCapped(s.inputStream, 16384, timeoutMs))
            }
            return listOfNotNull(
                s.session.protocol,
                cn?.let { "cert $it" },
                issuer?.takeIf { it != cn }?.let { "by $it" },
                page,
            ).joinToString(" · ")
        }
    }

    private fun passive(net: NetBinder, ip: InetAddress, port: Int, timeoutMs: Int): String? =
        net.connect(ip, port, timeoutMs).use { s ->
            s.soTimeout = 1200
            val bytes = readCappedBytes(s.getInputStream(), 2048, 1200)
            when {
                bytes.isEmpty() -> null
                (bytes[0].toInt() and 255) == 0xFF -> "telnet negotiation"
                else -> firstLine(String(bytes, Charsets.ISO_8859_1))
            }
        }

    fun firstLine(t: String): String? =
        t.lineSequence().map { line -> line.filter { it.code in 32..126 }.trim() }.firstOrNull { it.isNotEmpty() }
}

class PortResult(val port: Int, val rttMs: Double, var banner: String? = null) {
    val service: String get() = Ports.name(port)
}

object PortScanner {
    fun scan(
        net: NetBinder,
        ip: InetAddress,
        ports: List<Int>,
        threads: Int = 32,
        timeoutMs: Int = 700,
        banners: Boolean = true,
        cancel: AtomicBoolean = AtomicBoolean(false),
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        onOpen: (PortResult) -> Unit = {},
    ): List<PortResult> {
        val done = AtomicInteger()
        val open = Collections.synchronizedList(mutableListOf<PortResult>())
        Par.map(ports, threads, cancel) { port ->
            val (st, rtt) = TcpProbe.probe(net, ip, port, timeoutMs)
            if (st == PortState.OPEN) {
                val r = PortResult(port, rtt)
                if (banners && !cancel.get()) r.banner = Banner.grab(net, ip, port)
                open += r
                onOpen(r)
            }
            onProgress(done.incrementAndGet(), ports.size)
        }
        return open.sortedBy { it.port }
    }
}
