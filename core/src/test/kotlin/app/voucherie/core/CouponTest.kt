package app.voucherie.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class CouponTest {
    private fun coupon(title: String, amount: String? = null, expires: String? = null, description: String = "", code: String = "", folder: String = "") =
        Coupon(title, "v", CouponData(title, description, amount, "CHF", expires, code, folder = folder))

    private val coffee = coupon("Café Zürich", "12.00", "2027-03-01", "two coffees", "XK-77", "Food")
    private val books = coupon("Bookshop", "100.00", "2027-01-10", "any café guide")
    private val cinema = coupon("cinema", null, null, "one ticket", folder = "Fun")
    private val all = listOf(coffee, books, cinema)

    private fun ids(q: ListQuery) = all.query(q) { "Family" }.map { it.id }

    @Test
    fun `searches everything by default, ignoring case and accents`() {
        assertEquals(setOf("Café Zürich", "Bookshop"), ids(ListQuery("CAFE")).toSet())
        assertEquals(listOf("Café Zürich"), ids(ListQuery("xk-77")))
        assertEquals(listOf("Café Zürich"), ids(ListQuery("coffees zurich")))
        assertEquals(3, ids(ListQuery("family")).size)
        assertEquals(emptyList<String>(), ids(ListQuery("nothing")))
    }

    @Test
    fun `search can be limited to title or description`() {
        assertEquals(listOf("Café Zürich"), ids(ListQuery("cafe", SearchScope.TITLE)))
        assertEquals(listOf("Bookshop"), ids(ListQuery("cafe", SearchScope.DESCRIPTION)))
    }

    @Test
    fun `sorts, with missing values always last`() {
        assertEquals(listOf("Bookshop", "Café Zürich", "cinema"), ids(ListQuery(sortBy = SortBy.NAME)))
        assertEquals(listOf("cinema", "Café Zürich", "Bookshop"), ids(ListQuery(sortBy = SortBy.NAME, descending = true)))
        assertEquals(listOf("Café Zürich", "Bookshop", "cinema"), ids(ListQuery(sortBy = SortBy.AMOUNT)))
        assertEquals(listOf("Bookshop", "Café Zürich", "cinema"), ids(ListQuery(sortBy = SortBy.AMOUNT, descending = true)))
        assertEquals(listOf("Bookshop", "Café Zürich", "cinema"), ids(ListQuery(sortBy = SortBy.EXPIRY)))
        assertEquals(listOf("Café Zürich", "Bookshop", "cinema"), ids(ListQuery(sortBy = SortBy.EXPIRY, descending = true)))
    }

    @Test
    fun `filters by folder`() = assertEquals(listOf("Café Zürich"), ids(ListQuery(folder = "food")))

    @Test
    fun `parses amounts the way people type them`() {
        for ((text, value) in mapOf(
            "25" to "25.00", "25.5" to "25.50", "25,50" to "25.50", " 1'250.00 " to "1250.00", "1’250" to "1250.00",
            "1.250,00" to "1250.00", "1,250.75" to "1250.75", "0.05" to "0.05", "25." to "25.00",
        )) assertEquals(text, value, Amounts.parse(text)?.toPlainString())
        for (bad in listOf("", "abc", "-5", "1,250", "1.2.3.4x", ".", "1e5")) assertNull(bad, Amounts.parse(bad))
    }

    @Test
    fun `percentages are whole numbers`() {
        fun percent(text: String) = Amounts.parsePercentage(text)?.toPlainString()
        assertEquals("20", percent("20"))
        assertEquals("20", percent("20.00"))
        assertEquals("100", percent(" 100 % "))
        for (bad in listOf("0", "101", "12.5", "-5", "x", "")) assertNull(bad, percent(bad))
        assertEquals("20%", Amounts.format("20.00".toBigDecimal(), "%"))
        assertEquals("100%", Amounts.format("100".toBigDecimal(), "%"))
        assertEquals("not rounded, that would be a wrong discount", "12.5%", Amounts.format("12.50".toBigDecimal(), "%"))
        assertEquals("CHF 20.00", Amounts.format("20".toBigDecimal(), "CHF"))
    }

    @Test
    fun `percentages are found, and sorted after money`() {
        fun of(title: String, amount: String?, currency: String?) = Coupon(title, "v", CouponData(title, amount = amount, currency = currency))
        val list = listOf(of("a", null, null), of("b", "20", "%"), of("c", "50.00", "CHF"), of("d", "5.00", "EUR"), of("e", "10", "%"))
        assertEquals("dceba", list.query(ListQuery(sortBy = SortBy.AMOUNT)).joinToString("") { it.id })
        assertEquals("cdbea", list.query(ListQuery(sortBy = SortBy.AMOUNT, descending = true)).joinToString("") { it.id })
        assertEquals("b", list.query(ListQuery("20%")).single().id)
    }

    @Test
    fun `fields of newer versions survive a merge`() {
        fun data(text: String) = CouponData.decode(text.toByteArray())
        val base = data("""{"title":"A","x":1,"y":1}""")
        val merged = mergeCoupons(base, base.copy(title = "B"), data("""{"title":"A","x":2,"y":1,"z":[3]}"""))
        assertFalse(merged.conflict)
        assertEquals(data("""{"title":"B","x":2,"y":1,"z":[3]}"""), merged.data)
        assertEquals(merged.data, CouponData.decode(merged.data.encode()))
    }

    @Test
    fun `merges edits to different fields`() {
        val base = coffee.data
        val merged = mergeCoupons(base, base.copy(title = "Cafe"), base.copy(amount = "6.00"))
        assertEquals(base.copy(title = "Cafe", amount = "6.00"), merged.data)
        assertFalse(merged.conflict)
    }

    @Test
    fun `when both redeem, the lower amount wins and the user is told`() {
        val base = books.data
        for ((mine, theirs) in listOf("50.00" to "80.00", "80.00" to "50.00")) {
            val merged = mergeCoupons(base, base.copy(amount = mine), base.copy(amount = theirs))
            assertEquals("50.00", merged.data.amount)
            assertTrue(merged.conflict)
        }
        assertFalse(mergeCoupons(base, base.copy(amount = "50.00"), base.copy(amount = "50.00")).conflict)
    }

    // ---- reminders ----

    private val settings = ReminderSettings()
    private val expiry = LocalDate.parse("2027-01-10")
    private fun due(day: LocalDate, handled: Set<String> = emptySet(), s: ReminderSettings = settings) = Reminders.due(all, s, day, handled)
        .filter { it.coupon.id == "Bookshop" }

    @Test
    fun `reminds two weeks and two days before, once each`() {
        var handled = emptySet<String>()
        val notified = (30L downTo -5L).filter { before ->
            due(expiry.minusDays(before), handled).onEach { handled = handled + it.handled }.isNotEmpty()
        }
        assertEquals(listOf(14L, 2L), notified)
    }

    @Test
    fun `reminder days are configurable`() {
        val custom = settings.copy(daysBefore = setOf(30, 0))
        assertEquals(30, due(expiry.minusDays(30), s = custom).single().daysLeft)
        assertEquals(0, due(expiry, s = custom).single().daysLeft)
        assertTrue(due(expiry, s = custom.copy(enabled = false)).isEmpty())
    }

    @Test
    fun `missed reminders are combined into one, and not sent after expiry`() {
        assertEquals(1, due(expiry.minusDays(1)).single().daysLeft)
        assertEquals(2, due(expiry.minusDays(1)).single().handled.size)
        assertTrue(due(expiry.plusDays(1)).isEmpty())
    }

    @Test
    fun `a new expiry date starts reminders again`() {
        val handled = due(expiry.minusDays(1)).single().handled
        assertEquals(handled, Reminders.prune(handled, all))
        val moved = listOf(books.copy(data = books.data.copy(expires = "2027-02-10")))
        assertTrue(Reminders.prune(handled, moved).isEmpty())
        assertEquals(1, Reminders.due(moved, settings, LocalDate.parse("2027-01-27"), handled).size)
    }

    @Test
    fun `next check is today or tomorrow at the chosen time, also across daylight saving`() {
        val zone = ZoneId.of("Europe/Zurich")
        val nine = LocalTime.of(9, 0)
        val early = ZonedDateTime.of(2027, 3, 27, 8, 0, 0, 0, zone)
        assertEquals(early.with(nine), Reminders.nextCheck(settings, early))
        assertEquals(ZonedDateTime.of(2027, 3, 28, 9, 0, 0, 0, zone), Reminders.nextCheck(settings, early.with(nine)))
    }
}
