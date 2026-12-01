package com.example.smstend

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The person key must match the website's (website/app/people.py person_key): pins and folders are stored by it. */
class OrganizeTest {
    @Test fun personKeyMatchesWebsite() {
        assertEquals("5551234567", Organize.key("+1 (555) 123-4567"))
        assertEquals("5551234567", Organize.key("5551234567"))
        assertEquals("15812345678", Organize.key("+86 158 1234 5678"))
        assertEquals("15812345678", Organize.key("8615812345678"))
        assertEquals("15550142", Organize.key("+15550142"))       // too short to have a country code
        assertEquals("72265", Organize.key("72265"))
        assertEquals("me", Organize.key("Me"))
        assertEquals(Organize.key("15812345678"), Organize.key(Organize.key("+8615812345678")))   // a key stays a key
    }

    @Test fun codes() {
        assertTrue(Organize.isCode("[Northwind Bank] Your verification code is 482913. Do not share it."))
        assertTrue(Organize.isCode("【腾讯云】验证码：123456，5分钟内有效"))
        assertTrue(Organize.isCode("Your OTP is 8812"))
        assertFalse(Organize.isCode("Dinner at 7 tonight? I'll book the table"))
        assertFalse(Organize.isCode("Parcel 4417: your delivery arrives today"))          // a number, no code word
        assertFalse(Organize.isCode("Use code SPRING for 20% off"))                       // a code word, no number
        assertFalse(Organize.isCode("Payment of USD 1234.50 approved, code ref"))          // an amount is not a code
    }
}
