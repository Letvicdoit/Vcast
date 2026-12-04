package com.vcast.tv.dlna

/**
 * Tiny, forgiving XML helpers (plain Kotlin, no Android APIs).
 *
 * SOAP requests from DLNA control points are small and often sloppy (odd namespace prefixes,
 * metadata double-escaped or not), so a namespace-agnostic text extractor is more robust here
 * than a validating parser. [tagText] follows the same rules as `xml_tag_text` in the OBS
 * plugin (src/dlna.cpp): match on the local name, return the unescaped, trimmed text.
 */
object Xml {
    fun escape(s: String): String {
        val out = StringBuilder(s.length + 16)
        for (c in s) {
            when (c) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&apos;")
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    fun unescape(s: String): String {
        if (s.indexOf('&') < 0) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '&') {
                out.append(c)
                i++
                continue
            }
            val semi = s.indexOf(';', i)
            if (semi < 0 || semi - i > 10) {
                out.append(c)
                i++
                continue
            }
            val entity = s.substring(i + 1, semi)
            when {
                entity == "amp" -> out.append('&')
                entity == "lt" -> out.append('<')
                entity == "gt" -> out.append('>')
                entity == "quot" -> out.append('"')
                entity == "apos" -> out.append('\'')
                entity.startsWith("#x") || entity.startsWith("#X") ->
                    entity.substring(2).toIntOrNull(16)?.let { out.appendCodePoint(it) } ?: out.append(s, i, semi + 1)
                entity.startsWith("#") ->
                    entity.substring(1).toIntOrNull()?.let { out.appendCodePoint(it) } ?: out.append(s, i, semi + 1)
                else -> out.append(s, i, semi + 1)
            }
            i = semi + 1
        }
        return out.toString()
    }

    data class Element(val name: String, val attributes: String, val inner: String?, val end: Int)

    /**
     * Finds the first element whose local name (prefix stripped) is [localName], starting at
     * [from]. [Element.inner] is the raw (still escaped) content, or null for `<tag/>`.
     */
    fun find(xml: String, localName: String, from: Int = 0): Element? {
        var pos = from
        while (true) {
            pos = xml.indexOf('<', pos)
            if (pos < 0) return null
            val nameStart = pos + 1
            var nameEnd = nameStart
            while (nameEnd < xml.length && xml[nameEnd] !in " \t\r\n/>") nameEnd++
            if (nameEnd >= xml.length) return null
            val fullName = xml.substring(nameStart, nameEnd)
            val local = fullName.substringAfter(':')
            if (local != localName || fullName.startsWith("/") || fullName.startsWith("?") || fullName.startsWith("!")) {
                pos = nameEnd
                continue
            }
            val openEnd = xml.indexOf('>', nameEnd)
            if (openEnd < 0) return null
            if (xml[openEnd - 1] == '/') {
                return Element(fullName, xml.substring(nameEnd, openEnd - 1).trim(), null, openEnd + 1)
            }
            val close = "</$fullName>"
            val closePos = xml.indexOf(close, openEnd + 1)
            if (closePos < 0) return null
            return Element(fullName, xml.substring(nameEnd, openEnd).trim(), xml.substring(openEnd + 1, closePos), closePos + close.length)
        }
    }

    /** Unescaped, trimmed text of the first [localName] element, or null when absent. */
    fun tagText(xml: String, localName: String, from: Int = 0): String? {
        val e = find(xml, localName, from) ?: return null
        return unescape(e.inner ?: "").trim()
    }

    /** Value of attribute [name] in a raw attribute string such as `a="1" b='2'`. */
    fun attribute(attributes: String, name: String): String? {
        val re = Regex("(?:^|\\s)(?:[\\w.-]+:)?" + Regex.escape(name) + "\\s*=\\s*(\"([^\"]*)\"|'([^']*)')")
        val m = re.find(attributes) ?: return null
        return unescape(m.groups[2]?.value ?: m.groups[3]?.value ?: "")
    }
}
