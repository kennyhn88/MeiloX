package com.ljyh.mei.playback.dlna

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource

internal object DlnaNetwork {
    fun resolveLan(uri: URI): InetAddress {
        require(uri.scheme.equals("http", true) && uri.userInfo == null && uri.host != null) {
            "Renderer endpoint must be an unauthenticated LAN HTTP URL"
        }
        val addresses = InetAddress.getAllByName(uri.host)
        require(addresses.isNotEmpty() && addresses.all(::isLanAddress)) { "Renderer address is not LAN-only" }
        return addresses.first()
    }

    fun isLanAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isMulticastAddress) return false
        if (address.isSiteLocalAddress || address.isLinkLocalAddress || address.isLoopbackAddress) return true
        val bytes = address.address
        // IPv6 Unique Local Addresses (fc00::/7) are private LAN space.
        return bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc
    }

    fun validateRendererUrl(value: String): URI {
        val uri = URI(value)
        resolveLan(uri)
        require(uri.fragment == null && uri.rawUserInfo == null) { "Invalid renderer URL" }
        return uri
    }
}

internal object DlnaXml {
    private const val MAX_XML_BYTES = 512 * 1024

    fun escape(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    fun parse(xml: String): Element {
        val bytes = xml.toByteArray(StandardCharsets.UTF_8)
        require(bytes.size <= MAX_XML_BYTES && !xml.contains("<!DOCTYPE", ignoreCase = true)) { "Invalid or oversized XML" }
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isXIncludeAware = false
            isExpandEntityReferences = false
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "") }
            runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "") }
        }
        val builder = factory.newDocumentBuilder().apply {
            setEntityResolver { _, _ -> InputSource(StringReaderEmpty) }
        }
        return builder.parse(ByteArrayInputStream(bytes)).documentElement
    }

    private val StringReaderEmpty get() = java.io.StringReader("")

    fun children(element: Element, name: String): List<Element> = buildList {
        val nodes = element.childNodes
        for (index in 0 until nodes.length) {
            val child = nodes.item(index) as? Element ?: continue
            if ((child.localName ?: child.tagName.substringAfter(':')) == name) add(child)
        }
    }

    fun text(element: Element, name: String): String = children(element, name).firstOrNull()?.textContent
        ?.trim()?.take(8_192).orEmpty()

    fun fields(xml: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        fun visit(element: Element) {
            if (result.size >= 256) return
            val hasElementChildren = (0 until element.childNodes.length).any { element.childNodes.item(it) is Element }
            if (!hasElementChildren) {
                result[element.localName ?: element.tagName.substringAfter(':')] = element.textContent.trim().take(8_192)
            }
            for (index in 0 until element.childNodes.length) (element.childNodes.item(index) as? Element)?.let(::visit)
        }
        visit(parse(xml))
        return result
    }

    fun devices(xml: String, location: String): List<DlnaRenderer> {
        val description = DlnaNetwork.validateRendererUrl(location)
        val root = parse(xml)
        val baseText = text(root, "URLBase").ifBlank { location }
        val base = DlnaNetwork.validateRendererUrl(description.resolve(baseText).toString())
        val discoveredAddress = DlnaNetwork.resolveLan(description)
        val found = mutableListOf<DlnaRenderer>()
        var count = 0
        fun visit(device: Element) {
            if (++count > 128) return
            val services = children(device, "serviceList").flatMap { children(it, "service") }.mapNotNull { service ->
                val type = text(service, "serviceType").takeIf { it.length <= 256 } ?: return@mapNotNull null
                val control = text(service, "controlURL").takeIf { it.isNotBlank() && it.length <= 4_096 }
                    ?: return@mapNotNull null
                val resolved = runCatching { DlnaNetwork.validateRendererUrl(base.resolve(control).toString()) }.getOrNull()
                    ?: return@mapNotNull null
                // Keep control URLs on the same discovered endpoint, avoiding description-driven LAN pivots.
                if (!resolved.host.equals(description.host, ignoreCase = true)) return@mapNotNull null
                DlnaService(type, resolved.toASCIIString())
            }
            val transport = services.firstOrNull { it.type.startsWith("urn:schemas-upnp-org:service:AVTransport:") }
            if (transport != null) {
                val rendering = services.firstOrNull { it.type.startsWith("urn:schemas-upnp-org:service:RenderingControl:") }
                found += DlnaRenderer(
                    id = text(device, "UDN").ifBlank { transport.controlUrl }.take(512),
                    name = text(device, "friendlyName").ifBlank { "DLNA Renderer" }.take(256),
                    manufacturer = text(device, "manufacturer").take(256),
                    model = text(device, "modelName").take(256),
                    location = location,
                    address = discoveredAddress,
                    avTransport = transport,
                    renderingControl = rendering,
                )
            }
            children(device, "deviceList").flatMap { children(it, "device") }.forEach(::visit)
        }
        children(root, "device").forEach(::visit)
        return found.distinctBy { it.id }
    }
}

internal object DlnaHttp {
    data class Response(val code: Int, val headers: Map<String, String>, val body: ByteArray) {
        val text: String get() = body.toString(StandardCharsets.UTF_8)
    }
    private const val MAX_HEADER_BYTES = 64 * 1024
    private const val MAX_BODY_BYTES = 512 * 1024

    fun request(url: String, action: String? = null, body: String = ""): Response {
        val uri = DlnaNetwork.validateRendererUrl(url)
        val address = DlnaNetwork.resolveLan(uri)
        val port = uri.port.takeIf { it in 1..65535 } ?: 80
        return Socket().use { socket ->
            socket.soTimeout = 4_000
            socket.connect(InetSocketAddress(address, port), 3_000)
            val payload = body.toByteArray(StandardCharsets.UTF_8)
            val target = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
            val requestHeaders = buildString {
                append(if (action == null) "GET" else "POST").append(' ').append(target).append(" HTTP/1.1\r\n")
                append("Host: ").append(uri.rawAuthority).append("\r\nConnection: close\r\nAccept-Encoding: identity\r\n")
                if (action != null) {
                    require(action.none { it == '\r' || it == '\n' })
                    append("Content-Type: text/xml; charset=\"utf-8\"\r\n")
                    append("SOAPACTION: \"").append(action).append("\"\r\nContent-Length: ").append(payload.size).append("\r\n")
                }
                append("\r\n")
            }
            socket.getOutputStream().apply {
                write(requestHeaders.toByteArray(StandardCharsets.US_ASCII))
                if (action != null) write(payload)
                flush()
            }
            val input = socket.getInputStream().buffered()
            val statusLine = readLine(input, 8_192)
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: error("Invalid renderer HTTP status")
            val headers = linkedMapOf<String, String>()
            var headerBytes = 0
            while (true) {
                val line = readLine(input, 8_192)
                headerBytes += line.length
                require(headerBytes <= MAX_HEADER_BYTES) { "Renderer response headers too large" }
                if (line.isEmpty()) break
                val separator = line.indexOf(':')
                if (separator <= 0) continue
                val name = line.substring(0, separator).trim().lowercase(Locale.ROOT)
                val value = line.substring(separator + 1).trim()
                if (name.length <= 256 && value.length <= 8_192) headers[name] = value
            }
            Response(code, headers, readBody(input, headers))
        }
    }

    private fun readBody(input: InputStream, headers: Map<String, String>): ByteArray {
        val result = ByteArrayOutputStream()
        fun copy(count: Long) {
            require(count in 0..MAX_BODY_BYTES.toLong() && result.size().toLong() + count <= MAX_BODY_BYTES) {
                "Renderer response body too large"
            }
            var remaining = count
            val buffer = ByteArray(8_192)
            while (remaining > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                check(read >= 0) { "Renderer closed response early" }
                result.write(buffer, 0, read)
                remaining -= read
            }
        }
        if (headers["transfer-encoding"]?.contains("chunked", true) == true) {
            while (true) {
                val line = readLine(input, 128).substringBefore(';').trim()
                val size = line.toLongOrNull(16) ?: error("Invalid chunk size")
                if (size == 0L) {
                    while (readLine(input, 8_192).isNotEmpty()) Unit
                    break
                }
                copy(size)
                check(readLine(input, 4).isEmpty()) { "Invalid chunk terminator" }
            }
        } else {
            val length = headers["content-length"]?.toLongOrNull()
            if (length != null) copy(length)
            else {
                val buffer = ByteArray(8_192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(result.size() + count <= MAX_BODY_BYTES) { "Renderer response body too large" }
                    result.write(buffer, 0, count)
                }
            }
        }
        return result.toByteArray()
    }

    private fun readLine(input: InputStream, maxBytes: Int): String {
        val output = ByteArrayOutputStream()
        while (true) {
            val value = input.read()
            check(value >= 0) { "Renderer closed the response" }
            if (value == '\n'.code) break
            require(output.size() < maxBytes) { "HTTP line too long" }
            if (value != '\r'.code) output.write(value)
        }
        return output.toString("US-ASCII")
    }
}

internal object DlnaController {
    fun call(service: DlnaService, method: String, arguments: Map<String, String> = emptyMap()): Map<String, String> {
        require(method.matches(Regex("[A-Za-z0-9]+")))
        val body = """<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:$method xmlns:u="${DlnaXml.escape(service.type)}"><InstanceID>0</InstanceID>""" +
            arguments.entries.joinToString("") { (key, value) ->
                require(key.matches(Regex("[A-Za-z0-9]+")))
                "<$key>${DlnaXml.escape(value.take(8_192))}</$key>"
            } + "</u:$method></s:Body></s:Envelope>"
        val response = DlnaHttp.request(service.controlUrl, "${service.type}#$method", body)
        val fields = if (response.body.isEmpty()) emptyMap() else DlnaXml.fields(response.text)
        check(response.code in 200..299 && "errorCode" !in fields) {
            "${fields["errorDescription"] ?: "DLNA $method failed"} (${fields["errorCode"] ?: response.code})"
        }
        return fields
    }

    fun time(milliseconds: Long): String {
        val seconds = milliseconds.coerceAtLeast(0L) / 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d", seconds / 3_600, seconds / 60 % 60, seconds % 60)
    }

    fun millis(value: String?): Long {
        val parts = value?.split(':') ?: return 0L
        if (parts.size != 3) return 0L
        val hours = parts[0].toLongOrNull() ?: return 0L
        val minutes = parts[1].toLongOrNull() ?: return 0L
        val seconds = parts[2].toDoubleOrNull() ?: return 0L
        if (hours < 0 || minutes !in 0..59 || seconds < 0 || seconds >= 60) return 0L
        return ((hours * 3_600 + minutes * 60) * 1_000 + (seconds * 1_000).toLong()).coerceAtLeast(0L)
    }

    /** Artwork is intentionally omitted: no renderer-facing URI can accidentally disclose a signed source. */
    fun metadata(source: DlnaMediaSource, proxyUrl: String): String =
        """<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/"><item id="${DlnaXml.escape(source.mediaId.ifBlank { "0" })}" parentID="-1" restricted="1"><dc:title>${DlnaXml.escape(source.title)}</dc:title><upnp:artist>${DlnaXml.escape(source.artist)}</upnp:artist><upnp:album>${DlnaXml.escape(source.album)}</upnp:album><upnp:class>object.item.audioItem.musicTrack</upnp:class><res protocolInfo="http-get:*:${DlnaXml.escape(source.mimeType)}:*" duration="${time(source.durationMs)}">${DlnaXml.escape(proxyUrl)}</res></item></DIDL-Lite>"""
}
