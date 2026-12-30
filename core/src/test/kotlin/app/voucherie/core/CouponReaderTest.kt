package app.voucherie.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import kotlin.math.cos
import kotlin.math.sin

class CouponReaderTest {
    private val today = LocalDate.of(2027, 1, 15)

    /** Each line of [text] is one line on the coupon; "3|Hotel Post" is three times as tall as normal text. */
    private fun read(text: String, vararg codes: ScannedCode, known: List<String> = emptyList(), monthFirst: Boolean = false): CouponDraft {
        var top = 0f
        val lines = text.trimIndent().lines().map { line ->
            val size = line.substringBefore('|', "1").toFloat() * 20
            TextLine(line.substringAfter('|'), 50f, top, 50f + size * 0.5f * line.length, top + size).also { top += size * 1.5f }
        }
        return CouponReader.read(lines, codes.toList(), today, known, monthFirst)
    }

    private fun expiry(text: String, monthFirst: Boolean = false) = read(text, monthFirst = monthFirst).expires?.toString()

    @Test
    fun `a German gift voucher`() {
        val draft = read(
            """
            2.5|Hotel Post
            2|GUTSCHEIN
            1.5|Brunch für zwei Personen
            Wert: CHF 120.00
            Gutschein-Nr.: HP-2291-AXQ7
            Ausgestellt am 03.01.2027
            Einlösbar bis 31.12.2028
            Hotel Post AG, Bahnhofstrasse 12, 8001 Zürich
            Tel. 044 123 45 67, www.hotel-post.ch
            """,
        )
        assertEquals(CouponDraft("Hotel Post", "Brunch für zwei Personen", LocalDate.of(2028, 12, 31), "120.00", "CHF", "HP-2291-AXQ7"), draft)
    }

    @Test
    fun `an English coupon with a bar code and a PIN`() {
        val draft = read(
            """
            3|ORELL BOOKS
            1.5|Gift Card
            £25
            Card number: 6331 1000 2000 3000
            PIN: 4821
            Expires: 31 March 2027
            """,
            ScannedCode("6331100020003000", CodeFormat.CODE_128),
        )
        assertEquals(CouponDraft("ORELL BOOKS", "Gift Card\nPIN: 4821", LocalDate.of(2027, 3, 31), "25.00", "GBP", "6331100020003000", CodeFormat.CODE_128), draft)
    }

    @Test
    fun `French and Italian`() {
        val french = read("2|Café du Lac\nBon cadeau\nUn petit-déjeuner pour deux\nValable jusqu'au 1er février 2028\nCode : LAC-7781")
        assertEquals(CouponDraft("Café du Lac", "Un petit-déjeuner pour deux", LocalDate.of(2028, 2, 1), code = "LAC-7781"), french)
        val italian = read("2|Trattoria Bella\nBuono regalo\nCena per due persone\nValido fino al 30 giugno 2027")
        assertEquals(CouponDraft("Trattoria Bella", "Cena per due persone", LocalDate.of(2027, 6, 30)), italian)
    }

    @Test
    fun `dates in many forms`() {
        for (text in listOf("gültig bis 31.12.2027", "Valid until 31/12/2027", "exp. 2027-12-31", "Expires Dec 31, 2027", "31. Dezember 2027", "bis 31. 12. 27", "Valable au 31 déc. 2027", "gültig bis 12/2027", "bis Ende Dezember 2027", "Scade il 31 dicembre 2027", "VALID THRU 31DEC2027")) {
            assertEquals(text, "2027-12-31", expiry(text))
        }
        assertEquals("2027-04-03", expiry("Valid until 03/04/2027"))
        assertEquals("2027-03-04", expiry("Valid until 03/04/2027", monthFirst = true))
        assertEquals("only one reading is possible", "2027-12-31", expiry("Valid until 12/31/2027"))
        assertEquals("the label is above", "2027-05-01", expiry("Valid until\n01.05.2027\nIssued 01.05.2028"))
        for (text in listOf("Valable jusqu'au ler février 2028", "bis Ol.02.2028", "bis l. Februar 2028", "bis 01.O2.2028")) assertEquals("misread: $text", "2028-02-01", expiry(text))
        assertEquals("already expired", "2026-05-01", expiry("Gültig bis 01.05.2026"))
    }

    @Test
    fun `the right one of several dates`() {
        assertEquals("2027-03-31", expiry("Gültig vom 01.03.2027 bis 31.03.2027"))
        assertEquals("2027-03-31", expiry("01.03.2027 - 31.03.2027"))
        assertEquals("2027-03-31", expiry("Valid from 1 March 2027 until 31 March 2027"))
        assertEquals("2028-01-31", expiry("Datum: 10.01.2027\nGültig bis: 31.01.2028"))
        assertEquals("the earlier one is on the safe side", "2027-03-31", expiry("Redeem by 31.03.2027\nExpires 30.04.2027"))
    }

    @Test
    fun `no date is better than a wrong one`() {
        for (text in listOf("01.05.2027\n01.06.2027", "Ausgestellt am 03.02.2027", "Valid from 03.02.2027", "Tel. 01.05.20.27", "gültig bis 31.02.2027", "gültig bis J1 Dezember 2027", "bis # 12.2027", "bis 31.12.", "Version 1.2.2020", "5 Jahre gültig")) {
            assertEquals(text, null, expiry(text))
        }
    }

    @Test
    fun `codes printed as text`() {
        fun code(text: String) = read(text).code
        assertEquals("ABCD EFGH 1234", code("Gutscheincode: ABCD EFGH 1234"))
        assertEquals("WINTER25", code("Use code WINTER25 VALID ONLINE"))
        assertEquals("SOMMER", code("Code: SOMMER"))
        assertEquals("the code is below", "X7K9-22QP", code("Your voucher code\nX7K9-22QP"))
        assertEquals("without a label", "GIFT-2291-AXQ7", code("Kino Rex\nGIFT-2291-AXQ7"))
        assertEquals("4821", code("Kino Rex\nPIN 4821"))
        for (text in listOf("Show this code at checkout", "CODE BEIM BEZAHLEN ZEIGEN", "Code: siehe Rückseite", "Tel. 044 123 45 67", "044 123 45 67", "CHE-123.456.789", "31.12.2027", "Code 31.12.2027", "Order no 12345678", "KINO REX")) {
            assertEquals(text, "", code(text))
        }
    }

    @Test
    fun `the right one of several codes`() {
        val advertising = ScannedCode("https://hotel-post.ch/app", CodeFormat.QR_CODE)
        val ean = ScannedCode("7612345678900", CodeFormat.EAN_13)
        assertEquals("7612345678900", read("Hotel Post", advertising, ean).code)
        assertEquals("HP-2291" to null, read("Code: HP-2291", advertising).let { it.code to it.codeFormat })
        assertEquals("https://hotel-post.ch/app", read("Hotel Post", advertising).code)
        val misread = read("2|Hotel Post\nGutschein-Nr.: HP-2291-AXO7", ScannedCode("HP-2291-AXQ7", CodeFormat.QR_CODE))
        assertEquals("the QR code is right, and the misread copy is not mentioned", "HP-2291-AXQ7" to "", misread.code to misread.description)
        assertEquals("a PIN is kept even if the digits occur in the code", "PIN: 4567", read("PIN: 4567", ean).description)
        val redeem = ScannedCode("https://hotel-post.ch/r/HP2291", CodeFormat.QR_CODE)
        assertEquals("https://hotel-post.ch/r/HP2291" to CodeFormat.QR_CODE, read("Code: HP-2291", redeem).let { it.code to it.codeFormat })
    }

    @Test
    fun amounts() {
        fun amount(text: String) = read(text).let { it.amount to it.currency }
        assertEquals("1250.00" to "CHF", amount("Wert Fr. 1'250.–"))
        assertEquals("50.00" to null, amount("50.-"))
        assertEquals("25.50" to "EUR", amount("25,50 €"))
        assertEquals("10.00" to "USD", amount("$10 off orders over $50"))
        assertEquals("CHF 10 and CHF 20: which one?", null to null, amount("CHF 10 for books\nCHF 20 for games"))
        assertEquals(null to null, amount("20% off\nCall 079 123"))
    }

    @Test
    fun `finding the store`() {
        fun title(text: String, vararg known: String) = read(text, known = known.toList()).title
        assertEquals("known from another coupon", "Kino Rex", title("3|Zwei Tickets\nKINO REX Bern", "Kino Rex", "Kino"))
        assertEquals("Orell", title("1.2|Gültig in allen Filialen für Bücher und mehr\n20% Rabatt\nwww.orell.ch"))
        assertEquals("Kino Rex", title("2|Gutschein Kino Rex\n1.2|Zwei Tickets"))
        assertEquals("the web address confirms it", "Garden Centre", title("2|Spring Sale\n1.2|Garden Centre\nwww.gardencentre.co.uk"))
        assertEquals("", title("Gutschein\n20%\n31.12.2027"))
        assertEquals("", title(""))
    }

    @Test
    fun `labels and values side by side`() {
        val lines = listOf(
            TextLine("Kino Rex", 50f, 0f, 400f, 60f),
            TextLine("Gutscheincode", 50f, 100f, 250f, 120f), TextLine("Gültig bis", 50f, 140f, 200f, 160f), TextLine("Kaufdatum", 50f, 180f, 200f, 200f),
            TextLine("REX-44-81", 400f, 102f, 560f, 122f), TextLine("30.09.2027", 400f, 141f, 560f, 161f), TextLine("30.09.2026", 400f, 182f, 560f, 202f),
        )
        val expected = CouponDraft("Kino Rex", expires = LocalDate.of(2027, 9, 30), code = "REX-44-81")
        assertEquals(expected, CouponReader.read(lines, emptyList(), today))

        // The same coupon, photographed from any side.
        for (degrees in listOf(8, 90, 180, -90, -20)) {
            val angle = Math.toRadians(degrees.toDouble())
            val photo = lines.map { line ->
                line.text to listOf(line.left to line.top, line.right to line.top, line.right to line.bottom, line.left to line.bottom)
                    .map { (x, y) -> (1000 + x * cos(angle) - y * sin(angle)).toFloat() to (1000 + x * sin(angle) + y * cos(angle)).toFloat() }
            }
            assertEquals("$degrees degrees", expected, CouponReader.read(TextLine.upright(photo), emptyList(), today))
        }
    }
}
