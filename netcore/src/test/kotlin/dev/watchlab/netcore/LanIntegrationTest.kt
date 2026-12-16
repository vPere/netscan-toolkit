package dev.watchlab.netcore

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL
import java.net.URLConnection

/**
 * Live tests against the home LAN, run from a PC on 192.168.1.0/24.
 * Skipped unless NETAPPS_LAN=1. They exercise the same engine code the apps use;
 * only the socket binding differs (Android binds to the Wi-Fi Network instead).
 */
class LanIntegrationTest {
    private lateinit var lanIp: Inet4Address
    private lateinit var net: NetBinder
    private val gateway = InetAddress.getByName("192.168.1.1")
    private val pihole = InetAddress.getByName("192.168.1.250")
    private val iperf = InetAddress.getByName("192.168.1.252")

    @Before fun setUp() {
        assumeTrue("set NETAPPS_LAN=1 to run live LAN tests", System.getenv("NETAPPS_LAN") == "1")
        lanIp = NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().first { it.hostAddress!!.startsWith("192.168.1.") }
        val nif = NetworkInterface.getByInetAddress(lanIp)
        // Bind everything to the LAN adapter (this PC also has VPN/virtual adapters).
        net = object : NetBinder {
            override fun socket() = Socket().apply { bind(InetSocketAddress(lanIp, 0)) }
            override fun datagram(): DatagramSocket = MulticastSocket(InetSocketAddress(lanIp, 0)).apply { networkInterface = nif }
            override fun open(url: URL): URLConnection = url.openConnection()
        }
        println("LAN address: ${lanIp.hostAddress}")
    }

    @Test fun iperf3Download() {
        val r = Iperf3(net).run(iperf, seconds = 2, reverse = true)
        println("iperf3 download: %.1f Mbit/s (%d bytes in %.2fs)".format(r.mbps, r.bytes, r.seconds))
        assertTrue(r.mbps > 1)
    }

    @Test fun iperf3Upload() {
        Thread.sleep(1500) // let the server finish the previous test
        val r = Iperf3(net).run(iperf, seconds = 2, reverse = false)
        println("iperf3 upload: %.1f Mbit/s (%d bytes in %.2fs)".format(r.mbps, r.bytes, r.seconds))
        assertTrue(r.mbps > 1)
    }

    @Test fun dnsAndBlocking() {
        val dc = DnsClient(net)
        val a = dc.query(pihole, "example.com", Dns.A)!!
        println("example.com -> ${a.addresses} in ${fmtMs(a.ms)}")
        assertTrue(a.addresses.isNotEmpty())
        for (d in DnsClient.BLOCK_TEST) {
            val b = dc.query(pihole, d, Dns.A)!!
            println("$d -> ${b.addresses} rcode=${b.message.rcode} blocked=${DnsClient.isBlocked(b)}")
            assertTrue(DnsClient.isBlocked(b))
        }
        println("PTR .250 -> ${dc.reverse(pihole, pihole as Inet4Address)}")
        println("PTR .1   -> ${dc.reverse(pihole, gateway as Inet4Address)}")
    }

    @Test fun mdns() {
        val devs = Mdns(net).browse(3500)
        devs.values.forEach { d -> println("mDNS ${d.ip.hostAddress} ${d.hostname} friendly=${d.friendly()} model=${d.model()} ${d.types()}") }
        assertTrue("no mDNS responders found", devs.isNotEmpty())
    }

    @Test fun ssdp() {
        val devs = Ssdp(net).discover(3000)
        devs.values.forEach { d -> println("UPnP ${d.ip.hostAddress} ${d.friendlyName} / ${d.manufacturer} / ${d.model} / ${d.deviceType}") }
        assertTrue("no UPnP devices found", devs.isNotEmpty())
    }

    @Test fun routerAudit() {
        val r = UpnpIgd(net).audit(gateway)
        println("IGD: on=${r.upnpOn} friendly=${r.friendly} model=${r.model} ext=${r.externalIp} error=${r.error}")
        r.mappings.forEach { println("  map ${it.proto} ${it.extPort} -> ${it.client}:${it.intPort} '${it.desc}' enabled=${it.enabled}") }
    }

    @Test fun netbiosSelf() {
        println("NetBIOS self: ${NetBios.lookup(net, lanIp)}")
    }

    @Test fun portScanGateway() {
        val open = PortScanner.scan(net, gateway, Ports.QUICK)
        open.forEach { println("gateway ${it.port}/${it.service}: ${it.banner}") }
        assertTrue(open.isNotEmpty())
    }

    @Test fun piholeApiReachable() {
        val c = net.open(URL("http://192.168.1.250/api/auth")) as java.net.HttpURLConnection
        val code = c.responseCode
        val body = (if (code < 400) c.inputStream else c.errorStream)?.use { readCapped(it, 4096, 3000) }
        println("Pi-hole /api/auth -> $code $body")
        assertTrue(code == 200 || code == 401)
    }

    @Test fun fullLanScan() {
        val scanner = LanScanner(net)
        val t0 = System.currentTimeMillis()
        val hosts = scanner.scan(LanScanner.Config(lanIp, 24, gateway, pihole)) { println("… $it") }
        println("Scan took ${(System.currentTimeMillis() - t0) / 1000.0}s, ${hosts.size} hosts")
        for (h in hosts) println("  ${h.kind().icon} ${h.addr.padEnd(15)} ${h.name().padEnd(28)} ${h.kind().label.padEnd(11)} ports=${h.openPorts} via=${h.seenBy} mac=${h.mac}")
        assertTrue(hosts.size >= 3)
    }

    @Test fun health() {
        val checks = Health(net).run(gateway, pihole)
        checks.forEach { println("${it.level} ${it.name}: ${it.detail}") }
        println("overall: ${Health.overall(checks)}")
    }

    @Test fun internetDownload() {
        val mbps = HttpSpeed.download(net, 10_000_000, 5.0)
        println("Cloudflare download: %.1f Mbit/s".format(mbps))
        assertTrue(mbps > 1)
    }
}
