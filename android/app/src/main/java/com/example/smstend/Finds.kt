package com.example.smstend

import java.util.Calendar

/**
 * What can be acted on in an SMS: verification codes, links, email addresses, phone numbers (with extension),
 * parcel tracking numbers and dates. Plain Kotlin, no Android, so FindsTest can check it.
 */
object Finds {
    enum class Kind { CODE, EMAIL, LINK, PHONE, TRACKING, DATE }

    /** [value] is what to use (the full URL, the code, the number); [extension] for phones, [time] for dates. */
    data class Item(val kind: Kind, val start: Int, val end: Int, val value: String,
                    val extension: String = "", val time: Long = 0, val allDay: Boolean = false)

    private const val TLDS = "com|cn|net|org|io|co|me|cc|top|xyz|info|app|dev|gov|edu|us|uk|hk|tw|jp|kr|sg|ly|gl|gd|so|vip|shop|site|link|club|tv|ai|im|la|ws|in|de|fr|ca|au|ru|biz|mobi|tk|ml|ga|cf|online|store|tech|fun|wang|ink|ren|xin|tel|pro|asia"
    private val LINK = Regex(
        "(https?://[\\x21-\\x7e]+)|(?<![@A-Za-z0-9_.-])((?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)+(?:$TLDS)(?::\\d{2,5})?(?:/[\\x21-\\x7e]*)?)(?![A-Za-z0-9_.-]*[a-z0-9])",
        RegexOption.IGNORE_CASE)

    private val EMAIL = Regex("[A-Za-z0-9._%+-]+@(?:[A-Za-z0-9-]+\\.)+[A-Za-z]{2,}")

    // Only shapes that are clearly phone numbers, so amounts, dates and codes stay text: +international, Chinese
    // mobiles, landlines with area code, 400/800 and 95xxx service lines, and North American 3-3-4.
    private val PHONE = Regex("(?<![A-Za-z0-9.,/_-])(?:\\+\\d[\\d -]{6,16}\\d|1[3-9]\\d{9}|0\\d{2,3}-\\d{7,8}|[48]00-?\\d{3}-?\\d{4}|95\\d{3}|(?:\\+1[ -]?)?(?:\\(\\d{3}\\) ?|\\d{3}-)\\d{3}-\\d{4})(?![A-Za-z0-9_/-]|[.,]\\d| ?元)")

    private val EXTENSION = Regex("^ ?(?:转|分机|ext\\.? ?) ?(\\d{2,6})", RegexOption.IGNORE_CASE)

    private val CODE_WORD = Regex("验证码|验证密码|校验码|动态码|动态密码|确认码|登录码|安全码|verification|passcode|one[- ]time|\\bOTP\\b|\\bcode\\b", RegexOption.IGNORE_CASE)
    // 4 to 8 digits (or "G-123456") standing alone: not part of an amount, date, longer number or account tail.
    private val CODE = Regex("(?<![A-Za-z0-9.,/¥￥$])(?<!\\d:)(?<!尾号)(?:G-)?(\\d{4,8})(?![A-Za-z0-9]|[.,:/-]\\d| ?[元年位])")

    private val PARCEL_WORD = Regex("快递|运单|单号|包裹|tracking|parcel|shipment", RegexOption.IGNORE_CASE)
    private val TRACKING = Regex("(?<![A-Za-z0-9])(?:(?:SF|JD|YT|JT|ZT)[A-Z]?\\d{10,15}|1Z[A-Z0-9]{16}|\\d{12,22})(?![A-Za-z0-9])")

    private val DATE = Regex("(?<![\\d-])(?:(20\\d\\d)(?:-|/|年))?(\\d{1,2})(?:(?<=20\\d\\d[-/]\\d{1,2})[-/]|月)(\\d{1,2})(?:日|号)?(?:[ T]?(\\d{1,2})[:：](\\d{2}))?(?![\\d-])")

    /** The verification code in [body], or null: only when the text says it carries one. */
    fun code(body: String): Item? {
        val words = CODE_WORD.findAll(body).toList()
        if (words.isEmpty()) return null
        val best = CODE.findAll(body).minByOrNull { m ->
            words.minOf { w -> if (m.range.first > w.range.last) m.range.first - w.range.last else (w.range.first - m.range.last) * 2 }
        } ?: return null
        return Item(Kind.CODE, best.groups[1]!!.range.first, best.range.last + 1, best.groupValues[1])
    }

    /** Everything in [body], without overlaps. [sentAt] gives the year of a date written without one. */
    fun all(body: String, sentAt: Long): List<Item> {
        val found = mutableListOf<Item>()
        fun add(item: Item) { if (found.none { item.start < it.end && it.start < item.end }) found += item }
        for (m in EMAIL.findAll(body)) add(Item(Kind.EMAIL, m.range.first, m.range.last + 1, m.value))
        for (m in LINK.findAll(body)) {
            var url = m.value
            // Sentence punctuation after a link is not part of it; ")" stays only when it closes a "(" inside.
            while (url.isNotEmpty() && (url.last() in ".,;:!?'\"]}>" || (url.last() == ')' && url.count { it == '(' } < url.count { it == ')' })))
                url = url.dropLast(1)
            if (url.isEmpty()) continue
            add(Item(Kind.LINK, m.range.first, m.range.first + url.length, if (m.groups[1] != null) url else "http://$url"))
        }
        code(body)?.let(::add)
        if (PARCEL_WORD.containsMatchIn(body))
            for (m in TRACKING.findAll(body)) add(Item(Kind.TRACKING, m.range.first, m.range.last + 1, m.value))
        for (m in PHONE.findAll(body)) {
            val ext = EXTENSION.find(body.substring(m.range.last + 1))
            add(Item(Kind.PHONE, m.range.first, m.range.last + 1 + (ext?.value?.length ?: 0), m.value, ext?.groupValues?.get(1).orEmpty()))
        }
        for (m in DATE.findAll(body)) date(m, sentAt)?.let(::add)
        return found.sortedBy { it.start }
    }

    private fun date(m: MatchResult, sentAt: Long): Item? {
        val (year, month, day, hour, minute) = m.destructured
        val mo = month.toInt(); val d = day.toInt()
        val h = hour.toIntOrNull(); val min = minute.toIntOrNull() ?: 0
        if (mo !in 1..12 || d !in 1..31 || (h != null && (h > 23 || min > 59))) return null
        val at = Calendar.getInstance().apply { timeInMillis = sentAt }
        val sentYear = at.get(Calendar.YEAR)
        at.clear()
        at.set(year.toIntOrNull() ?: sentYear, mo - 1, d, h ?: 9, min)
        // "1月5日" in a December message means next January.
        if (year.isEmpty() && at.timeInMillis < sentAt - 60L * 86_400_000) at.add(Calendar.YEAR, 1)
        return Item(Kind.DATE, m.range.first, m.range.last + 1, m.value, time = at.timeInMillis, allDay = h == null)
    }

    /** The host of a link, shown on its own so a look-alike address is easier to spot. */
    fun domain(url: String) = url.substringAfter("://").substringBefore('/').substringBefore('?').substringAfterLast('@')
}
