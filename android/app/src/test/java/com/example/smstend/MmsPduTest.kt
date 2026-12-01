package com.example.smstend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Hand-built PDUs in the OMA MMS encoding, as carriers send them. */
class MmsPduTest {
    private fun pdu(build: ByteArrayOutputStream.() -> Unit) = ByteArrayOutputStream().apply(build).toByteArray()
    private fun ByteArrayOutputStream.b(vararg v: Int) = v.forEach { write(it) }
    private fun ByteArrayOutputStream.text(s: String) { write(s.toByteArray()); write(0) }
    private fun ByteArrayOutputStream.uintvar(v: Int) {
        val out = mutableListOf(v and 0x7F); var x = v shr 7
        while (x > 0) { out.add(0, (x and 0x7F) or 0x80); x = x shr 7 }
        out.forEach { write(it) }
    }

    @Test fun notification() {
        val p = pdu {
            b(0x8C, 0x82)                          // Message-Type: m-notification-ind
            b(0x98); text("T12345")                // Transaction-Id
            b(0x8D, 0x92)                          // MMS-Version 1.2
            val from = "+15551234567/TYPE=PLMN".toByteArray()
            b(0x89, from.size + 2, 0x80); write(from); write(0)   // From: length, address-present, text
            b(0x8A, 0x80)                          // Message-Class: personal
            b(0x8E, 0x02, 0x40, 0x00)              // Message-Size 16384
            b(0x88, 0x05, 0x81, 0x03, 0x01, 0x51, 0x80)          // Expiry: relative 86400
            b(0x83); text("http://mms.example.net/get?id=abc")   // Content-Location
        }
        val n = MmsPdu.parseNotification(p)
        assertNotNull(n)
        assertEquals("http://mms.example.net/get?id=abc", n!!.contentLocation)
        assertEquals("T12345", n.transactionId)
        assertEquals("+15551234567", n.from)
    }

    @Test fun retrieveConfWithTextAndPicture() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
        val hello = "你好 there 👋".toByteArray()
        val p = pdu {
            b(0x8C, 0x84)                          // m-retrieve-conf
            b(0x98); text("T1")
            b(0x8D, 0x92)
            b(0x8B); text("MSG-1")                 // Message-ID
            b(0x85, 0x04, 0x65, 0x4A, 0x3B, 0x00)  // Date (seconds)
            val from = "+8613800000000/TYPE=PLMN".toByteArray()
            b(0x89, from.size + 2, 0x80); write(from); write(0)
            b(0x97); text("+15550001111/TYPE=PLMN")           // To
            val subject = "Photo".toByteArray()
            b(0x96, subject.size + 2, 0xEA); write(subject); write(0)   // Subject, charset utf-8 (106)
            b(0x84, 0x09, 0xB3, 0x8A); text("<smil>")          // Content-Type: multipart.related; start=<smil>
            uintvar(2)                             // two parts
            // part 1: text/plain; charset=utf-8, Content-Location "text.txt"
            val h1 = ByteArrayOutputStream().apply { b(0x03, 0x83, 0x81, 0xEA); b(0x8E); text("text.txt") }.toByteArray()
            uintvar(h1.size); uintvar(hello.size); write(h1); write(hello)
            // part 2: image/jpeg, name "pic.jpg"
            val h2 = ByteArrayOutputStream().apply { b(0x0A, 0x9E, 0x85); text("pic.jpg") }.toByteArray()
            val h2full = ByteArrayOutputStream().apply { write(h2) }.toByteArray()
            uintvar(h2full.size); uintvar(jpeg.size); write(h2full); write(jpeg)
        }
        val m = MmsPdu.parseRetrieveConf(p)
        assertNotNull(m)
        m!!
        assertEquals("+8613800000000", m.from)
        assertEquals(listOf("+15550001111"), m.to)
        assertEquals("Photo", m.subject)
        assertEquals(0x654A3B00L, m.date)
        assertEquals(2, m.parts.size)
        assertEquals("text/plain", m.parts[0].contentType)
        assertEquals("你好 there 👋", m.text)
        assertEquals("image/jpeg", m.parts[1].contentType)
        assertEquals("pic.jpg", m.parts[1].name)
        assertEquals(jpeg.toList(), m.parts[1].data.toList())
    }
}
