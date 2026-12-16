package dev.watchlab.netcore

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * Minimal iperf3 client (TCP, one stream) speaking the iperf3 control protocol,
 * so the phone/watch can test against the iperf3 server already running in the home lab.
 */
class Iperf3(private val net: NetBinder) {
    class Result(val mbps: Double, val bytes: Long, val seconds: Double)
    class Iperf3Exception(msg: String) : Exception(msg)

    fun run(
        host: InetAddress,
        port: Int = 5201,
        seconds: Int = 5,
        reverse: Boolean = false,
        cancel: AtomicBoolean = AtomicBoolean(false),
        onProgress: (Double) -> Unit = {},
    ): Result {
        val cookie = makeCookie()
        net.connect(host, port, 3000).use { ctrl ->
            ctrl.soTimeout = (seconds + 10) * 1000
            ctrl.tcpNoDelay = true
            val cin = DataInputStream(BufferedInputStream(ctrl.getInputStream()))
            val cout = DataOutputStream(ctrl.getOutputStream())
            cout.write(cookie); cout.flush()
            expect(cin, PARAM_EXCHANGE)
            sendJson(cout, params(seconds, reverse))
            expect(cin, CREATE_STREAMS)
            val data = net.connect(host, port, 3000)
            try {
                data.getOutputStream().write(cookie); data.getOutputStream().flush()
                expect(cin, TEST_START)
                expect(cin, TEST_RUNNING)
                val t0 = System.nanoTime()
                val end = t0 + seconds * 1_000_000_000L
                var bytes = 0L
                var lastReport = t0
                val buf = ByteArray(128 * 1024)
                if (reverse) {
                    data.soTimeout = 1000
                    val ins = data.getInputStream()
                    while (System.nanoTime() < end && !cancel.get()) {
                        val n = try { ins.read(buf) } catch (_: SocketTimeoutException) { 0 }
                        if (n < 0) break
                        bytes += n
                        val now = System.nanoTime()
                        if (now - lastReport > 500_000_000L) { lastReport = now; onProgress(bytes * 8 / ((now - t0) / 1e9) / 1e6) }
                    }
                } else {
                    Random.nextBytes(buf)
                    val os = data.getOutputStream()
                    while (System.nanoTime() < end && !cancel.get()) {
                        os.write(buf)
                        bytes += buf.size
                        val now = System.nanoTime()
                        if (now - lastReport > 500_000_000L) { lastReport = now; onProgress(bytes * 8 / ((now - t0) / 1e9) / 1e6) }
                    }
                }
                val elapsed = (System.nanoTime() - t0) / 1e9
                cout.writeByte(TEST_END); cout.flush()
                if (reverse) Thread {
                    runCatching {
                        data.soTimeout = 3000
                        val b = ByteArray(65536)
                        val i = data.getInputStream()
                        while (i.read(b) >= 0) { }
                    }
                }.apply { isDaemon = true; start() }
                expect(cin, EXCHANGE_RESULTS)
                sendJson(cout, results(bytes, elapsed))
                val serverJson = readJson(cin)
                val serverBytes = runCatching {
                    JSONObject(serverJson).getJSONArray("streams").getJSONObject(0).getLong("bytes")
                }.getOrNull()
                runCatching {
                    expect(cin, DISPLAY_RESULTS)
                    cout.writeByte(IPERF_DONE); cout.flush()
                }
                // Count what the receiving side got: us when downloading, the server when uploading.
                val received = if (reverse) bytes else (serverBytes ?: bytes)
                return Result(received * 8 / elapsed / 1e6, received, elapsed)
            } finally {
                runCatching { data.close() }
            }
        }
    }

    private fun expect(cin: DataInputStream, want: Int) {
        val s = cin.readByte().toInt()
        when {
            s == want -> return
            s == ACCESS_DENIED -> throw Iperf3Exception("iperf3 server is busy with another test")
            s == SERVER_ERROR -> throw Iperf3Exception("iperf3 server error")
            s == SERVER_TERMINATE -> throw Iperf3Exception("iperf3 server stopped the test")
            else -> throw Iperf3Exception("Unexpected iperf3 state $s (wanted $want)")
        }
    }

    private fun sendJson(out: DataOutputStream, json: String) {
        val b = json.toByteArray()
        out.writeInt(b.size); out.write(b); out.flush()
    }

    private fun readJson(cin: DataInputStream): String {
        val n = cin.readInt()
        if (n < 0 || n > 1_000_000) throw Iperf3Exception("Bad results length $n")
        val b = ByteArray(n)
        cin.readFully(b)
        return String(b)
    }

    companion object {
        const val TEST_START = 1
        const val TEST_RUNNING = 2
        const val TEST_END = 4
        const val PARAM_EXCHANGE = 9
        const val CREATE_STREAMS = 10
        const val SERVER_TERMINATE = 11
        const val EXCHANGE_RESULTS = 13
        const val DISPLAY_RESULTS = 14
        const val IPERF_DONE = 16
        const val ACCESS_DENIED = -1
        const val SERVER_ERROR = -2

        fun makeCookie(): ByteArray {
            val chars = "abcdefghijklmnopqrstuvwxyz234567"
            return ByteArray(37) { i -> if (i == 36) 0 else chars[Random.nextInt(chars.length)].code.toByte() }
        }

        fun params(seconds: Int, reverse: Boolean): String =
            "{\"tcp\":true,\"omit\":0,\"time\":$seconds,\"num\":0,\"blockcount\":0,\"parallel\":1,\"len\":131072," +
                "\"pacing_timer\":1000,\"client_version\":\"3.16\"" + (if (reverse) ",\"reverse\":true" else "") + "}"

        fun results(bytes: Long, elapsed: Double): String =
            "{\"cpu_util_total\":0,\"cpu_util_user\":0,\"cpu_util_system\":0,\"sender_has_retransmits\":0," +
                "\"congestion_used\":\"cubic\",\"streams\":[{\"id\":1,\"bytes\":$bytes,\"retransmits\":0,\"jitter\":0," +
                "\"errors\":0,\"omitted_errors\":0,\"packets\":0,\"omitted_packets\":0,\"start_time\":0,\"end_time\":$elapsed}]}"
    }
}

/** Internet speed test against Cloudflare's public speed endpoints. */
object HttpSpeed {
    private const val DOWN = "https://speed.cloudflare.com/__down?bytes="
    private const val UP = "https://speed.cloudflare.com/__up"

    fun download(net: NetBinder, bytes: Long = 25_000_000, maxSeconds: Double = 8.0, cancel: AtomicBoolean = AtomicBoolean(false), onProgress: (Double) -> Unit = {}): Double {
        val c = net.open(URL(DOWN + bytes)) as HttpURLConnection
        c.connectTimeout = 5000
        c.readTimeout = 5000
        c.inputStream.use { ins ->
            val buf = ByteArray(64 * 1024)
            var total = 0L
            var t0 = 0L
            var last = 0L
            var elapsed = 0.0
            while (!cancel.get()) {
                val n = ins.read(buf)
                if (n < 0) break
                val now = System.nanoTime()
                if (t0 == 0L) { t0 = now; last = now; continue }
                total += n
                elapsed = (now - t0) / 1e9
                if (now - last > 300_000_000L) { last = now; onProgress(total * 8 / elapsed / 1e6) }
                if (elapsed > maxSeconds) break
            }
            return if (elapsed > 0) total * 8 / elapsed / 1e6 else 0.0
        }
    }

    fun upload(net: NetBinder, bytes: Long = 10_000_000, maxSeconds: Double = 6.0, cancel: AtomicBoolean = AtomicBoolean(false), onProgress: (Double) -> Unit = {}): Double {
        val c = net.open(URL(UP)) as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 5000
        c.readTimeout = 10000
        c.setChunkedStreamingMode(64 * 1024)
        c.setRequestProperty("Content-Type", "application/octet-stream")
        val buf = Random.nextBytes(64 * 1024)
        var sent = 0L
        val t0 = System.nanoTime()
        var last = t0
        c.outputStream.use { os ->
            while (sent < bytes && !cancel.get()) {
                os.write(buf)
                sent += buf.size
                val now = System.nanoTime()
                val el = (now - t0) / 1e9
                if (now - last > 300_000_000L) { last = now; onProgress(sent * 8 / el / 1e6) }
                if (el > maxSeconds) break
            }
        }
        runCatching { c.responseCode }
        val elapsed = (System.nanoTime() - t0) / 1e9
        return sent * 8 / elapsed / 1e6
    }
}
