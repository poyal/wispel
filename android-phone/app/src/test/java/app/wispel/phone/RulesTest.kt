package app.wispel.phone

import org.junit.Assert.*
import org.junit.Test

class RulesTest {
    @Test
    fun previewKeepsSenderAndBodySeparateAndTruncatesWholeCodePoints() {
        val long = NoticePreview("  민지  ", "🙂".repeat(170))
        assertEquals("민지", long.title)
        assertEquals("🙂".repeat(149) + "…", long.body)
        val missingSender = NoticePreview(null, "회의\n오후 3시")
        assertEquals("", missingSender.title)
        assertEquals("회의 오후 3시", missingSender.body)
        assertEquals("", NoticePreview(null, null).body)
    }
    private fun local(iso: String) = java.time.ZonedDateTime.parse(iso + ":00+09:00[Asia/Seoul]")

    @Test
    fun overnightUsesStartingWeekdayAndExcludesEnd() {
        val sun = QuietWindow(setOf(7), 22 * 60, 7 * 60)
        assertFalse(sun.contains(local("2026-12-06T21:59")))
        assertTrue(sun.contains(local("2026-12-06T22:00")))
        assertTrue(sun.contains(local("2026-12-07T06:59")))
        assertFalse(sun.contains(local("2026-12-07T07:00")))
        assertFalse(sun.contains(local("2026-12-07T23:00")))
    }

    @Test
    fun allDayAndDaytimeRespectSelectedWeekdays() {
        val saturday = local("2026-12-05T15:00")
        assertTrue(QuietWindow(setOf(6), 600, 600).contains(saturday))
        assertFalse(QuietWindow(setOf(7), 600, 600).contains(saturday))
        assertFalse(QuietWindow(emptySet(), 600, 600).contains(saturday))
        assertTrue(QuietWindow(setOf(6), 900, 901).contains(saturday))
        assertFalse(QuietWindow(setOf(6), 899, 900).contains(saturday))
    }
    @Test
    fun missedCallOnlyOnFinalLine() {
        assertEquals("missedCall", Rules.classify("call", listOf("이름\r\n부재중 전화")))
        assertEquals("call", Rules.classify("call", listOf("부재중 전화 안내")))
        assertEquals("sms", Rules.classify("sms", listOf("부재중 전화")))
    }

    @Test
    fun timeBounds() {
        assertFalse(Rules.quiet(1, 60000))
        assertTrue(Rules.quiet(1, 60001))
        assertTrue(Rules.valid(5, Rules.DAY + 4))
        assertFalse(Rules.valid(5, Rules.DAY + 5))
    }

    @Test
    fun allKindsHaveLabels() {
        assertEquals(6, Rules.labels.size)
        assertEquals(6, Rules.labels.values.distinct().size)
    }
}
