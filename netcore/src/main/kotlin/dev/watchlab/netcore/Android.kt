package dev.watchlab.netcore

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import java.io.FileDescriptor
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.net.URLConnection
import java.nio.ByteBuffer

/** A Wi-Fi network held up by [WifiKeeper]; every socket it makes is bound to Wi-Fi. */
class WifiLink(val network: Network, val lp: LinkProperties?) : NetBinder {
    private val v4: LinkAddress? get() = lp?.linkAddresses?.firstOrNull { it.address is Inet4Address }
    val ifName: String? get() = lp?.interfaceName
    val ip: Inet4Address? get() = v4?.address as? Inet4Address
    val prefix: Int get() = v4?.prefixLength ?: 24
    val gateway: Inet4Address? get() = lp?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway as? Inet4Address
    val dns: List<InetAddress> get() = lp?.dnsServers ?: emptyList()
    val dns4: InetAddress? get() = dns.firstOrNull { it is Inet4Address } ?: dns.firstOrNull()
    val broadcast: InetAddress get() = ip?.let { Subnet.broadcast(it, prefix) } ?: InetAddress.getByName("255.255.255.255")

    override fun socket(): Socket = Socket().also { network.bindSocket(it) }
    override fun datagram(): DatagramSocket = DatagramSocket().also { network.bindSocket(it) }
    override fun open(url: URL): URLConnection = network.openConnection(url)
}

/**
 * Asks Android to bring up and keep Wi-Fi while an app is on screen. On Wear OS the watch normally
 * routes traffic over the phone's Bluetooth link and may switch Wi-Fi off entirely; without this
 * request, LAN scans would silently go nowhere.
 */
class WifiKeeper(ctx: Context) {
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private var cb: ConnectivityManager.NetworkCallback? = null

    @Volatile
    var link: WifiLink? = null
        private set

    fun acquire(timeoutMs: Int = 30000, onResult: (WifiLink?, String?) -> Unit) {
        link?.let { if (it.ip != null && cb != null) { onResult(it, null); return } }
        release()
        var delivered = false
        fun deliver(l: WifiLink?, err: String?) = Ui.ui {
            if (!delivered) { delivered = true; onResult(l, err) }
        }
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val c = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val l = WifiLink(network, cm.getLinkProperties(network))
                link = l
                if (l.ip != null) deliver(l, null)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val l = WifiLink(network, linkProperties)
                link = l
                if (l.ip != null) deliver(l, null)
            }

            override fun onLost(network: Network) {
                if (link?.network == network) link = null
            }

            override fun onUnavailable() {
                deliver(null, "Wi-Fi didn't connect. Turn Wi-Fi on, join your network, then try again.")
            }
        }
        cb = c
        try {
            cm.requestNetwork(req, c, timeoutMs)
        } catch (e: Exception) {
            cb = null
            deliver(null, "Couldn't request Wi-Fi: ${e.message}")
        }
    }

    fun release() {
        cb?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        cb = null
        link = null
    }
}

/**
 * Unprivileged ICMP echo through an Android "ping socket" (SOCK_DGRAM/IPPROTO_ICMP), bound to the
 * Wi-Fi network. Returns null if the platform refuses the socket; callers then fall back to TCP.
 */
object Icmp {
    private const val TAG = "Icmp"

    private fun open(link: WifiLink?): FileDescriptor? = try {
        val fd = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_DGRAM, OsConstants.IPPROTO_ICMP)
        try {
            link?.network?.bindSocket(fd)
        } catch (e: Exception) {
            Log.w(TAG, "bindSocket failed, using default route", e)
        }
        fd
    } catch (e: ErrnoException) {
        Log.w(TAG, "ICMP socket unavailable: ${e.message}")
        null
    }

    private fun echo(seq: Int, ip: Inet4Address): ByteArray {
        val b = ByteBuffer.allocate(20)
        b.put(8); b.put(0); b.putShort(0); b.putShort(0); b.putShort(seq.toShort())
        b.put(ip.address)
        b.putLong(System.nanoTime())
        val a = b.array()
        var sum = 0
        for (i in a.indices step 2) sum += ((a[i].toInt() and 255) shl 8) or (a[i + 1].toInt() and 255)
        while ((sum shr 16) != 0) sum = (sum and 0xFFFF) + (sum shr 16)
        val cs = sum.inv() and 0xFFFF
        a[2] = (cs shr 8).toByte(); a[3] = cs.toByte()
        return a
    }

    private fun receive(fd: FileDescriptor, waitMs: Int, onReply: (key: Int, rttMs: Double) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + waitMs
        val buf = ByteArray(512)
        while (true) {
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return
            val pfd = StructPollfd().apply { this.fd = fd; events = OsConstants.POLLIN.toShort() }
            val n = try {
                Os.poll(arrayOf(pfd), left.toInt())
            } catch (e: ErrnoException) {
                if (e.errno == OsConstants.EINTR) continue else return
            }
            if (n <= 0) return
            val len = try {
                Os.recvfrom(fd, buf, 0, buf.size, 0, null)
            } catch (e: ErrnoException) {
                continue
            }
            if (len >= 20 && buf[0].toInt() == 0) {
                val bb = ByteBuffer.wrap(buf, 8, 12)
                val key = bb.int
                val sent = bb.long
                if (onReply(key, (System.nanoTime() - sent) / 1e6)) return
            }
        }
    }

    /** Pings every target (two rounds); returns responders with RTT, or null if ICMP is unavailable. */
    fun sweep(link: WifiLink?, targets: List<Inet4Address>, waitMs: Int = 1200, rounds: Int = 2): Map<Inet4Address, Double>? {
        val fd = open(link) ?: return null
        try {
            val res = HashMap<Inet4Address, Double>()
            val byKey = targets.associateBy { Subnet.toInt(it) }
            repeat(rounds) { round ->
                targets.forEachIndexed { i, ip ->
                    if (ip !in res) {
                        val pkt = echo(i + round * 1024, ip)
                        try {
                            Os.sendto(fd, pkt, 0, pkt.size, 0, ip, 0)
                        } catch (_: ErrnoException) {
                        }
                        if (i % 32 == 31) Thread.sleep(2)
                    }
                }
                receive(fd, waitMs) { key, rtt -> byKey[key]?.let { res.putIfAbsent(it, rtt) }; false }
            }
            return res
        } finally {
            runCatching { Os.close(fd) }
        }
    }

    /** Several pings to one host; null entries are lost packets. Null result = ICMP unavailable. */
    fun ping(link: WifiLink?, ip: Inet4Address, count: Int = 5, gapMs: Long = 200, timeoutMs: Int = 1000): List<Double?>? {
        val fd = open(link) ?: return null
        try {
            val key = Subnet.toInt(ip)
            return (0 until count).map { i ->
                if (i > 0) Thread.sleep(gapMs)
                val pkt = echo(i, ip)
                try {
                    Os.sendto(fd, pkt, 0, pkt.size, 0, ip, 0)
                } catch (e: ErrnoException) {
                    return@map null
                }
                var got: Double? = null
                receive(fd, timeoutMs) { k, rtt -> if (k == key) { got = rtt; true } else false }
                got
            }
        } finally {
            runCatching { Os.close(fd) }
        }
    }
}

object Perms {
    fun wifiScan(): Array<String> = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
    }.toTypedArray()

    fun missing(ctx: Context, perms: Array<String>): List<String> =
        perms.filter { ctx.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    fun hasFineLocation(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun locationOn(ctx: Context): Boolean = ctx.getSystemService(LocationManager::class.java)?.isLocationEnabled ?: true
}

/** Small SharedPreferences wrapper. */
class Store(ctx: Context, name: String = "netapps") {
    private val p = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
    fun str(k: String, d: String? = null): String? = p.getString(k, d)
    fun put(k: String, v: String?) = p.edit().putString(k, v).apply()
    fun bool(k: String, d: Boolean = false) = p.getBoolean(k, d)
    fun put(k: String, v: Boolean) = p.edit().putBoolean(k, v).apply()
    fun long(k: String, d: Long = 0) = p.getLong(k, d)
    fun put(k: String, v: Long) = p.edit().putLong(k, v).apply()
    fun set(k: String): Set<String> = p.getStringSet(k, emptySet()) ?: emptySet()
    fun put(k: String, v: Set<String>) = p.edit().putStringSet(k, HashSet(v)).apply()
    fun keys(prefix: String): List<String> = p.all.keys.filter { it.startsWith(prefix) }
}

/** Last result an app wants its tile/complication to show. */
object TileCache {
    data class Data(val title: String, val value: String, val sub: String, val color: Int, val time: Long)

    fun put(ctx: Context, title: String, value: String, sub: String, color: Int) {
        val s = Store(ctx, "tile")
        s.put("title", title); s.put("value", value); s.put("sub", sub)
        s.put("color", color.toLong()); s.put("time", System.currentTimeMillis())
    }

    fun get(ctx: Context): Data? {
        val s = Store(ctx, "tile")
        val v = s.str("value") ?: return null
        return Data(s.str("title") ?: "", v, s.str("sub") ?: "", s.long("color", 0xFFFFFFFF).toInt(), s.long("time"))
    }
}
