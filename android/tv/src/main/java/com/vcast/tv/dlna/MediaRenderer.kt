package com.vcast.tv.dlna

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A UPnP/DLNA MediaRenderer: device description, AVTransport / RenderingControl /
 * ConnectionManager control (SOAP), eventing (GENA) and SSDP discovery.
 *
 * Plain JVM code: playback is delegated to a [Controller] (the Android player), which reports
 * back with [reportState] / [reportPosition]. Compatible with what the OBS plugin
 * (src/dlna.cpp) and common control points (BubbleUPnP, Windows "Cast to device") send.
 */
class MediaRenderer(
    /** "uuid:..." - stable per install. */
    val udn: String,
    friendlyName: String,
    private val controller: Controller,
    private val preferredHttpPort: Int = DEFAULT_HTTP_PORT,
    private val ssdpPort: Int = SsdpServer.SSDP_PORT,
    private val multicast: Boolean = true,
    private val log: (String) -> Unit = {},
) {
    /** Playback commands, called on network threads. Implementations should hand off quickly. */
    interface Controller {
        /** Start (or restart) playing [media] from the beginning. */
        fun onPlay(media: Media)
        fun onResume()
        fun onPause()
        fun onStop()

        /** Returns false when the current media cannot seek (live streams). */
        fun onSeek(positionMs: Long): Boolean

        fun onVolumeChanged(volume: Int, muted: Boolean)
    }

    enum class TransportState { NO_MEDIA_PRESENT, STOPPED, PLAYING, PAUSED_PLAYBACK, TRANSITIONING }

    /** A resource set with SetAVTransportURI. */
    data class Media(
        val uri: String,
        val metadata: String,
        val title: String?,
        val mimeType: String?,
        val upnpClass: String?,
    ) {
        val isImage: Boolean
            get() = mimeType?.startsWith("image/") == true || upnpClass?.contains("imageItem") == true ||
                Regex("\\.(jpe?g|png|gif|webp|bmp)$", RegexOption.IGNORE_CASE).containsMatchIn(path)
        val isAudio: Boolean
            get() = mimeType?.startsWith("audio/") == true || upnpClass?.contains("audioItem") == true
        /** Live MPEG-TS (what OBS sends): unseekable, low latency wanted. */
        val isLiveStream: Boolean
            get() = mimeType?.contains("mp2t", ignoreCase = true) == true ||
                mimeType?.contains("mpeg-tts", ignoreCase = true) == true ||
                path.endsWith(".ts", ignoreCase = true) || path.endsWith(".m2ts", ignoreCase = true)

        private val path: String get() = try {
            URI(uri).path ?: uri
        } catch (e: Exception) {
            uri.substringBefore('?')
        }

        companion object {
            fun parse(uri: String, metadata: String): Media {
                // Metadata arrives XML-escaped inside the SOAP argument and is unescaped by the
                // caller; some senders escape it twice.
                var meta = metadata
                if (!meta.contains("<") && meta.contains("&lt;")) meta = Xml.unescape(meta)
                val title = Xml.tagText(meta, "title")?.takeIf { it.isNotEmpty() }
                val upnpClass = Xml.tagText(meta, "class")
                var mime: String? = null
                var from = 0
                while (true) {
                    val res = Xml.find(meta, "res", from) ?: break
                    val text = Xml.unescape(res.inner ?: "").trim()
                    val pi = Xml.attribute(res.attributes, "protocolInfo")
                    if (pi != null && (mime == null || text == uri)) mime = pi.split(':').getOrNull(2)?.takeIf { it != "*" }
                    if (text == uri) break
                    from = res.end
                }
                return Media(uri, meta, title, mime, upnpClass)
            }
        }
    }

    @Volatile var friendlyName: String = friendlyName
        private set

    private val lock = Any()
    private var state = TransportState.NO_MEDIA_PRESENT
    private var status = "OK"
    private var media: Media? = null
    private var positionMs = 0L
    private var durationMs = -1L
    private var seekable = false
    private var volume = 100
    private var muted = false

    private val http = HttpServer(::handle)
    private var ssdp: SsdpServer? = null
    private var events: ScheduledExecutorService? = null
    private val subscriptions = ConcurrentHashMap<String, Subscription>()
    private val pendingEvents = ConcurrentHashMap<String, AtomicBoolean>()

    val httpPort: Int get() = http.port
    val ssdpBoundPort: Int get() = ssdp?.boundPort ?: 0

    @Synchronized
    fun start() {
        if (events != null) return
        events = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "vcast-gena").apply { isDaemon = true } }
        http.start(preferredHttpPort)
        val s = SsdpServer(
            udn, DEVICE_TYPE, listOf(SERVICE_AVT, SERVICE_RCS, SERVICE_CM),
            { ip -> "http://$ip:${http.port}$DESCRIPTION_PATH" }, ssdpPort, multicast, log,
        )
        try {
            s.start()
            ssdp = s
        } catch (e: IOException) {
            log("SSDP unavailable on port $ssdpPort: ${e.message}")
        }
        log("DLNA renderer '$friendlyName' on HTTP port ${http.port}")
    }

    @Synchronized
    fun stop() {
        ssdp?.stop()
        ssdp = null
        http.stop()
        events?.shutdownNow()
        events = null
        subscriptions.clear()
    }

    fun rename(name: String) {
        friendlyName = name
        ssdp?.announce()
    }

    /** Re-sends SSDP alive messages (call after a network change). */
    fun announce() = ssdp?.announce()

    // ------------------------------------------------------------------ player feedback

    fun reportState(newState: TransportState, positionMs: Long = -1, durationMs: Long = -2, seekable: Boolean? = null) {
        var changed: Boolean
        synchronized(lock) {
            val target = if (newState == TransportState.STOPPED && media == null) TransportState.NO_MEDIA_PRESENT else newState
            changed = state != target
            state = target
            status = "OK"
            if (positionMs >= 0) this.positionMs = positionMs
            if (durationMs >= -1) this.durationMs = durationMs
            if (seekable != null) this.seekable = seekable
            if (target == TransportState.STOPPED) this.positionMs = 0
        }
        if (changed) fireEvent(SERVICE_AVT)
    }

    fun reportPosition(positionMs: Long, durationMs: Long, seekable: Boolean) {
        synchronized(lock) {
            this.positionMs = positionMs.coerceAtLeast(0)
            this.durationMs = durationMs
            this.seekable = seekable
        }
    }

    fun reportError() {
        synchronized(lock) {
            status = "ERROR_OCCURRED"
            state = if (media == null) TransportState.NO_MEDIA_PRESENT else TransportState.STOPPED
        }
        fireEvent(SERVICE_AVT)
    }

    /** Volume changed on the TV side (remote control). */
    fun reportVolume(volume: Int, muted: Boolean) {
        synchronized(lock) {
            this.volume = volume.coerceIn(0, 100)
            this.muted = muted
        }
        fireEvent(SERVICE_RCS)
    }

    val transportState: TransportState get() = synchronized(lock) { state }
    val currentMedia: Media? get() = synchronized(lock) { media }
    val currentVolume: Int get() = synchronized(lock) { volume }
    val isMuted: Boolean get() = synchronized(lock) { muted }

    // ------------------------------------------------------------------ HTTP

    private fun handle(req: HttpServer.Request): HttpServer.Response {
        val path = req.path
        return when (req.method) {
            "GET", "HEAD" -> when (path) {
                "/", DESCRIPTION_PATH -> HttpServer.Response.xml(200, descriptionXml())
                "/upnp/AVTransport.xml" -> HttpServer.Response.xml(200, Scpd.avTransport.toXml())
                "/upnp/RenderingControl.xml" -> HttpServer.Response.xml(200, Scpd.renderingControl.toXml())
                "/upnp/ConnectionManager.xml" -> HttpServer.Response.xml(200, Scpd.connectionManager.toXml())
                else -> HttpServer.Response.empty(404)
            }
            "POST" -> {
                val service = when (path) {
                    "/upnp/control/AVTransport" -> SERVICE_AVT
                    "/upnp/control/RenderingControl" -> SERVICE_RCS
                    "/upnp/control/ConnectionManager" -> SERVICE_CM
                    else -> return HttpServer.Response.empty(404)
                }
                control(service, req)
            }
            "SUBSCRIBE" -> subscribe(req)
            "UNSUBSCRIBE" -> {
                val sid = req.header("SID")
                if (sid != null && subscriptions.remove(sid) != null) HttpServer.Response.empty(200) else HttpServer.Response.empty(412)
            }
            else -> HttpServer.Response.empty(405)
        }
    }

    fun descriptionXml(): String {
        fun service(type: String, name: String) =
            "      <service>\n" +
                "        <serviceType>$type</serviceType>\n" +
                "        <serviceId>urn:upnp-org:serviceId:$name</serviceId>\n" +
                "        <SCPDURL>/upnp/$name.xml</SCPDURL>\n" +
                "        <controlURL>/upnp/control/$name</controlURL>\n" +
                "        <eventSubURL>/upnp/event/$name</eventSubURL>\n" +
                "      </service>\n"
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<root xmlns=\"urn:schemas-upnp-org:device-1-0\" xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\">\n" +
            "  <specVersion><major>1</major><minor>0</minor></specVersion>\n" +
            "  <device>\n" +
            "    <deviceType>$DEVICE_TYPE</deviceType>\n" +
            "    <friendlyName>${Xml.escape(friendlyName)}</friendlyName>\n" +
            "    <manufacturer>Vcast</manufacturer>\n" +
            "    <modelDescription>Vcast TV receiver</modelDescription>\n" +
            "    <modelName>Vcast TV</modelName>\n" +
            "    <modelNumber>1</modelNumber>\n" +
            "    <UDN>$udn</UDN>\n" +
            "    <dlna:X_DLNADOC>DMR-1.50</dlna:X_DLNADOC>\n" +
            "    <serviceList>\n" +
            service(SERVICE_AVT, "AVTransport") +
            service(SERVICE_RCS, "RenderingControl") +
            service(SERVICE_CM, "ConnectionManager") +
            "    </serviceList>\n" +
            "  </device>\n" +
            "</root>\n"
    }

    // ------------------------------------------------------------------ SOAP

    class UpnpError(val code: Int, message: String) : Exception(message)

    private fun control(service: String, req: HttpServer.Request): HttpServer.Response {
        val body = req.bodyText
        val action = actionName(req.header("SOAPAction"), body)
            ?: return fault(UpnpError(401, "Invalid Action"))
        val scpd = when (service) {
            SERVICE_AVT -> Scpd.avTransport
            SERVICE_RCS -> Scpd.renderingControl
            else -> Scpd.connectionManager
        }
        if (action !in scpd.actionNames) return fault(UpnpError(401, "Invalid Action"))
        val actionBody = Xml.find(body, action)?.inner ?: ""
        val args = Args(actionBody)
        return try {
            val out = when (service) {
                SERVICE_AVT -> avTransport(action, args)
                SERVICE_RCS -> renderingControl(action, args)
                else -> connectionManager(action, args)
            }
            HttpServer.Response.xml(200, soapResponse(service, action, out))
        } catch (e: UpnpError) {
            log("$action -> UPnP error ${e.code} ${e.message}")
            fault(e)
        }
    }

    private class Args(private val xml: String) {
        fun opt(name: String): String? = Xml.tagText(xml, name)
        fun req(name: String): String = opt(name) ?: throw UpnpError(402, "Invalid Args")
        fun instance() {
            val id = opt("InstanceID") ?: return
            if (id.isNotEmpty() && id != "0") throw UpnpError(718, "Invalid InstanceID")
        }
    }

    private fun avTransport(action: String, a: Args): List<Pair<String, String>> {
        a.instance()
        return when (action) {
            "SetAVTransportURI" -> {
                setUri(a.req("CurrentURI"), a.opt("CurrentURIMetaData") ?: "")
                emptyList()
            }
            "Play" -> {
                play()
                emptyList()
            }
            "Pause" -> {
                pause()
                emptyList()
            }
            "Stop" -> {
                stopPlayback()
                emptyList()
            }
            "Seek" -> {
                seek(a.req("Unit"), a.req("Target"))
                emptyList()
            }
            "GetTransportInfo" -> synchronized(lock) {
                listOf("CurrentTransportState" to state.name, "CurrentTransportStatus" to status, "CurrentSpeed" to "1")
            }
            "GetPositionInfo" -> synchronized(lock) {
                val m = media
                listOf(
                    "Track" to if (m == null) "0" else "1",
                    "TrackDuration" to formatTime(durationMs),
                    "TrackMetaData" to (m?.metadata ?: ""),
                    "TrackURI" to (m?.uri ?: ""),
                    "RelTime" to formatTime(positionMs),
                    "AbsTime" to formatTime(positionMs),
                    "RelCount" to "2147483647",
                    "AbsCount" to "2147483647",
                )
            }
            "GetMediaInfo" -> synchronized(lock) {
                val m = media
                listOf(
                    "NrTracks" to if (m == null) "0" else "1",
                    "MediaDuration" to formatTime(durationMs),
                    "CurrentURI" to (m?.uri ?: ""),
                    "CurrentURIMetaData" to (m?.metadata ?: ""),
                    "NextURI" to "",
                    "NextURIMetaData" to "",
                    "PlayMedium" to if (m == null) "NONE" else "NETWORK",
                    "RecordMedium" to "NOT_IMPLEMENTED",
                    "WriteStatus" to "NOT_IMPLEMENTED",
                )
            }
            "GetDeviceCapabilities" -> listOf(
                "PlayMedia" to "NETWORK", "RecMedia" to "NOT_IMPLEMENTED", "RecQualityModes" to "NOT_IMPLEMENTED",
            )
            "GetTransportSettings" -> listOf("PlayMode" to "NORMAL", "RecQualityMode" to "NOT_IMPLEMENTED")
            "GetCurrentTransportActions" -> listOf("Actions" to synchronized(lock) { transportActions() })
            else -> throw UpnpError(401, "Invalid Action")
        }
    }

    private fun setUri(uri: String, metadata: String) {
        val m = if (uri.isBlank()) null else Media.parse(uri.trim(), metadata)
        if (m != null && !(m.uri.startsWith("http://", true) || m.uri.startsWith("https://", true) || m.uri.startsWith("rtsp://", true))) {
            throw UpnpError(716, "Resource not found")
        }
        var restart: Media? = null
        synchronized(lock) {
            val active = state == TransportState.PLAYING || state == TransportState.TRANSITIONING || state == TransportState.PAUSED_PLAYBACK
            media = m
            positionMs = 0
            durationMs = -1
            status = "OK"
            if (m == null) {
                state = TransportState.NO_MEDIA_PRESENT
            } else if (active) {
                // Per AVTransport: a new URI while playing keeps the transport playing.
                state = TransportState.TRANSITIONING
                restart = m
            } else {
                state = TransportState.STOPPED
            }
        }
        log("SetAVTransportURI ${m?.uri} (${m?.mimeType}, '${m?.title}')")
        if (m == null) controller.onStop()
        restart?.let { controller.onPlay(it) }
        fireEvent(SERVICE_AVT)
    }

    private fun play() {
        var start: Media? = null
        var resume = false
        synchronized(lock) {
            val m = media ?: throw UpnpError(701, "Transition not available")
            when (state) {
                TransportState.PLAYING, TransportState.TRANSITIONING -> return
                TransportState.PAUSED_PLAYBACK -> {
                    resume = true
                    state = TransportState.PLAYING
                }
                else -> {
                    start = m
                    state = TransportState.TRANSITIONING
                    positionMs = 0
                }
            }
        }
        if (resume) controller.onResume()
        start?.let { controller.onPlay(it) }
        fireEvent(SERVICE_AVT)
    }

    private fun pause() {
        synchronized(lock) {
            when (state) {
                TransportState.PLAYING, TransportState.TRANSITIONING -> state = TransportState.PAUSED_PLAYBACK
                TransportState.PAUSED_PLAYBACK -> return
                else -> throw UpnpError(701, "Transition not available")
            }
        }
        controller.onPause()
        fireEvent(SERVICE_AVT)
    }

    private fun stopPlayback() {
        synchronized(lock) {
            state = if (media == null) TransportState.NO_MEDIA_PRESENT else TransportState.STOPPED
            positionMs = 0
        }
        controller.onStop()
        fireEvent(SERVICE_AVT)
    }

    private fun seek(unit: String, target: String) {
        when (unit.uppercase(Locale.ROOT)) {
            "REL_TIME", "ABS_TIME" -> {
                val ms = parseTime(target) ?: throw UpnpError(711, "Illegal seek target")
                synchronized(lock) {
                    if (media == null) throw UpnpError(701, "Transition not available")
                }
                if (!controller.onSeek(ms)) throw UpnpError(710, "Seek mode not supported")
                synchronized(lock) { positionMs = ms }
            }
            "TRACK_NR" -> if (target.trim() != "1") throw UpnpError(711, "Illegal seek target")
            else -> throw UpnpError(710, "Seek mode not supported")
        }
    }

    private fun transportActions(): String = when (state) {
        TransportState.PLAYING, TransportState.TRANSITIONING -> if (seekable) "Pause,Stop,Seek" else "Pause,Stop"
        TransportState.PAUSED_PLAYBACK -> if (seekable) "Play,Stop,Seek" else "Play,Stop"
        TransportState.STOPPED -> "Play"
        TransportState.NO_MEDIA_PRESENT -> ""
    }

    private fun renderingControl(action: String, a: Args): List<Pair<String, String>> {
        a.instance()
        return when (action) {
            "GetVolume" -> listOf("CurrentVolume" to synchronized(lock) { volume }.toString())
            "SetVolume" -> {
                val v = a.req("DesiredVolume").toIntOrNull()?.takeIf { it in 0..100 } ?: throw UpnpError(402, "Invalid Args")
                val m = synchronized(lock) {
                    volume = v
                    muted
                }
                controller.onVolumeChanged(v, m)
                fireEvent(SERVICE_RCS)
                emptyList()
            }
            "GetMute" -> listOf("CurrentMute" to if (synchronized(lock) { muted }) "1" else "0")
            "SetMute" -> {
                val m = when (a.req("DesiredMute").lowercase(Locale.ROOT)) {
                    "1", "true", "yes" -> true
                    "0", "false", "no" -> false
                    else -> throw UpnpError(402, "Invalid Args")
                }
                val v = synchronized(lock) {
                    muted = m
                    volume
                }
                controller.onVolumeChanged(v, m)
                fireEvent(SERVICE_RCS)
                emptyList()
            }
            "ListPresets" -> listOf("CurrentPresetNameList" to "FactoryDefaults")
            "SelectPreset" -> {
                if (a.req("PresetName") != "FactoryDefaults") throw UpnpError(701, "Invalid Name")
                emptyList()
            }
            else -> throw UpnpError(401, "Invalid Action")
        }
    }

    private fun connectionManager(action: String, a: Args): List<Pair<String, String>> = when (action) {
        "GetProtocolInfo" -> listOf("Source" to "", "Sink" to SINK_PROTOCOL_INFO)
        "GetCurrentConnectionIDs" -> listOf("ConnectionIDs" to "0")
        "GetCurrentConnectionInfo" -> {
            if ((a.opt("ConnectionID") ?: "0") != "0") throw UpnpError(706, "Invalid connection reference")
            listOf(
                "RcsID" to "0", "AVTransportID" to "0", "ProtocolInfo" to "",
                "PeerConnectionManager" to "", "PeerConnectionID" to "-1",
                "Direction" to "Input", "Status" to "OK",
            )
        }
        else -> throw UpnpError(401, "Invalid Action")
    }

    private fun soapResponse(service: String, action: String, args: List<Pair<String, String>>): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        sb.append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">")
        sb.append("<s:Body><u:").append(action).append("Response xmlns:u=\"").append(service).append("\">")
        for ((k, v) in args) sb.append('<').append(k).append('>').append(Xml.escape(v)).append("</").append(k).append('>')
        sb.append("</u:").append(action).append("Response></s:Body></s:Envelope>")
        return sb.toString()
    }

    private fun fault(e: UpnpError): HttpServer.Response = HttpServer.Response.xml(
        500,
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail>" +
            "<UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>${e.code}</errorCode>" +
            "<errorDescription>${Xml.escape(e.message ?: "")}</errorDescription></UPnPError>" +
            "</detail></s:Fault></s:Body></s:Envelope>",
    )

    // ------------------------------------------------------------------ GENA eventing

    private class Subscription(val sid: String, val service: String, val callbacks: List<String>, @Volatile var expiresAt: Long) {
        var seq = 0L
    }

    private fun subscribe(req: HttpServer.Request): HttpServer.Response {
        val service = when (req.path) {
            "/upnp/event/AVTransport" -> SERVICE_AVT
            "/upnp/event/RenderingControl" -> SERVICE_RCS
            "/upnp/event/ConnectionManager" -> SERVICE_CM
            else -> return HttpServer.Response.empty(404)
        }
        val timeoutS = req.header("TIMEOUT")?.substringAfter("Second-", "")?.toLongOrNull()?.coerceIn(60, 3600) ?: 1800L
        val sid = req.header("SID")
        val headers = { id: String -> listOf("SID" to id, "TIMEOUT" to "Second-$timeoutS", "DATE" to SsdpServer.httpDate()) }
        if (sid != null) { // renewal
            val sub = subscriptions[sid] ?: return HttpServer.Response.empty(412)
            sub.expiresAt = System.currentTimeMillis() + timeoutS * 1000
            return HttpServer.Response.empty(200, headers(sid))
        }
        val callbacks = Regex("<([^>]+)>").findAll(req.header("CALLBACK") ?: "").map { it.groupValues[1] }
            .filter { it.startsWith("http://") }.toList()
        if (callbacks.isEmpty() || req.header("NT") != "upnp:event") return HttpServer.Response.empty(412)
        val newSid = "uuid:" + UUID.randomUUID()
        val sub = Subscription(newSid, service, callbacks, System.currentTimeMillis() + timeoutS * 1000)
        subscriptions[newSid] = sub
        // The initial event must follow the SUBSCRIBE response.
        events?.schedule({ deliver(sub, eventBody(service)) }, 100, TimeUnit.MILLISECONDS)
        return HttpServer.Response.empty(200, headers(newSid))
    }

    /** Coalesces state changes into one event per service (moderation, ~200 ms). */
    private fun fireEvent(service: String) {
        val ex = events ?: return
        if (subscriptions.isEmpty()) return
        val flag = pendingEvents.getOrPut(service) { AtomicBoolean(false) }
        if (!flag.compareAndSet(false, true)) return
        try {
            ex.schedule({
                flag.set(false)
                val body = eventBody(service)
                val now = System.currentTimeMillis()
                for (sub in subscriptions.values) {
                    if (sub.expiresAt < now) {
                        subscriptions.remove(sub.sid)
                        continue
                    }
                    if (sub.service == service) deliver(sub, body)
                }
            }, 200, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            flag.set(false)
        }
    }

    private fun eventBody(service: String): String {
        val props: List<Pair<String, String>> = when (service) {
            SERVICE_AVT -> listOf("LastChange" to avtLastChange())
            SERVICE_RCS -> listOf("LastChange" to rcsLastChange())
            else -> listOf("SourceProtocolInfo" to "", "SinkProtocolInfo" to SINK_PROTOCOL_INFO, "CurrentConnectionIDs" to "0")
        }
        val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<e:propertyset xmlns:e=\"urn:schemas-upnp-org:event-1-0\">")
        for ((k, v) in props) sb.append("<e:property><").append(k).append('>').append(Xml.escape(v)).append("</").append(k).append("></e:property>")
        sb.append("</e:propertyset>")
        return sb.toString()
    }

    fun avtLastChange(): String = synchronized(lock) {
        val m = media
        fun v(name: String, value: String) = "<$name val=\"${Xml.escape(value)}\"/>"
        "<Event xmlns=\"urn:schemas-upnp-org:metadata-1-0/AVT/\"><InstanceID val=\"0\">" +
            v("TransportState", state.name) +
            v("TransportStatus", status) +
            v("CurrentTransportActions", transportActions()) +
            v("TransportPlaySpeed", "1") +
            v("CurrentPlayMode", "NORMAL") +
            v("PlaybackStorageMedium", if (m == null) "NONE" else "NETWORK") +
            v("NumberOfTracks", if (m == null) "0" else "1") +
            v("CurrentTrack", if (m == null) "0" else "1") +
            v("AVTransportURI", m?.uri ?: "") +
            v("AVTransportURIMetaData", m?.metadata ?: "") +
            v("CurrentTrackURI", m?.uri ?: "") +
            v("CurrentTrackMetaData", m?.metadata ?: "") +
            v("CurrentMediaDuration", formatTime(durationMs)) +
            v("CurrentTrackDuration", formatTime(durationMs)) +
            "</InstanceID></Event>"
    }

    private fun rcsLastChange(): String = synchronized(lock) {
        "<Event xmlns=\"urn:schemas-upnp-org:metadata-1-0/RCS/\"><InstanceID val=\"0\">" +
            "<Volume channel=\"Master\" val=\"$volume\"/><Mute channel=\"Master\" val=\"${if (muted) 1 else 0}\"/>" +
            "<PresetNameList val=\"FactoryDefaults\"/></InstanceID></Event>"
    }

    private fun deliver(sub: Subscription, body: String) {
        val seq = synchronized(sub) { sub.seq++ }
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        for (cb in sub.callbacks) {
            try {
                val u = URI(cb)
                val port = if (u.port > 0) u.port else 80
                val path = (u.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (u.rawQuery?.let { "?$it" } ?: "")
                Socket().use { s ->
                    s.connect(InetSocketAddress(u.host, port), 2000)
                    s.soTimeout = 2000
                    val head = "NOTIFY $path HTTP/1.1\r\nHOST: ${u.host}:$port\r\n" +
                        "CONTENT-TYPE: text/xml; charset=\"utf-8\"\r\nNT: upnp:event\r\nNTS: upnp:propchange\r\n" +
                        "SID: ${sub.sid}\r\nSEQ: $seq\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    val out = s.getOutputStream()
                    out.write(head.toByteArray(StandardCharsets.UTF_8))
                    out.write(bytes)
                    out.flush()
                    s.getInputStream().read(ByteArray(256)) // wait for the status line
                }
                return
            } catch (e: Exception) {
                log("event delivery to $cb failed: ${e.message}")
            }
        }
    }

    companion object {
        const val DEVICE_TYPE = "urn:schemas-upnp-org:device:MediaRenderer:1"
        const val SERVICE_AVT = "urn:schemas-upnp-org:service:AVTransport:1"
        const val SERVICE_RCS = "urn:schemas-upnp-org:service:RenderingControl:1"
        const val SERVICE_CM = "urn:schemas-upnp-org:service:ConnectionManager:1"
        const val DESCRIPTION_PATH = "/description.xml"
        const val DEFAULT_HTTP_PORT = 49152

        val SINK_PROTOCOL_INFO: String = listOf(
            "http-get:*:video/mp2t:*",
            "http-get:*:video/MP2T:*",
            "http-get:*:video/vnd.dlna.mpeg-tts:*",
            "http-get:*:video/mpeg:*",
            "http-get:*:video/mp4:*",
            "http-get:*:video/x-m4v:*",
            "http-get:*:video/quicktime:*",
            "http-get:*:video/x-matroska:*",
            "http-get:*:video/webm:*",
            "http-get:*:video/3gpp:*",
            "http-get:*:video/x-flv:*",
            "http-get:*:application/vnd.apple.mpegurl:*",
            "http-get:*:application/x-mpegURL:*",
            "http-get:*:application/dash+xml:*",
            "http-get:*:audio/mpeg:*",
            "http-get:*:audio/mp3:*",
            "http-get:*:audio/mp4:*",
            "http-get:*:audio/x-m4a:*",
            "http-get:*:audio/aac:*",
            "http-get:*:audio/x-aac:*",
            "http-get:*:audio/flac:*",
            "http-get:*:audio/x-flac:*",
            "http-get:*:audio/ogg:*",
            "http-get:*:audio/opus:*",
            "http-get:*:audio/wav:*",
            "http-get:*:audio/x-wav:*",
            "http-get:*:audio/L16:*",
            "http-get:*:image/jpeg:*",
            "http-get:*:image/png:*",
            "http-get:*:image/gif:*",
            "http-get:*:image/webp:*",
            "http-get:*:image/bmp:*",
            "http-get:*:video/mpeg:DLNA.ORG_PN=MPEG_TS_HD_NA_ISO",
            "http-get:*:video/vnd.dlna.mpeg-tts:DLNA.ORG_PN=AVC_TS_HD_50_AC3",
            "http-get:*:video/mp4:DLNA.ORG_PN=AVC_MP4_MP_HD_720p_AAC",
            "http-get:*:video/mp4:DLNA.ORG_PN=AVC_MP4_HP_HD_AAC",
            "http-get:*:audio/mpeg:DLNA.ORG_PN=MP3",
            "http-get:*:audio/mp4:DLNA.ORG_PN=AAC_ISO_320",
            "http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_LRG",
            "http-get:*:image/png:DLNA.ORG_PN=PNG_LRG",
        ).joinToString(",")

        /** Action name from the SOAPAction header ("type#Action"), else from the SOAP body. */
        fun actionName(soapAction: String?, body: String): String? {
            val h = soapAction?.trim()?.trim('"')
            if (!h.isNullOrEmpty() && h.contains('#')) return h.substringAfterLast('#').trim().takeIf { it.isNotEmpty() }
            val inner = Xml.find(body, "Body")?.inner ?: return null
            val m = Regex("<\\s*(?:[\\w.-]+:)?([\\w.-]+)[\\s/>]").find(inner) ?: return null
            return m.groupValues[1]
        }

        fun formatTime(ms: Long): String {
            if (ms < 0) return "00:00:00"
            val s = ms / 1000
            return "%02d:%02d:%02d".format(Locale.ROOT, s / 3600, (s / 60) % 60, s % 60)
        }

        /** Parses "H+:MM:SS[.F+]" (also "MM:SS" and plain seconds) to milliseconds. */
        fun parseTime(text: String): Long? {
            val t = text.trim()
            if (t.isEmpty()) return null
            val parts = t.split(':')
            if (parts.size > 3) return null
            var seconds = 0.0
            for (p in parts) {
                val v = p.toDoubleOrNull() ?: return null
                if (v < 0) return null
                seconds = seconds * 60 + v
            }
            return (seconds * 1000).toLong()
        }
    }
}
