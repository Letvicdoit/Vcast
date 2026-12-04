package com.vcast.tv.dlna

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * A faithful Kotlin port of the OBS plugin's DLNA sender (src/dlna.cpp + src/http-client.cpp):
 * same M-SEARCH datagrams, same LOCATION parsing, same description walk, same SOAP bodies and
 * headers byte for byte. Used to prove the renderer works with what OBS really sends.
 */
class ObsDlnaClient {
    data class Device(
        var udn: String = "",
        var name: String = "",
        var manufacturer: String = "",
        var model: String = "",
        var location: String = "",
        var ip: String = "",
        var controlUrl: String = "",
        var serviceType: String = "",
    ) {
        val valid: Boolean get() = controlUrl.isNotEmpty()
    }

    class HttpResponse(val status: Int, val headers: Map<String, String>, val body: String)

    // ------------------------------------------------------------------ http-client.cpp

    data class Url(val host: String, val port: Int, val path: String)

    fun parseUrl(url: String): Url? {
        if (!url.lowercase(Locale.ROOT).startsWith("http://")) return null
        val rest = url.substring(7)
        val slash = rest.indexOf('/')
        val authority = if (slash < 0) rest else rest.substring(0, slash)
        val path = if (slash < 0) "/" else rest.substring(slash)
        val colon = authority.lastIndexOf(':')
        return if (colon >= 0) {
            val port = authority.substring(colon + 1).toIntOrNull() ?: return null
            Url(authority.substring(0, colon), port, path)
        } else {
            Url(authority, 80, path)
        }
    }

    fun resolveUrl(base: String, relative: String): String {
        if (relative.lowercase(Locale.ROOT).startsWith("http://")) return relative
        val b = parseUrl(base) ?: return relative
        val origin = "http://${b.host}:${b.port}"
        if (relative.startsWith("/")) return origin + relative
        var dir = b.path.substring(0, b.path.lastIndexOf('/') + 1)
        if (dir.isEmpty()) dir = "/"
        return origin + dir + relative
    }

    fun httpRequest(method: String, url: String, headers: List<Pair<String, String>>, body: String): HttpResponse {
        val u = parseUrl(url) ?: error("invalid URL $url")
        Socket().use { s ->
            s.connect(InetSocketAddress(u.host, u.port), 5000)
            s.soTimeout = 5000
            val sb = StringBuilder()
            sb.append("$method ${u.path} HTTP/1.1\r\nHost: ${u.host}:${u.port}\r\nConnection: close\r\nUser-Agent: Vcast/1.0 UPnP/1.0 DLNADOC/1.50\r\n")
            for ((k, v) in headers) sb.append("$k: $v\r\n")
            val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
            if (body.isNotEmpty() || method == "POST") sb.append("Content-Length: ${bodyBytes.size}\r\n")
            sb.append("\r\n")
            s.getOutputStream().write(sb.toString().toByteArray(StandardCharsets.UTF_8))
            s.getOutputStream().write(bodyBytes)
            val raw = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (true) {
                val n = s.getInputStream().read(buf)
                if (n <= 0) break
                raw.write(buf, 0, n)
            }
            val text = raw.toString("UTF-8")
            val headerEnd = text.indexOf("\r\n\r\n")
            check(headerEnd >= 0) { "no response" }
            val head = text.substring(0, headerEnd).split("\r\n")
            val status = head[0].split(' ')[1].toInt()
            val map = head.drop(1).associate { it.substringBefore(':').trim().lowercase(Locale.ROOT) to it.substringAfter(':').trim() }
            var payload = text.substring(headerEnd + 4)
            map["content-length"]?.toIntOrNull()?.let { if (payload.length > it) payload = payload.substring(0, it) }
            return HttpResponse(status, map, payload)
        }
    }

    // ------------------------------------------------------------------ dlna.cpp

    fun ssdpHeader(response: String, name: String): String {
        val lowered = response.lowercase(Locale.ROOT)
        val key = "\n" + name.lowercase(Locale.ROOT) + ":"
        var pos = lowered.indexOf(key)
        if (pos < 0) return ""
        pos += key.length
        val end = response.indexOf('\n', pos)
        return (if (end < 0) response.substring(pos) else response.substring(pos, end)).trim()
    }

    fun mSearch(targetIp: String, st: String, mx: Int): String =
        "M-SEARCH * HTTP/1.1\r\nHOST: $targetIp:1900\r\nMAN: \"ssdp:discover\"\r\nMX: $mx\r\nST: $st\r\nUSER-AGENT: Vcast/1.0 UPnP/1.1 DLNADOC/1.50\r\n\r\n"

    /** dlna_discover() in unicast mode, but towards [port] (the real one uses 1900). */
    fun discover(timeoutMs: Int, unicastIp: String, port: Int): Pair<List<Device>, List<String>> {
        val targets = listOf("urn:schemas-upnp-org:device:MediaRenderer:1", "urn:schemas-upnp-org:service:AVTransport:1")
        val mx = maxOf(1, minOf(3, timeoutMs / 1000 - 1))
        val responses = ArrayList<String>()
        val locations = LinkedHashSet<String>()
        DatagramSocket().use { s ->
            s.soTimeout = 100
            val dest = InetSocketAddress(InetAddress.getByName(unicastIp), port)
            for (st in targets) {
                val msg = mSearch(unicastIp, st, mx).toByteArray()
                s.send(DatagramPacket(msg, msg.size, dest))
            }
            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(2048)
            while (System.currentTimeMillis() < deadline) {
                val p = DatagramPacket(buf, buf.size - 1)
                try {
                    s.receive(p)
                } catch (e: SocketTimeoutException) {
                    continue
                }
                val r = String(p.data, 0, p.length, StandardCharsets.UTF_8)
                responses.add(r)
                val loc = ssdpHeader(r, "LOCATION")
                if (loc.isNotEmpty()) locations.add(loc)
            }
        }
        val devices = ArrayList<Device>()
        val seen = HashSet<String>()
        for (loc in locations) {
            val d = Device()
            if (describe(loc, d) && seen.add(d.udn)) devices.add(d)
        }
        return devices to responses
    }

    fun xmlTagText(xml: String, tag: String, from: Int = 0, end: IntArray? = null): String {
        val e = Xml.find(xml, tag, from)
        if (e == null) {
            end?.set(0, -1)
            return ""
        }
        end?.set(0, e.end)
        return Xml.unescape(e.inner ?: "").trim()
    }

    fun describe(location: String, device: Device): Boolean {
        val r = httpRequest("GET", location, emptyList(), "")
        if (r.status != 200) return false
        val xml = r.body
        device.location = location
        device.name = xmlTagText(xml, "friendlyName")
        device.manufacturer = xmlTagText(xml, "manufacturer")
        device.model = xmlTagText(xml, "modelName")
        device.udn = xmlTagText(xml, "UDN")
        device.ip = parseUrl(location)?.host ?: ""
        var base = xmlTagText(xml, "URLBase")
        if (base.isEmpty()) base = location
        var pos = 0
        while (true) {
            val end = IntArray(1)
            val service = xmlTagText(xml, "service", pos, end)
            if (end[0] < 0) break
            val type = xmlTagText(service, "serviceType")
            if (type.contains(":service:AVTransport:")) {
                device.serviceType = type
                device.controlUrl = resolveUrl(base, xmlTagText(service, "controlURL"))
                break
            }
            pos = end[0]
        }
        return device.valid
    }

    fun soapCall(device: Device, action: String, arguments: String): HttpResponse {
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" +
            action + " xmlns:u=\"" + device.serviceType + "\">" + arguments + "</u:" + action +
            "></s:Body></s:Envelope>"
        return httpRequest(
            "POST", device.controlUrl,
            listOf("Content-Type" to "text/xml; charset=\"utf-8\"", "SOAPAction" to "\"" + device.serviceType + "#" + action + "\""),
            body,
        )
    }

    /** dlna_play(): returns the SetAVTransportURI and Play responses. */
    fun play(device: Device, url: String, title: String): List<HttpResponse> {
        val protocolInfo = "http-get:*:video/mp2t:DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        val didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"vcast-live\" parentID=\"0\" restricted=\"1\">" +
            "<dc:title>" + Xml.escape(title) + "</dc:title>" +
            "<upnp:class>object.item.videoItem</upnp:class>" +
            "<res protocolInfo=\"" + protocolInfo + "\">" + Xml.escape(url) + "</res></item></DIDL-Lite>"
        val setUri = "<InstanceID>0</InstanceID><CurrentURI>" + Xml.escape(url) +
            "</CurrentURI><CurrentURIMetaData>" + Xml.escape(didl) + "</CurrentURIMetaData>"
        val out = ArrayList<HttpResponse>()
        var r = soapCall(device, "SetAVTransportURI", setUri)
        if (r.status != 200) {
            soapCall(device, "Stop", "<InstanceID>0</InstanceID>")
            r = soapCall(device, "SetAVTransportURI", setUri)
        }
        out.add(r)
        out.add(soapCall(device, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>"))
        return out
    }

    fun stop(device: Device): HttpResponse = soapCall(device, "Stop", "<InstanceID>0</InstanceID>")
}
