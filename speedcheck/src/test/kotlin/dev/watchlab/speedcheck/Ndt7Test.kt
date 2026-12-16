package dev.watchlab.speedcheck

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class Ndt7Test {
    @Test fun parseLocate() {
        val t = Ndt7.parseLocate(
            """{"results":[{"machine":"mlab1-mad07.mlab-oti.measurement-lab.org","location":{"city":"Madrid","country":"ES"},
            "urls":{"wss:///ndt/v7/download":"wss://d.example/ndt/v7/download?access_token=x","wss:///ndt/v7/upload":"wss://d.example/ndt/v7/upload?access_token=y"}}]}"""
        )
        assertEquals("Madrid, ES", t.place)
        assertTrue(t.uploadUrl.endsWith("token=y"))
    }

    /** Live test against M-Lab. Runs only with NETAPPS_LAN=1 (needs internet). */
    @Test fun liveSpeedTest() {
        assumeTrue(System.getenv("NETAPPS_LAN") == "1")
        val client = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
        val ndt = Ndt7(client)
        val t = ndt.locate()
        println("server: ${t.machine} (${t.place})")
        val down = ndt.download(t, AtomicBoolean(false)) {}
        println("download: %.1f Mbit/s, min RTT %s ms, %.1fs".format(down.mbps, down.minRttMs, down.seconds))
        val up = ndt.upload(t, AtomicBoolean(false)) {}
        println("upload: %.1f Mbit/s, min RTT %s ms".format(up.mbps, up.minRttMs))
        assertTrue(down.mbps > 1 && up.mbps > 1)
    }
}
