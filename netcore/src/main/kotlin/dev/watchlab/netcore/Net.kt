package dev.watchlab.netcore

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLConnection
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Where sockets come from. On Android every socket is bound to the Wi-Fi [android.net.Network]
 * (see WifiLink), so traffic never leaks out over the phone's Bluetooth proxy on Wear OS.
 * On the JVM (unit tests) [DIRECT] uses plain sockets.
 */
interface NetBinder {
    fun socket(): Socket
    fun datagram(): DatagramSocket
    fun open(url: URL): URLConnection

    fun connect(host: InetAddress, port: Int, timeoutMs: Int): Socket {
        val s = socket()
        try {
            s.connect(InetSocketAddress(host, port), timeoutMs)
            s.soTimeout = timeoutMs.coerceAtLeast(1000)
        } catch (e: Exception) {
            runCatching { s.close() }
            throw e
        }
        return s
    }

    companion object {
        val DIRECT: NetBinder = object : NetBinder {
            override fun socket() = Socket()
            override fun datagram() = DatagramSocket()
            override fun open(url: URL): URLConnection = url.openConnection()
        }
    }
}

enum class PortState { OPEN, CLOSED, FILTERED }

object TcpProbe {
    /** OPEN = accepted, CLOSED = refused (host is up), FILTERED = no answer. RTT in ms. */
    fun probe(net: NetBinder, ip: InetAddress, port: Int, timeoutMs: Int): Pair<PortState, Double> {
        val t0 = System.nanoTime()
        val s = net.socket()
        return try {
            s.connect(InetSocketAddress(ip, port), timeoutMs)
            PortState.OPEN to ms(t0)
        } catch (e: ConnectException) {
            val refused = e.message?.contains("refused", ignoreCase = true) == true
            (if (refused) PortState.CLOSED else PortState.FILTERED) to ms(t0)
        } catch (e: Exception) {
            PortState.FILTERED to ms(t0)
        } finally {
            runCatching { s.close() }
        }
    }

    /** Connect-time samples to a port; null = no answer. Works as a ping substitute. */
    fun rtt(net: NetBinder, ip: InetAddress, port: Int, count: Int, timeoutMs: Int = 1000, gapMs: Long = 150): List<Double?> =
        (0 until count).map { i ->
            if (i > 0) Thread.sleep(gapMs)
            val (st, t) = probe(net, ip, port, timeoutMs)
            if (st == PortState.FILTERED) null else t
        }

    /** First port among [ports] that answers (open or refused), or null. */
    fun answeringPort(net: NetBinder, ip: InetAddress, ports: List<Int>, timeoutMs: Int = 800): Int? =
        ports.firstOrNull { probe(net, ip, it, timeoutMs).first != PortState.FILTERED }

    internal fun ms(t0: Long) = (System.nanoTime() - t0) / 1e6
}

data class Stats(val samples: Int, val ok: Int, val avg: Double?, val min: Double?, val max: Double?, val jitter: Double?) {
    val lossPct: Double get() = if (samples == 0) 0.0 else 100.0 * (samples - ok) / samples

    fun describe(): String = if (avg == null) "no answer" else
        "avg ${fmtMs(avg)} · jitter ${fmtMs(jitter ?: 0.0)} · loss ${lossPct.toInt()}%"

    companion object {
        fun of(v: List<Double?>): Stats {
            val ok = v.filterNotNull()
            if (ok.isEmpty()) return Stats(v.size, 0, null, null, null, null)
            val jitter = if (ok.size < 2) 0.0 else ok.zipWithNext { a, b -> abs(a - b) }.average()
            return Stats(v.size, ok.size, ok.average(), ok.min(), ok.max(), jitter)
        }
    }
}

fun fmtMs(v: Double): String = if (v < 10) "%.1f ms".format(v) else "${v.toInt()} ms"

object Par {
    /** Runs [f] over [items] on [threads] threads; exceptions become null results. */
    fun <T, R> map(items: List<T>, threads: Int, cancel: AtomicBoolean? = null, f: (T) -> R): List<R?> {
        if (items.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(threads.coerceIn(1, items.size))
        try {
            val futures = items.map { item ->
                pool.submit(Callable<R?> { if (cancel?.get() == true) null else runCatching { f(item) }.getOrNull() })
            }
            return futures.map { runCatching { it.get() }.getOrNull() }
        } finally {
            pool.shutdownNow()
        }
    }
}

/** Reads up to [cap] bytes, stopping at EOF, a read timeout, or after [totalMs]. */
fun readCappedBytes(input: InputStream, cap: Int, totalMs: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(4096)
    val deadline = System.currentTimeMillis() + totalMs
    try {
        while (out.size() < cap && System.currentTimeMillis() < deadline) {
            val n = input.read(buf, 0, minOf(buf.size, cap - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
    } catch (_: IOException) {
    }
    return out.toByteArray()
}

fun readCapped(input: InputStream, cap: Int, totalMs: Int): String = String(readCappedBytes(input, cap, totalMs), Charsets.UTF_8)
