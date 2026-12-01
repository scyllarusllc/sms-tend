package com.example.smstend

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Base64 as JB

/** Same vectors as website/tests (private.py reference) and the browser: all three must agree byte for byte. */
class PrivateModeTest {
    private fun u(s: String) = JB.getUrlDecoder().decode(s)
    private fun e(b: ByteArray) = JB.getUrlEncoder().withoutPadding().encodeToString(b)

    @Test fun matchesReferenceVectors() {
        val pw = "correct horse 电池"
        assertEquals("HGhxQap6pQp5nFwbDob9R1baJaxpDGUluMwGMVlbA40", e(PrivateMode.derive(pw, u("c2FsdC1vbmUtMTZieXRlcw"), 1000)))
        val key = PrivateMode.derive(pw, u("c2FsdC10d28tMTZieXRlcw"), 1000)
        assertEquals("_p1O3ppROI6uGhpq0_-C5dccJF-2Nx0GGLQe-BMJEuM", e(key))
        val keys = PrivateMode.keys(key)
        val plain = "{\"a\":\"+15550142\",\"b\":\"Dinner at 7? 晚饭\",\"n\":\"Emma\"}"
        val cipher = "e1.AAECAwQFBgcICQoLFZmQoUkDA5RQqKLEZhj_6lt_j75hQAcRwYVhKcpOvfefmOu_zlCBIvXzGWoYhD3aFm1C3Lu7yGD8rr5mwirqX9SaykyEiw"
        assertEquals(cipher, PrivateMode.encrypt(keys, plain, u("AAECAwQFBgcICQoL")))
        assertEquals(plain, PrivateMode.decrypt(keys, cipher))
        assertEquals("h1.e8crfaGjsWyMiP1lrbkJxA", PrivateMode.tag(keys, "5550142"))
    }
}
