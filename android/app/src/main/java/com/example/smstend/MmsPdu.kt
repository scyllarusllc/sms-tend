package com.example.smstend

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/**
 * Reads the two MMS PDUs a receiving app needs (OMA MMS encapsulation, WAP WSP encoding), with no hidden Android API:
 * - m-notification-ind: the carrier's "a picture message is waiting" push, which says where to download it;
 * - m-retrieve-conf: the downloaded message itself: sender, recipients, date, subject and its parts (text, images…).
 * Anything it does not understand is skipped, never guessed.
 */
object MmsPdu {
    // MMS header field codes (without the high bit)
    private const val BCC = 0x01; private const val CC = 0x02; private const val CONTENT_LOCATION = 0x03
    private const val CONTENT_TYPE = 0x04; private const val DATE = 0x05; private const val FROM = 0x09
    private const val MESSAGE_ID = 0x0B; private const val MESSAGE_TYPE = 0x0C; private const val SUBJECT = 0x16
    private const val TO = 0x17; private const val TRANSACTION_ID = 0x18

    const val TYPE_NOTIFICATION_IND = 0x82
    const val TYPE_RETRIEVE_CONF = 0x84

    data class Notification(val transactionId: String, val contentLocation: String, val from: String)

    data class Part(val contentType: String, val name: String, val charset: Int, val data: ByteArray) {
        val isText get() = contentType.startsWith("text/plain")
        val isSmil get() = contentType == "application/smil"
        fun text(): String = decode(data, charset)
    }

    data class Message(val from: String, val to: List<String>, val cc: List<String>, val date: Long, val subject: String,
                       val messageId: String, val transactionId: String, val parts: List<Part>) {
        val text: String get() = parts.filter { it.isText }.joinToString("\n") { it.text().trim() }.trim()
    }

    fun parseNotification(pdu: ByteArray): Notification? {
        val h = runCatching { headers(Reader(pdu)) }.getOrNull() ?: return null
        if (h.type != TYPE_NOTIFICATION_IND || h.contentLocation.isEmpty()) return null
        return Notification(h.transactionId, h.contentLocation, h.from)
    }

    fun parseRetrieveConf(pdu: ByteArray): Message? = runCatching {
        val r = Reader(pdu)
        val h = headers(r)
        if (h.type != TYPE_RETRIEVE_CONF) return null
        val parts = if (h.contentType.startsWith("application/vnd.wap.multipart")) multipart(r) else
            listOf(Part(h.contentType.ifEmpty { "text/plain" }, "", 106, r.rest()))
        Message(h.from, h.to, h.cc, h.date, h.subject, h.messageId, h.transactionId, parts)
    }.getOrNull()

    // ------------------------------------------------------------------ sending
    const val TYPE_SEND_REQ = 0x80

    /**
     * An m-send-req: what this phone hands to Android's MMS service to send a picture message.
     * multipart/related with a small SMIL layout first (what carriers and other phones expect), then the parts.
     * "From" is left to the carrier (insert-address token).
     */
    fun encodeSendReq(to: List<String>, parts: List<Part>, transactionId: String = "T" + System.currentTimeMillis().toString(16)): ByteArray {
        val out = ByteArrayOutputStream()
        fun text(s: String) { out.write(s.toByteArray(Charsets.UTF_8)); out.write(0) }
        out.write(0x80 or MESSAGE_TYPE); out.write(TYPE_SEND_REQ)
        out.write(0x80 or TRANSACTION_ID); text(transactionId)
        out.write(0x80 or 0x0D); out.write(0x92)                            // X-Mms-MMS-Version 1.2
        out.write(0x80 or DATE); longInteger(out, System.currentTimeMillis() / 1000)
        out.write(0x80 or FROM); out.write(1); out.write(0x81)             // From: insert-address (the carrier fills it in)
        to.forEach { out.write(0x80 or TO); text(toAddress(it)) }
        out.write(0x80 or 0x0A); out.write(0x80)                          // X-Mms-Message-Class: personal
        out.write(0x80 or 0x06); out.write(0x81)                          // X-Mms-Delivery-Report: no
        out.write(0x80 or 0x10); out.write(0x81)                          // X-Mms-Read-Report: no

        val smil = Part("application/smil", "smil.xml", 106, smil(parts).toByteArray())
        val all = listOf(smil) + parts
        // Content-Type: multipart/related; start=<smil>; type=application/smil
        val ct = ByteArrayOutputStream().apply {
            write(0x80 or 0x33)
            write(0x80 or 0x0A); write("<smil>".toByteArray()); write(0)      // Start
            write(0x80 or 0x09); write("application/smil".toByteArray()); write(0)   // Type
        }.toByteArray()
        out.write(0x80 or CONTENT_TYPE); valueLength(out, ct.size); out.write(ct)

        uintvar(out, all.size)
        all.forEachIndexed { i, p ->
            val id = if (i == 0) "smil" else "part$i"
            val headers = ByteArrayOutputStream().apply {
                write(partContentType(p))
                write(0x80 or 0x40); write('"'.code); write("<$id>".toByteArray()); write(0)        // Content-ID
                write(0x8E); write(p.name.ifEmpty { id }.toByteArray()); write(0)                   // Content-Location
            }.toByteArray()
            uintvar(out, headers.size); uintvar(out, p.data.size)
            out.write(headers); out.write(p.data)
        }
        return out.toByteArray()
    }

    /** A phone number as an MMS address ("+15551234567/TYPE=PLMN"); an email stays as it is. */
    private fun toAddress(a: String): String {
        val clean = a.filter { it.isDigit() || it == '+' }
        return if ('@' in a || clean.isEmpty()) a else "$clean/TYPE=PLMN"
    }

    private fun partContentType(p: Part): ByteArray = ByteArrayOutputStream().apply {
        if (p.isText) {   // text/plain; charset=utf-8
            write(3); write(0x80 or 0x03); write(0x81); write(0x80 or 106)
        } else {
            val type = p.contentType.toByteArray()
            write(type); write(0)
        }
    }.toByteArray()

    /** One slide: the picture(s) then the text, as phones lay them out. */
    private fun smil(parts: List<Part>): String {
        val body = parts.mapIndexed { i, p ->
            val src = p.name.ifEmpty { "part${i + 1}" }
            if (p.isText) "<text src=\"$src\" region=\"Text\"/>" else "<img src=\"$src\" region=\"Image\"/>"
        }.joinToString("")
        return "<smil><head><layout><root-layout/><region id=\"Image\" top=\"0\" left=\"0\" height=\"80%\" width=\"100%\" fit=\"meet\"/>" +
            "<region id=\"Text\" top=\"80%\" left=\"0\" height=\"20%\" width=\"100%\" fit=\"scroll\"/></layout></head>" +
            "<body><par dur=\"5000ms\">$body</par></body></smil>"
    }

    private fun uintvar(out: ByteArrayOutputStream, value: Int) {
        val bytes = mutableListOf(value and 0x7F)
        var v = value ushr 7
        while (v > 0) { bytes.add(0, (v and 0x7F) or 0x80); v = v ushr 7 }
        bytes.forEach { out.write(it) }
    }

    private fun valueLength(out: ByteArrayOutputStream, n: Int) { if (n <= 30) out.write(n) else { out.write(31); uintvar(out, n) } }

    private fun longInteger(out: ByteArrayOutputStream, v: Long) {
        var n = v; val bytes = ArrayDeque<Int>()
        do { bytes.addFirst((n and 0xFF).toInt()); n = n ushr 8 } while (n > 0)
        out.write(bytes.size); bytes.forEach { out.write(it) }
    }

    // ------------------------------------------------------------------ headers
    private class Headers {
        var type = 0; var transactionId = ""; var contentLocation = ""; var from = ""; var subject = ""; var messageId = ""
        var date = 0L; var contentType = ""; val to = mutableListOf<String>(); val cc = mutableListOf<String>()
    }

    /** Header fields up to and including Content-Type, which is always last: the body follows it. */
    private fun headers(r: Reader): Headers {
        val h = Headers()
        while (r.has()) {
            val field = r.byte()
            if (field and 0x80 == 0) { r.skipTextHeader(field); continue }   // an application header "Name: value"
            when (field and 0x7F) {
                MESSAGE_TYPE -> h.type = r.byte()
                TRANSACTION_ID -> h.transactionId = r.text()
                CONTENT_LOCATION -> h.contentLocation = r.text()
                MESSAGE_ID -> h.messageId = r.text()
                FROM -> h.from = r.from()
                TO -> h.to += address(r.encodedString())
                CC -> h.cc += address(r.encodedString())
                BCC -> r.encodedString()
                SUBJECT -> h.subject = r.encodedString()
                DATE -> h.date = r.longInteger()
                CONTENT_TYPE -> { h.contentType = r.contentType().type; return h }
                else -> r.skipValue()
            }
        }
        return h
    }

    /** "+15551234567/TYPE=PLMN" -> "+15551234567". */
    private fun address(raw: String) = raw.substringBefore("/TYPE=").trim()

    // ------------------------------------------------------------------ body
    private fun multipart(r: Reader): List<Part> {
        val count = r.uintvar()
        val parts = mutableListOf<Part>()
        repeat(count) {
            val headersLength = r.uintvar()
            val dataLength = r.uintvar()
            val headersEnd = r.pos + headersLength
            val type = r.contentType()
            var name = type.name
            while (r.pos < headersEnd) {   // part headers: Content-Location (0x8E) gives the file name
                val field = r.peek()
                if (field == 0x8E) { r.byte(); name = name.ifEmpty { r.text() } } else if (field and 0x80 != 0) { r.byte(); r.skipValue() } else r.skipTextHeader(r.byte())
            }
            r.pos = headersEnd
            parts += Part(type.type, name, type.charset, r.bytes(dataLength))
        }
        return parts
    }

    // ------------------------------------------------------------------ WSP primitives
    private class ContentType(val type: String, val charset: Int, val name: String)

    /** WAP-assigned content type numbers (WSP table 40), the ones MMS uses. */
    private val TYPES = mapOf(
        0x00 to "*/*", 0x01 to "text/*", 0x02 to "text/html", 0x03 to "text/plain", 0x07 to "text/x-vcard",
        0x1C to "image/*", 0x1D to "image/gif", 0x1E to "image/jpeg", 0x1F to "image/tiff", 0x20 to "image/png",
        0x21 to "image/vnd.wap.wbmp", 0x22 to "application/vnd.wap.multipart.*", 0x23 to "application/vnd.wap.multipart.mixed",
        0x26 to "application/vnd.wap.multipart.alternative", 0x33 to "application/vnd.wap.multipart.related",
        0x3E to "application/vnd.wap.mms-message",
    )

    private fun charsetName(mib: Int) = when (mib) {
        3 -> "US-ASCII"; 4 -> "ISO-8859-1"; 106 -> "UTF-8"; 113 -> "GBK"; 114 -> "GB18030"; 2025 -> "GB2312"
        2026 -> "Big5"; 1000 -> "UTF-16BE"; 1013 -> "UTF-16BE"; 1014 -> "UTF-16LE"; 1015 -> "UTF-16"; 17 -> "Shift_JIS"
        else -> "UTF-8"
    }

    fun decode(data: ByteArray, mib: Int): String =
        runCatching { String(data, Charset.forName(charsetName(mib))) }.getOrElse { String(data, Charsets.UTF_8) }.trimEnd('\u0000')

    private class Reader(val buf: ByteArray) {
        var pos = 0
        fun has() = pos < buf.size
        fun peek() = buf[pos].toInt() and 0xFF
        fun byte() = buf[pos++].toInt() and 0xFF
        fun bytes(n: Int): ByteArray { val end = minOf(pos + n, buf.size); return buf.copyOfRange(pos, end).also { pos = end } }
        fun rest() = bytes(buf.size - pos)

        fun uintvar(): Int {
            var v = 0
            while (true) { val b = byte(); v = (v shl 7) or (b and 0x7F); if (b and 0x80 == 0) return v }
        }

        /** Null-terminated text; a leading quote (0x7F or ") is not part of it. */
        fun rawText(): ByteArray {
            if (has() && (peek() == 0x7F || peek() == 0x22)) pos++
            val out = ByteArrayOutputStream()
            while (has()) { val b = byte(); if (b == 0) break; out.write(b) }
            return out.toByteArray()
        }
        fun text() = String(rawText(), Charsets.UTF_8)

        /** Value-length: 0–30 itself, or 31 followed by a uintvar. */
        fun valueLength(): Int { val b = byte(); return if (b == 31) uintvar() else b }

        fun longInteger(): Long {
            val b = peek()
            if (b >= 0x80) return (byte() and 0x7F).toLong()   // short-integer form
            val n = byte(); var v = 0L
            repeat(n) { v = (v shl 8) or byte().toLong() }
            return v
        }

        fun integer(): Int = if (peek() >= 0x80) byte() and 0x7F else longInteger().toInt()

        /** Encoded-string-value: plain text, or [length, charset, text]. */
        fun encodedString(): String {
            if (peek() > 31) return text()
            val length = valueLength()
            val end = pos + length
            val charset = integer()
            val data = rawText()
            pos = end
            return decode(data, charset)
        }

        /** From: [length, 0x80 + address] or [length, 0x81 "insert address"]. */
        fun from(): String {
            val length = valueLength(); val end = pos + length
            val token = byte()
            val value = if (token == 0x80) address(encodedString()) else ""
            pos = end
            return value
        }

        fun contentType(): ContentType {
            val b = peek()
            if (b >= 0x80) return ContentType(TYPES[byte() and 0x7F] ?: "application/octet-stream", 106, "")
            if (b > 31) return ContentType(text().lowercase(), 106, "")
            val length = valueLength()
            return general(pos + length)
        }

        /** [length] media-type parameters…, up to `end`. */
        private fun general(end: Int): ContentType {
            val type = if (peek() >= 0x80) TYPES[byte() and 0x7F] ?: "application/octet-stream"
                       else if (peek() > 31) text().lowercase() else { pos = end; "application/octet-stream" }
            var charset = 106; var name = ""
            while (pos < end) {
                val p = peek()
                if (p >= 0x80) {
                    byte()
                    when (p and 0x7F) {
                        0x01 -> charset = integer()                       // Charset
                        0x05, 0x17, 0x18, 0x19 -> name = text()           // Name, Filename
                        else -> skipValue()
                    }
                } else { text(); if (pos < end) skipValue() }             // untyped parameter: name, value
            }
            pos = end
            return ContentType(type, charset, name)
        }

        /** Skips one value of any form (short-integer, text, or value-length + data). */
        fun skipValue() {
            if (!has()) return
            val b = peek()
            when {
                b >= 0x80 -> pos++
                b > 31 -> rawText()
                else -> { val n = valueLength(); pos += n }
            }
        }

        /** "Name: value" header with a text name: the name started with `first`. */
        fun skipTextHeader(first: Int) {
            if (first != 0) while (has() && byte() != 0) Unit
            skipValue()
        }
    }
}
