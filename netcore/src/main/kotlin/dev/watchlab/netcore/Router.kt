package dev.watchlab.netcore

import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/** Asks the router over UPnP IGD which ports it has opened to the internet. */
class UpnpIgd(private val net: NetBinder) {
    data class Mapping(
        val proto: String, val extPort: Int, val client: String, val intPort: Int,
        val desc: String, val enabled: Boolean, val remoteHost: String, val leaseSec: Long,
    )

    class Report(
        val location: String? = null,
        val friendly: String? = null,
        val model: String? = null,
        val controlUrl: String? = null,
        val serviceType: String? = null,
        val externalIp: String? = null,
        val mappings: List<Mapping> = emptyList(),
        val error: String? = null,
    ) {
        val upnpOn: Boolean get() = controlUrl != null
    }

    fun audit(gateway: InetAddress?, timeoutMs: Int = 3000): Report {
        val ssdp = Ssdp(net)
        var hits = ssdp.search("urn:schemas-upnp-org:device:InternetGatewayDevice:1", timeoutMs)
        if (hits.none { it.second["LOCATION"] != null }) {
            hits = ssdp.search("ssdp:all", timeoutMs).filter { (_, h) ->
                listOf("ST", "USN", "NT").any { h[it]?.contains("InternetGatewayDevice", true) == true || h[it]?.contains("WANIPConnection", true) == true }
            }
        }
        val hit = hits.sortedByDescending { it.first == gateway }.firstOrNull { it.second["LOCATION"] != null }
            ?: return Report(error = "No UPnP gateway answered. UPnP is probably off, which is the safer setting.")
        val loc = hit.second["LOCATION"]!!
        val xml = ssdp.fetch(loc) ?: return Report(location = loc, error = "The router answered but its UPnP description couldn't be read.")
        val friendly = Ssdp.xmlTag(xml, "friendlyName")
        val model = Ssdp.xmlTag(xml, "modelName")
        val svc = findService(xml)
            ?: return Report(loc, friendly, model, error = "The router has UPnP, but no port-forwarding service.")
        val control = resolve(loc, Ssdp.xmlTag(xml, "URLBase"), svc.second)
        val ext = soap(control, svc.first, "GetExternalIPAddress", emptyMap())?.let { Ssdp.xmlTag(it, "NewExternalIPAddress") }
        val maps = mutableListOf<Mapping>()
        for (i in 0 until 128) {
            val r = soap(control, svc.first, "GetGenericPortMappingEntry", mapOf("NewPortMappingIndex" to "$i")) ?: break
            fun t(tag: String) = Ssdp.xmlTag(r, tag) ?: ""
            maps += Mapping(
                proto = t("NewProtocol"), extPort = t("NewExternalPort").toIntOrNull() ?: 0,
                client = t("NewInternalClient"), intPort = t("NewInternalPort").toIntOrNull() ?: 0,
                desc = t("NewPortMappingDescription"), enabled = t("NewEnabled") != "0",
                remoteHost = t("NewRemoteHost"), leaseSec = t("NewLeaseDuration").toLongOrNull() ?: 0,
            )
        }
        return Report(loc, friendly, model, control, svc.first, ext, maps, null)
    }

    fun soap(url: String, service: String, action: String, args: Map<String, String>): String? = runCatching {
        val inner = args.entries.joinToString("") { "<${it.key}>${it.value}</${it.key}>" }
        val body = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" """ +
            """s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:$action xmlns:u="$service">$inner</u:$action></s:Body></s:Envelope>"""
        val c = net.open(URL(url)) as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 2500
        c.readTimeout = 2500
        c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
        c.setRequestProperty("SOAPAction", "\"$service#$action\"")
        val bytes = body.toByteArray()
        c.setFixedLengthStreamingMode(bytes.size)
        c.outputStream.use { it.write(bytes) }
        if (c.responseCode != 200) {
            runCatching { c.errorStream?.close() }
            null
        } else c.inputStream.use { readCapped(it, 65536, 3000) }
    }.getOrNull()

    companion object {
        /** (serviceType, controlURL) of the WAN connection service. */
        fun findService(xml: String): Pair<String, String>? {
            val blocks = Regex("<service>(.*?)</service>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).findAll(xml)
            for (m in blocks) {
                val body = m.groupValues[1]
                val type = Ssdp.xmlTag(body, "serviceType") ?: continue
                if (type.contains("WANIPConnection") || type.contains("WANPPPConnection")) {
                    val ctl = Ssdp.xmlTag(body, "controlURL") ?: continue
                    return type to ctl
                }
            }
            return null
        }

        fun resolve(location: String, base: String?, path: String): String =
            URL(URL(base?.takeIf { it.isNotBlank() } ?: location), path).toString()
    }
}
