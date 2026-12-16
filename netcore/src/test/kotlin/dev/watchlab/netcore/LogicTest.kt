package dev.watchlab.netcore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress

class WifiMathTest {
    @Test fun channels() {
        assertEquals(1, WifiMath.channel(2412))
        assertEquals(6, WifiMath.channel(2437))
        assertEquals(13, WifiMath.channel(2472))
        assertEquals(14, WifiMath.channel(2484))
        assertEquals(36, WifiMath.channel(5180))
        assertEquals(149, WifiMath.channel(5745))
        assertEquals(1, WifiMath.channel(5955))
        assertEquals(33, WifiMath.channel(6115))
        assertEquals(Band.G24, WifiMath.band(2437))
        assertEquals(Band.G5, WifiMath.band(5500))
        assertEquals(Band.G6, WifiMath.band(6115))
    }

    @Test fun security() {
        assertEquals(Sec.WPA2, WifiMath.security("[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS][WPS]"))
        assertEquals(Sec.WPA3, WifiMath.security("[RSN-SAE-CCMP][ESS]"))
        assertEquals(Sec.WPA23, WifiMath.security("[RSN-PSK+SAE-CCMP][ESS]"))
        assertEquals(Sec.ENT, WifiMath.security("[WPA2-EAP/SHA1-CCMP][RSN-EAP/SHA1-CCMP][ESS]"))
        assertEquals(Sec.WPA, WifiMath.security("[WPA-PSK-TKIP][ESS]"))
        assertEquals(Sec.WEP, WifiMath.security("[WEP][ESS]"))
        assertEquals(Sec.OWE, WifiMath.security("[RSN-OWE-CCMP][ESS]"))
        assertEquals(Sec.OPEN, WifiMath.security("[ESS]"))
        val w = WifiMath.warnings("[WPA-PSK-TKIP][ESS][WPS]")
        assertEquals(3, w.size)
        assertTrue(WifiMath.warnings("[RSN-SAE-CCMP][ESS]").isEmpty())
    }

    @Test fun bestChannels() {
        val aps = listOf(
            Ap("a", "00:11:22:33:44:01", -40, 2412, "[ESS]"),
            Ap("b", "00:11:22:33:44:02", -45, 2417, "[ESS]"),
            Ap("c", "00:11:22:33:44:03", -50, 2462, "[ESS]"),
            Ap("d", "00:11:22:33:44:04", -50, 5180, "[ESS]", widthMhz = 80),
        )
        assertEquals(6, WifiMath.bestChannel24(aps))
        assertEquals(listOf(36, 40, 44, 48), WifiMath.covered5(44, 80))
        assertEquals(listOf(44, 48), WifiMath.covered5(48, 40))
        assertEquals(listOf(149, 153, 157, 161), WifiMath.covered5(157, 80))
        // 36-48 all taken by the 80 MHz AP: equal scores, first wins
        assertEquals(36, WifiMath.bestChannel5(aps))
        assertEquals(40, WifiMath.bestChannel5(listOf(Ap("x", "a", -50, 5180, ""))))
    }

    @Test fun evilTwin() {
        val known = mapOf("Home" to setOf(KnownAp("7c:39:53:aa:bb:01", Sec.WPA2.rank)))
        val same = Ap("Home", "7c:39:53:aa:bb:01", -50, 2437, "[RSN-PSK-CCMP]")
        assertEquals(TwinLevel.NONE, WifiMath.twinCheck(same, known).first)
        val otherBand = Ap("Home", "7e:39:53:aa:bb:02", -50, 5180, "[RSN-PSK-CCMP]") // LA bit set
        assertEquals(TwinLevel.INFO, WifiMath.twinCheck(otherBand, known).first)
        val foreign = Ap("Home", "00:aa:bb:cc:dd:ee", -50, 2437, "[RSN-PSK-CCMP]")
        assertEquals(TwinLevel.WARN, WifiMath.twinCheck(foreign, known).first)
        val open = Ap("Home", "00:aa:bb:cc:dd:ee", -50, 2437, "[ESS]")
        assertEquals(TwinLevel.ALERT, WifiMath.twinCheck(open, known).first)
        val unrelated = Ap("Cafe", "00:aa:bb:cc:dd:ee", -50, 2437, "[ESS]")
        assertEquals(TwinLevel.NONE, WifiMath.twinCheck(unrelated, known).first)
        assertTrue(WifiMath.sameFamily("02:39:53:aa:bb:01", "0a:39:53:aa:bb:07"))
    }
}

class SubnetTest {
    private fun ip(s: String) = InetAddress.getByName(s) as Inet4Address

    @Test fun hosts() {
        val h = Subnet.hosts(ip("192.168.1.200"), 24)
        assertEquals(254, h.size)
        assertEquals("192.168.1.1", h.first().hostAddress)
        assertEquals("192.168.1.254", h.last().hostAddress)
        assertEquals(254, Subnet.hosts(ip("10.0.5.7"), 16).size) // capped to own /24
        assertEquals("192.168.1.255", Subnet.broadcast(ip("192.168.1.200"), 24).hostAddress)
        assertTrue(Subnet.contains(ip("192.168.1.200"), 24, ip("192.168.1.5")))
        assertFalse(Subnet.contains(ip("192.168.1.200"), 24, ip("192.168.2.5")))
        assertEquals("200.1.168.192.in-addr.arpa", Subnet.ptrName(ip("192.168.1.200")))
    }
}

class DnsTest {
    @Test fun roundTripWithCompression() {
        val q = Dns.query(0x1234, listOf("example.com" to Dns.A))
        assertEquals(29, q.size)
        // Build a response by hand: header + question + PTR, SRV, TXT, A using compression pointers.
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write((v ushr 8) and 255); out.write(v and 255) }
        fun u32(v: Int) { u16(v ushr 16); u16(v and 0xFFFF) }
        u16(0x1234); u16(0x8400); u16(1); u16(4); u16(0); u16(0)
        val qName = out.size()
        Dns.writeName(out, "_googlecast._tcp.local"); u16(Dns.PTR); u16(1)
        // PTR: name -> pointer to qName; target "TV" + pointer
        u16(0xC000 or qName); u16(Dns.PTR); u16(1); u32(120)
        val instStart = out.size() + 2
        u16(5); out.write(2); out.write("TV".toByteArray()); u16(0xC000 or qName)
        // SRV for instance
        u16(0xC000 or instStart); u16(Dns.SRV); u16(0x8001); u32(120)
        val target = ByteArrayOutputStream().also { Dns.writeName(it, "tv.local") }.toByteArray()
        u16(6 + target.size); u16(0); u16(0); u16(8009); out.write(target)
        // TXT
        u16(0xC000 or instStart); u16(Dns.TXT); u16(1); u32(120)
        val txt = "fn=Living Room".toByteArray()
        u16(txt.size + 1); out.write(txt.size); out.write(txt)
        // A
        Dns.writeName(out, "tv.local"); u16(Dns.A); u16(1); u32(120); u16(4); out.write(byteArrayOf(192.toByte(), 168.toByte(), 1, 50))
        val m = Dns.parse(out.toByteArray())
        assertEquals(0x1234, m.id)
        assertTrue(m.isResponse)
        assertEquals("_googlecast._tcp.local", m.questions[0].first)
        assertEquals("TV._googlecast._tcp.local", m.answers[0].target)
        assertEquals(8009, m.answers[1].port)
        assertEquals("tv.local", m.answers[1].target)
        assertEquals(listOf("fn=Living Room"), m.answers[2].txt)
        assertEquals("192.168.1.50", m.answers[3].addr?.hostAddress)
        assertEquals("_googlecast._tcp.local", Mdns.typeOf("TV._googlecast._tcp.local"))
        assertEquals("TV", Mdns.label("TV._googlecast._tcp.local", "_googlecast._tcp.local"))
        assertEquals("Living Room", Mdns.parseTxt(listOf("fn=Living Room", "flag"))["fn"])
    }
}

class NetBiosTest {
    @Test fun queryAndParse() {
        val q = NetBios.query(7)
        assertEquals(50, q.size)
        assertEquals('C'.code, q[13].toInt()) // '*' = 0x2A -> 'C','K'
        assertEquals('K'.code, q[14].toInt())
        // Response: header, name pointer, type/class/ttl/rdlen, 2 names, MAC
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write((v ushr 8) and 255); out.write(v and 255) }
        u16(7); u16(0x8400); u16(0); u16(1); u16(0); u16(0)
        out.write(q, 12, 34) // encoded name as in query
        u16(0x21); u16(1); u16(0); u16(0)
        u16(1 + 2 * 18 + 6)
        out.write(2)
        out.write("DESKTOP-TEST   ".toByteArray()); out.write(0x00); u16(0x0400)
        out.write("WORKGROUP      ".toByteArray()); out.write(0x00); u16(0x8400)
        out.write(byteArrayOf(0x00, 0x1a, 0x2b, 0x3c, 0x4d, 0x5e))
        val b = out.toByteArray()
        val info = NetBios.parse(b, b.size)!!
        assertEquals("DESKTOP-TEST", info.computer)
        assertEquals("WORKGROUP", info.workgroup)
        assertEquals("00:1a:2b:3c:4d:5e", info.mac)
    }

    @Test fun wol() {
        val p = Wol.magicPacket("00:1a:2b:3c:4d:5e")
        assertEquals(102, p.size)
        assertEquals(0x1a, p[7].toInt())
    }
}

class ParsersTest {
    @Test fun ssdpAndUpnp() {
        val h = Ssdp.parseHeaders("HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.1:49152/rootDesc.xml\r\nServer: Linux UPnP/1.0\r\nST: upnp:rootdevice\r\n\r\n")
        assertEquals("http://192.168.1.1:49152/rootDesc.xml", h["LOCATION"])
        assertEquals("Linux UPnP/1.0", h["SERVER"])
        val xml = """<root><device><friendlyName>Livebox &amp; Co</friendlyName><manufacturer>Sagemcom</manufacturer>
            <serviceList><service><serviceType>urn:schemas-upnp-org:service:Layer3Forwarding:1</serviceType><controlURL>/l3f</controlURL></service>
            <service><serviceType>urn:schemas-upnp-org:service:WANIPConnection:1</serviceType>
            <controlURL>/upnp/control/WANIPConn1</controlURL></service></serviceList></device></root>"""
        assertEquals("Livebox & Co", Ssdp.xmlTag(xml, "friendlyName"))
        val svc = UpnpIgd.findService(xml)!!
        assertEquals("urn:schemas-upnp-org:service:WANIPConnection:1", svc.first)
        assertEquals("http://192.168.1.1:49152/upnp/control/WANIPConn1", UpnpIgd.resolve("http://192.168.1.1:49152/rootDesc.xml", null, svc.second))
        assertEquals("1.2.3.4", Ssdp.xmlTag("<s:Body><u:R><NewExternalIPAddress>1.2.3.4</NewExternalIPAddress></u:R>", "NewExternalIPAddress"))
    }

    @Test fun http() {
        val s = Banner.summarizeHttp("HTTP/1.1 200 OK\r\nServer: lighttpd/1.4\r\n\r\n<html><head><title>Pi-hole</title>")
        assertEquals("HTTP 200 · lighttpd/1.4 · “Pi-hole”", s)
        assertEquals("SSH-2.0-OpenSSH_9.2", Banner.firstLine("SSH-2.0-OpenSSH_9.2\r\n"))
    }

    @Test fun pihole() {
        val net = """{"devices":[{"id":1,"hwaddr":"02:11:22:33:44:55","macVendor":"Samsung","lastQuery":100,
            "ips":[{"ip":"192.168.1.36","name":"tv.lan","lastSeen":200},{"ip":"fe80::1","name":null,"lastSeen":5}]},
            {"id":2,"hwaddr":"ip-192.168.1.99","ips":[{"ip":"192.168.1.99","name":null}]}],"took":0.1}"""
        val devs = Pihole.parseNetwork(net)
        assertEquals(1, devs.size)
        assertEquals("tv.lan", devs[0].name)
        assertEquals(200L, devs[0].lastSeenSec)
        val leases = Pihole.parseLeases("""{"leases":[{"expires":1,"name":"pixel","hwaddr":"02:66:77:88:99:aa","ip":"192.168.1.126","clientid":"x"},{"name":"*","hwaddr":"aa:bb:cc:dd:ee:ff","ip":"192.168.1.36"}]}""")
        val merged = Pihole.merge(devs, leases)
        assertEquals(2, merged.size)
        assertEquals("pixel", merged.first { it.ip == "192.168.1.126" }.name)
        assertEquals("tv.lan", merged.first { it.ip == "192.168.1.36" }.name)
        assertEquals("abc", Pihole.parseSid("""{"session":{"valid":true,"sid":"abc","validity":300}}"""))
        assertNull(Pihole.parseSid("""{"session":{"valid":false,"sid":null}}"""))
    }

    @Test fun stats() {
        val s = Stats.of(listOf(1.0, 3.0, null, 2.0))
        assertEquals(25.0, s.lossPct, 0.01)
        assertEquals(2.0, s.avg!!, 0.01)
        assertEquals(1.5, s.jitter!!, 0.01)
        assertNull(Stats.of(listOf(null)).avg)
    }
}

class ClassifierTest {
    private fun host(last: Int, f: Host.() -> Unit) = Host(InetAddress.getByName("192.168.1.$last") as Inet4Address).apply(f)

    @Test fun kinds() {
        assertEquals(Kind.ROUTER, host(1) { isGateway = true }.kind())
        assertEquals(Kind.PRINTER, host(2) { openPorts += 9100 }.kind())
        assertEquals(Kind.PHONE, host(3) { openPorts += 62078 }.kind())
        assertEquals(Kind.SERVER, host(4) { openPorts += 22 }.kind())
        assertEquals(Kind.TV, host(5) { openPorts += 8009 }.kind())
        assertEquals(Kind.IOT, host(6) { piholeName = "hue-bridge.lan" }.kind())
        assertEquals(Kind.UNKNOWN, host(7) { }.kind())
        val named = host(8) { rdns = "pihole.lan"; piholeName = null }
        assertEquals("pihole", named.name())
        assertNotNull(named.key())
    }
}
