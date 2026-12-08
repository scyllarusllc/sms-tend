package com.example.smstend

import com.example.smstend.Finds.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

class FindsTest {
    private val sent = Calendar.getInstance().apply { clear(); set(2026, 11, 8, 10, 0) }.timeInMillis
    private fun values(body: String, kind: Kind) = Finds.all(body, sent).filter { it.kind == kind }.map { it.value }

    @Test fun codes() {
        assertEquals("482913", Finds.code("【招商银行】您的验证码是482913，5分钟内有效。")?.value)
        assertEquals("7731", Finds.code("尾号9643的卡，验证码7731，请勿泄露")?.value)
        assertEquals("123456", Finds.code("G-123456 is your Google verification code.")?.value)
        assertEquals("904512", Finds.code("904512 is your code. Do not share it.")?.value)
        assertEquals("714419", Finds.code("验证密码:714419，您正在为139****9527订购")?.value)
        assertNull(Finds.code("需还款57123.92元，详询4008205555"))
        assertNull(Finds.code("您预订的2026-12-22航班"))
    }

    @Test fun linksAndEmails() {
        assertEquals(listOf("http://cmbt.cn/x9hRgR"), values("可点击 cmbt.cn/x9hRgR 或下载", Kind.LINK))
        assertEquals(listOf("https://b17.cn/AhUuy1"), values("→https://b17.cn/AhUuy1 拒收请回复R", Kind.LINK))
        assertEquals(listOf("a.b@example.com"), values("write a.b@example.com.", Kind.EMAIL))
        assertEquals("evil.com", Finds.domain("http://bank.com@evil.com/x"))
    }

    @Test fun phones() {
        val withExtension = Finds.all("请知悉。021-38896666转33305", sent).single()
        assertEquals("021-38896666", withExtension.value)
        assertEquals("33305", withExtension.extension)
        assertEquals(listOf("4008205555"), values("或详询4008205555办理", Kind.PHONE))
        assertEquals(listOf("+1 (670) 555-0100"), values("Call +1 (670) 555-0100", Kind.PHONE))
        assertEquals(emptyList<String>(), values("需还款57123.92元，订单2026120800123456", Kind.PHONE))
    }

    @Test fun tracking() {
        assertEquals(listOf("SF1234567890123"), values("您的快递SF1234567890123已到达", Kind.TRACKING))
        assertEquals(emptyList<String>(), values("账号123456789012", Kind.TRACKING))
    }

    @Test fun dates() {
        assertEquals(listOf("2026-12-22 09:20"), values("机场2026-12-22 09:20起飞", Kind.DATE))
        assertEquals(listOf("12月05日"), values("账单12月05日到期", Kind.DATE))
        val january = Finds.all("1月5日9:30见", sent).single { it.kind == Kind.DATE }
        assertEquals(2027, Calendar.getInstance().apply { timeInMillis = january.time }.get(Calendar.YEAR))
        assertEquals(emptyList<String>(), values("版本 3-4 和 10/20 元", Kind.DATE))
    }
}
