package dev.watchlab.netcore

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import kotlin.random.Random

object Subnet {
    fun toInt(a: InetAddress): Int {
        val b = a.address
        return ((b[0].toInt() and 255) shl 24) or ((b[1].toInt() and 255) shl 16) or
            ((b[2].toInt() and 255) shl 8) or (b[3].toInt() and 255)
    }

    fun fromInt(i: Int): Inet4Address = InetAddress.getByAddress(
        byteArrayOf((i ushr 24).toByte(), (i ushr 16).toByte(), (i ushr 8).toByte(), i.toByte())
    ) as Inet4Address

    private fun mask(prefix: Int): Int = if (prefix <= 0) 0 else (-1 shl (32 - prefix.coerceAtMost(32)))

    /** Hosts to scan: the device's own /24 at most (bigger subnets would take far too long). Includes self. */
    fun hosts(self: Inet4Address, prefix: Int): List<Inet4Address> {
        val p = prefix.coerceIn(24, 30)
        val net = toInt(self) and mask(p)
        val size = 1 shl (32 - p)
        return (1 until size - 1).map { fromInt(net + it) }
    }

    fun broadcast(self: Inet4Address, prefix: Int): Inet4Address {
        val m = mask(prefix.coerceIn(8, 30))
        return fromInt((toInt(self) and m) or m.inv())
    }

    fun contains(self: Inet4Address, prefix: Int, ip: InetAddress): Boolean {
        if (ip !is Inet4Address) return false
        val m = mask(prefix.coerceIn(8, 32))
        return (toInt(self) and m) == (toInt(ip) and m)
    }

    fun ptrName(ip: Inet4Address): String =
        ip.address.reversed().joinToString(".") { (it.toInt() and 255).toString() } + ".in-addr.arpa"

    fun sortKey(ip: InetAddress): Long = toInt(ip).toLong() and 0xFFFFFFFFL
}

/** Minimal DNS message codec: enough for unicast DNS, mDNS and PTR lookups. */
object Dns {
    const val A = 1
    const val PTR = 12
    const val TXT = 16
    const val AAAA = 28
    const val SRV = 33

    class Record(
        val name: String,
        val type: Int,
        val ttl: Long,
        val target: String? = null,
        val addr: InetAddress? = null,
        val port: Int = 0,
        val txt: List<String> = emptyList(),
    )

    class Message(val id: Int, val flags: Int, val questions: List<Pair<String, Int>>, val answers: List<Record>, val extra: List<Record>) {
        val rcode: Int get() = flags and 0xF
        val isResponse: Boolean get() = (flags and 0x8000) != 0
        val all: List<Record> get() = answers + extra
    }

    fun query(id: Int, questions: List<Pair<String, Int>>, recursion: Boolean = true, unicastResponse: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) {
            out.write((v ushr 8) and 255); out.write(v and 255)
        }
        u16(id); u16(if (recursion) 0x0100 else 0); u16(questions.size); u16(0); u16(0); u16(0)
        for ((name, type) in questions) {
            writeName(out, name)
            u16(type)
            u16(if (unicastResponse) 0x8001 else 1)
        }
        return out.toByteArray()
    }

    fun writeName(out: ByteArrayOutputStream, name: String) {
        for (label in name.trimEnd('.').split('.')) {
            if (label.isEmpty()) continue
            val b = label.toByteArray(Charsets.UTF_8)
            out.write(b.size); out.write(b)
        }
        out.write(0)
    }

    fun parse(buf: ByteArray, len: Int = buf.size): Message {
        val r = Reader(buf, len)
        val id = r.u16(); val flags = r.u16()
        val qd = r.u16(); val an = r.u16(); val ns = r.u16(); val ar = r.u16()
        val qs = (0 until qd).map {
            val n = r.name(); val t = r.u16(); r.u16(); n to t
        }
        fun rr(): Record {
            val name = r.name(); val type = r.u16(); r.u16()
            val ttl = r.u32(); val rdlen = r.u16()
            val start = r.pos; val end = start + rdlen
            if (end > len) throw IllegalArgumentException("truncated record")
            val rec = when (type) {
                A, AAAA -> if (rdlen == 4 || rdlen == 16) Record(name, type, ttl, addr = InetAddress.getByAddress(buf.copyOfRange(start, end))) else Record(name, type, ttl)
                PTR -> Record(name, type, ttl, target = r.name())
                SRV -> {
                    r.u16(); r.u16(); val port = r.u16()
                    Record(name, type, ttl, target = r.name(), port = port)
                }
                TXT -> {
                    val list = mutableListOf<String>()
                    var p = start
                    while (p < end) {
                        val l = buf[p].toInt() and 255; p++
                        if (p + l > end) break
                        if (l > 0) list += String(buf, p, l, Charsets.UTF_8)
                        p += l
                    }
                    Record(name, type, ttl, txt = list)
                }
                else -> Record(name, type, ttl)
            }
            r.pos = end
            return rec
        }
        val answers = (0 until an).map { rr() }
        val auth = (0 until ns).map { rr() }
        val add = (0 until ar).map { rr() }
        return Message(id, flags, qs, answers, auth + add)
    }

    private class Reader(val b: ByteArray, val len: Int) {
        var pos = 0
        fun u8(): Int {
            if (pos >= len) throw IllegalArgumentException("short message")
            return b[pos++].toInt() and 255
        }
        fun u16(): Int = (u8() shl 8) or u8()
        fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()
        fun name(): String {
            val labels = mutableListOf<String>()
            var p = pos
            var jumped = false
            var hops = 0
            while (true) {
                if (p >= len) throw IllegalArgumentException("bad name")
                val l = b[p].toInt() and 255
                when {
                    l == 0 -> { p++; break }
                    (l and 0xC0) == 0xC0 -> {
                        if (p + 1 >= len) throw IllegalArgumentException("bad pointer")
                        val ptr = ((l and 0x3F) shl 8) or (b[p + 1].toInt() and 255)
                        if (!jumped) pos = p + 2
                        jumped = true
                        p = ptr
                        if (++hops > 40) throw IllegalArgumentException("pointer loop")
                    }
                    else -> {
                        if (p + 1 + l > len) throw IllegalArgumentException("bad label")
                        labels += String(b, p + 1, l, Charsets.UTF_8)
                        p += 1 + l
                    }
                }
            }
            if (!jumped) pos = p
            return labels.joinToString(".")
        }
    }
}

/** Plain UDP DNS client that goes through a [NetBinder] (so it uses the Wi-Fi network's resolver). */
class DnsClient(private val net: NetBinder) {
    class Answer(val message: Dns.Message, val ms: Double) {
        val addresses: List<InetAddress> get() = message.answers.mapNotNull { it.addr }
    }

    fun query(server: InetAddress, name: String, type: Int, timeoutMs: Int = 1500, port: Int = 53): Answer? {
        val id = Random.nextInt(0x10000)
        val q = Dns.query(id, listOf(name to type))
        net.datagram().use { s ->
            s.soTimeout = timeoutMs
            val t0 = System.nanoTime()
            s.send(DatagramPacket(q, q.size, server, port))
            val buf = ByteArray(1500)
            val deadline = t0 + timeoutMs * 1_000_000L
            while (System.nanoTime() < deadline) {
                val p = DatagramPacket(buf, buf.size)
                try {
                    s.receive(p)
                } catch (e: SocketTimeoutException) {
                    return null
                }
                val m = runCatching { Dns.parse(buf, p.length) }.getOrNull() ?: continue
                if (m.id == id && m.isResponse) return Answer(m, (System.nanoTime() - t0) / 1e6)
            }
        }
        return null
    }

    fun reverse(server: InetAddress, ip: Inet4Address, timeoutMs: Int = 1200): String? =
        query(server, Subnet.ptrName(ip), Dns.PTR, timeoutMs)?.message?.answers
            ?.firstOrNull { it.type == Dns.PTR }?.target?.ifBlank { null }

    companion object {
        /** A blocked answer: NXDOMAIN, no addresses, or a sinkhole address (0.0.0.0 / ::). */
        fun isBlocked(a: Answer): Boolean {
            if (a.message.rcode == 3) return true
            val addrs = a.addresses
            return addrs.isEmpty() || addrs.all { it.isAnyLocalAddress }
        }

        /** Ad/tracker domains on common Pi-hole blocklists (and not in the DAZN allowlist group). */
        val BLOCK_TEST = listOf("ads.pubmatic.com", "adservice.google.com", "analytics.tiktok.com")
    }
}
