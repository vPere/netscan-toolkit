package dev.watchlab.speedcheck

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * M-Lab NDT7 client (https://www.measurementlab.net/tests/ndt/ndt7/): the nearest server comes
 * from the Locate API, then a 10 s WebSocket download and a 10 s upload.
 */
class Ndt7(private val client: OkHttpClient) {
    class Target(val machine: String, val city: String?, val country: String?, val downloadUrl: String, val uploadUrl: String) {
        val place: String get() = listOfNotNull(city, country).joinToString(", ").ifEmpty { machine }
    }

    class Result(val mbps: Double, val minRttMs: Double?, val seconds: Double)

    fun locate(): Target {
        val req = Request.Builder().url("$LOCATE?client_name=$CLIENT_NAME&client_version=$CLIENT_VERSION").build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("M-Lab locate failed: HTTP ${r.code}")
            return parseLocate(r.body?.string() ?: throw IOException("Empty locate reply"))
        }
    }

    /** Download: count everything the server sends; latency is the server's TCP MinRTT. */
    fun download(t: Target, cancel: AtomicBoolean, onProgress: (Double) -> Unit): Result {
        val done = CountDownLatch(1)
        val st = State()
        val ws = client.newWebSocket(request(t.downloadUrl), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { st.t0 = System.nanoTime() }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = st.count(bytes.size.toLong(), onProgress)
            override fun onMessage(webSocket: WebSocket, text: String) {
                st.count(text.length.toLong(), onProgress)
                tcpInfo(text)?.let { st.rtt(it) }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); done.countDown() }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = done.countDown()
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { st.error = t; done.countDown() }
        })
        waitFor(done, cancel, ws)
        if (st.bytes == 0L) throw st.error ?: IOException("No data from the server")
        val secs = (st.last - st.t0) / 1e9
        return Result(st.bytes * 8 / secs / 1e6, st.minRtt, secs)
    }

    /** Upload: send growing binary messages; the speed comes from the server's own byte count. */
    fun upload(t: Target, cancel: AtomicBoolean, onProgress: (Double) -> Unit): Result {
        val done = CountDownLatch(1)
        val st = State()
        val closed = AtomicBoolean(false)
        val ws = client.newWebSocket(request(t.uploadUrl), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                st.t0 = System.nanoTime()
                Thread { sendLoop(webSocket, st, closed, cancel, onProgress) }.apply { isDaemon = true; start() }
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val ti = tcpInfo(text) ?: return
                st.rtt(ti)
                val received = ti.optLong("BytesReceived", -1)
                val elapsedUs = ti.optLong("ElapsedTime", -1)
                if (received > 0 && elapsedUs > 0) {
                    st.serverMbps = received * 8.0 / elapsedUs
                    onProgress(st.serverMbps!!)
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { closed.set(true); webSocket.close(1000, null); done.countDown() }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.set(true); done.countDown() }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { closed.set(true); st.error = t; done.countDown() }
        })
        waitFor(done, cancel, ws)
        closed.set(true)
        val secs = (System.nanoTime() - st.t0) / 1e9
        val mbps = st.serverMbps ?: if (st.bytes > 0) st.bytes * 8 / secs / 1e6 else throw st.error ?: IOException("Upload failed")
        return Result(mbps, st.minRtt, secs)
    }

    private fun sendLoop(ws: WebSocket, st: State, closed: AtomicBoolean, cancel: AtomicBoolean, onProgress: (Double) -> Unit) {
        var size = 1 shl 13
        var payload = Random.nextBytes(size).toByteString()
        while (!closed.get() && !cancel.get() && System.nanoTime() - st.t0 < DURATION_NS) {
            if (ws.queueSize() > MAX_QUEUE) { Thread.sleep(5); continue }
            if (!ws.send(payload)) break
            st.bytes += size
            // NDT7 spec: grow the message once 16x its size has been sent, up to 1 MiB.
            if (size < (1 shl 20) && st.bytes >= 16L * size) {
                size *= 2
                payload = Random.nextBytes(size).toByteString()
            }
            if (st.serverMbps == null) st.count(0, onProgress)
        }
        runCatching { ws.close(1000, null) }
    }

    private fun waitFor(done: CountDownLatch, cancel: AtomicBoolean, ws: WebSocket) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (!done.await(200, TimeUnit.MILLISECONDS)) {
            if (cancel.get() || System.nanoTime() > deadline) { ws.cancel(); break }
        }
    }

    private class State {
        @Volatile var t0 = 0L
        @Volatile var last = 0L
        @Volatile var bytes = 0L
        @Volatile var minRtt: Double? = null
        @Volatile var serverMbps: Double? = null
        @Volatile var error: Throwable? = null
        private var lastReport = 0L

        fun count(n: Long, onProgress: (Double) -> Unit) {
            bytes += n
            val now = System.nanoTime()
            last = now
            if (now - lastReport > 250_000_000L && now > t0 && t0 > 0) {
                lastReport = now
                onProgress(bytes * 8 / ((now - t0) / 1e9) / 1e6)
            }
        }

        fun rtt(ti: JSONObject) {
            val us = ti.optLong("MinRTT", -1)
            if (us > 0) minRtt = us / 1000.0
        }
    }

    companion object {
        const val PROTOCOL = "net.measurementlab.ndt.v7"
        const val LOCATE = "https://locate.measurementlab.net/v2/nearest/ndt/ndt7"
        const val CLIENT_NAME = "netscan-speedcheck"
        const val CLIENT_VERSION = "0.1"
        private const val DURATION_NS = 10_000_000_000L
        private const val MAX_QUEUE = 4L shl 20

        fun request(url: String): Request = Request.Builder().url(url).header("Sec-WebSocket-Protocol", PROTOCOL).build()

        fun tcpInfo(text: String): JSONObject? = runCatching { JSONObject(text).optJSONObject("TCPInfo") }.getOrNull()

        fun parseLocate(json: String): Target {
            val r = JSONObject(json).getJSONArray("results").getJSONObject(0)
            val urls = r.getJSONObject("urls")
            val loc = r.optJSONObject("location")
            return Target(
                machine = r.optString("machine"),
                city = loc?.optString("city")?.ifBlank { null },
                country = loc?.optString("country")?.ifBlank { null },
                downloadUrl = urls.getString("wss:///ndt/v7/download"),
                uploadUrl = urls.getString("wss:///ndt/v7/upload"),
            )
        }
    }
}
