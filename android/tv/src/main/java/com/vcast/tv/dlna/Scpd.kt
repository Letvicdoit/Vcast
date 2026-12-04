package com.vcast.tv.dlna

/** UPnP service descriptions (SCPD) of the MediaRenderer's three services. */
object Scpd {
    class Arg(val name: String, val out: Boolean, val variable: String)
    class Action(val name: String, val args: List<Arg>)
    class Variable(
        val name: String,
        val type: String = "string",
        val events: Boolean = false,
        val allowed: List<String> = emptyList(),
        val range: IntRange? = null,
    )

    class Service(val actions: List<Action>, val variables: List<Variable>) {
        val actionNames: Set<String> = actions.map { it.name }.toSet()

        fun toXml(): String {
            val sb = StringBuilder()
            sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            sb.append("<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">\n")
            sb.append("  <specVersion><major>1</major><minor>0</minor></specVersion>\n")
            sb.append("  <actionList>\n")
            for (a in actions) {
                sb.append("    <action><name>").append(a.name).append("</name>")
                if (a.args.isNotEmpty()) {
                    sb.append("<argumentList>")
                    for (arg in a.args) {
                        sb.append("<argument><name>").append(arg.name).append("</name><direction>")
                            .append(if (arg.out) "out" else "in").append("</direction><relatedStateVariable>")
                            .append(arg.variable).append("</relatedStateVariable></argument>")
                    }
                    sb.append("</argumentList>")
                }
                sb.append("</action>\n")
            }
            sb.append("  </actionList>\n")
            sb.append("  <serviceStateTable>\n")
            for (v in variables) {
                sb.append("    <stateVariable sendEvents=\"").append(if (v.events) "yes" else "no").append("\"><name>")
                    .append(v.name).append("</name><dataType>").append(v.type).append("</dataType>")
                if (v.allowed.isNotEmpty()) {
                    sb.append("<allowedValueList>")
                    for (x in v.allowed) sb.append("<allowedValue>").append(x).append("</allowedValue>")
                    sb.append("</allowedValueList>")
                }
                if (v.range != null) {
                    sb.append("<allowedValueRange><minimum>").append(v.range.first).append("</minimum><maximum>")
                        .append(v.range.last).append("</maximum><step>1</step></allowedValueRange>")
                }
                sb.append("</stateVariable>\n")
            }
            sb.append("  </serviceStateTable>\n</scpd>\n")
            return sb.toString()
        }
    }

    private fun action(name: String, vararg args: Arg) = Action(name, args.toList())
    private fun i(name: String, variable: String) = Arg(name, false, variable)
    private fun o(name: String, variable: String) = Arg(name, true, variable)
    private val instance = i("InstanceID", "A_ARG_TYPE_InstanceID")

    val avTransport = Service(
        listOf(
            action("SetAVTransportURI", instance, i("CurrentURI", "AVTransportURI"), i("CurrentURIMetaData", "AVTransportURIMetaData")),
            action(
                "GetMediaInfo", instance,
                o("NrTracks", "NumberOfTracks"), o("MediaDuration", "CurrentMediaDuration"),
                o("CurrentURI", "AVTransportURI"), o("CurrentURIMetaData", "AVTransportURIMetaData"),
                o("NextURI", "NextAVTransportURI"), o("NextURIMetaData", "NextAVTransportURIMetaData"),
                o("PlayMedium", "PlaybackStorageMedium"), o("RecordMedium", "RecordStorageMedium"),
                o("WriteStatus", "RecordMediumWriteStatus"),
            ),
            action(
                "GetTransportInfo", instance,
                o("CurrentTransportState", "TransportState"), o("CurrentTransportStatus", "TransportStatus"),
                o("CurrentSpeed", "TransportPlaySpeed"),
            ),
            action(
                "GetPositionInfo", instance,
                o("Track", "CurrentTrack"), o("TrackDuration", "CurrentTrackDuration"),
                o("TrackMetaData", "CurrentTrackMetaData"), o("TrackURI", "CurrentTrackURI"),
                o("RelTime", "RelativeTimePosition"), o("AbsTime", "AbsoluteTimePosition"),
                o("RelCount", "RelativeCounterPosition"), o("AbsCount", "AbsoluteCounterPosition"),
            ),
            action(
                "GetDeviceCapabilities", instance,
                o("PlayMedia", "PossiblePlaybackStorageMedia"), o("RecMedia", "PossibleRecordStorageMedia"),
                o("RecQualityModes", "PossibleRecordQualityModes"),
            ),
            action("GetTransportSettings", instance, o("PlayMode", "CurrentPlayMode"), o("RecQualityMode", "CurrentRecordQualityMode")),
            action("Stop", instance),
            action("Play", instance, i("Speed", "TransportPlaySpeed")),
            action("Pause", instance),
            action("Seek", instance, i("Unit", "A_ARG_TYPE_SeekMode"), i("Target", "A_ARG_TYPE_SeekTarget")),
            action("GetCurrentTransportActions", instance, o("Actions", "CurrentTransportActions")),
        ),
        listOf(
            Variable("TransportState", allowed = listOf("STOPPED", "PLAYING", "PAUSED_PLAYBACK", "TRANSITIONING", "NO_MEDIA_PRESENT")),
            Variable("TransportStatus", allowed = listOf("OK", "ERROR_OCCURRED")),
            Variable("PlaybackStorageMedium", allowed = listOf("NONE", "NETWORK")),
            Variable("RecordStorageMedium", allowed = listOf("NOT_IMPLEMENTED")),
            Variable("PossiblePlaybackStorageMedia"),
            Variable("PossibleRecordStorageMedia"),
            Variable("CurrentPlayMode", allowed = listOf("NORMAL")),
            Variable("TransportPlaySpeed", allowed = listOf("1")),
            Variable("RecordMediumWriteStatus", allowed = listOf("NOT_IMPLEMENTED")),
            Variable("CurrentRecordQualityMode", allowed = listOf("NOT_IMPLEMENTED")),
            Variable("PossibleRecordQualityModes"),
            Variable("NumberOfTracks", "ui4", range = 0..1),
            Variable("CurrentTrack", "ui4", range = 0..1),
            Variable("CurrentTrackDuration"),
            Variable("CurrentMediaDuration"),
            Variable("CurrentTrackMetaData"),
            Variable("CurrentTrackURI"),
            Variable("AVTransportURI"),
            Variable("AVTransportURIMetaData"),
            Variable("NextAVTransportURI"),
            Variable("NextAVTransportURIMetaData"),
            Variable("RelativeTimePosition"),
            Variable("AbsoluteTimePosition"),
            Variable("RelativeCounterPosition", "i4"),
            Variable("AbsoluteCounterPosition", "i4"),
            Variable("CurrentTransportActions"),
            Variable("LastChange", events = true),
            Variable("A_ARG_TYPE_SeekMode", allowed = listOf("REL_TIME", "ABS_TIME", "TRACK_NR")),
            Variable("A_ARG_TYPE_SeekTarget"),
            Variable("A_ARG_TYPE_InstanceID", "ui4"),
        ),
    )

    val renderingControl = Service(
        listOf(
            action("ListPresets", instance, o("CurrentPresetNameList", "PresetNameList")),
            action("SelectPreset", instance, i("PresetName", "A_ARG_TYPE_PresetName")),
            action("GetMute", instance, i("Channel", "A_ARG_TYPE_Channel"), o("CurrentMute", "Mute")),
            action("SetMute", instance, i("Channel", "A_ARG_TYPE_Channel"), i("DesiredMute", "Mute")),
            action("GetVolume", instance, i("Channel", "A_ARG_TYPE_Channel"), o("CurrentVolume", "Volume")),
            action("SetVolume", instance, i("Channel", "A_ARG_TYPE_Channel"), i("DesiredVolume", "Volume")),
        ),
        listOf(
            Variable("PresetNameList"),
            Variable("LastChange", events = true),
            Variable("Mute", "boolean"),
            Variable("Volume", "ui2", range = 0..100),
            Variable("A_ARG_TYPE_Channel", allowed = listOf("Master")),
            Variable("A_ARG_TYPE_InstanceID", "ui4"),
            Variable("A_ARG_TYPE_PresetName", allowed = listOf("FactoryDefaults")),
        ),
    )

    val connectionManager = Service(
        listOf(
            action("GetProtocolInfo", o("Source", "SourceProtocolInfo"), o("Sink", "SinkProtocolInfo")),
            action("GetCurrentConnectionIDs", o("ConnectionIDs", "CurrentConnectionIDs")),
            action(
                "GetCurrentConnectionInfo",
                i("ConnectionID", "A_ARG_TYPE_ConnectionID"),
                o("RcsID", "A_ARG_TYPE_RcsID"), o("AVTransportID", "A_ARG_TYPE_AVTransportID"),
                o("ProtocolInfo", "A_ARG_TYPE_ProtocolInfo"), o("PeerConnectionManager", "A_ARG_TYPE_ConnectionManager"),
                o("PeerConnectionID", "A_ARG_TYPE_ConnectionID"), o("Direction", "A_ARG_TYPE_Direction"),
                o("Status", "A_ARG_TYPE_ConnectionStatus"),
            ),
        ),
        listOf(
            Variable("SourceProtocolInfo", events = true),
            Variable("SinkProtocolInfo", events = true),
            Variable("CurrentConnectionIDs", events = true),
            Variable("A_ARG_TYPE_ConnectionStatus", allowed = listOf("OK", "ContentFormatMismatch", "InsufficientBandwidth", "UnreliableChannel", "Unknown")),
            Variable("A_ARG_TYPE_ConnectionManager"),
            Variable("A_ARG_TYPE_Direction", allowed = listOf("Input", "Output")),
            Variable("A_ARG_TYPE_ProtocolInfo"),
            Variable("A_ARG_TYPE_ConnectionID", "i4"),
            Variable("A_ARG_TYPE_AVTransportID", "i4"),
            Variable("A_ARG_TYPE_RcsID", "i4"),
        ),
    )
}
