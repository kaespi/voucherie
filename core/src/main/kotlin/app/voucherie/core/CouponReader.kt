package app.voucherie.core

import java.time.DateTimeException
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.hypot

/** A line of text on a coupon that lies straight. Positions are in pixels. */
data class TextLine(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float) {
    internal val height get() = bottom - top
    internal val middle get() = (top + bottom) / 2

    companion object {
        /**
         * Turns lines from a photo upright, however the coupon was lying.
         *
         * @param found each text with its corners (x, y) in the picture: top left, top right, bottom right, bottom left, as seen by a reader
         */
        fun upright(found: List<Pair<String, List<Pair<Float, Float>>>>): List<TextLine> {
            var x = 0f
            var y = 0f
            for ((_, corners) in found) { // long lines show the direction best, and count more this way
                x += corners[1].first - corners[0].first
                y += corners[1].second - corners[0].second
            }
            val length = hypot(x, y)
            if (length == 0f) return emptyList()
            val cos = x / length
            val sin = y / length
            return found.map { (text, corners) ->
                val turned = corners.map { (px, py) -> px * cos + py * sin to py * cos - px * sin }
                fun side(a: Int, b: Int, value: (Pair<Float, Float>) -> Float) = (value(turned[a]) + value(turned[b])) / 2
                TextLine(text, side(0, 3) { it.first }, side(0, 1) { it.second }, side(1, 2) { it.first }, side(2, 3) { it.second })
            }
        }
    }
}

/** What could be read from the picture of a coupon. Anything doubtful is left empty. */
data class CouponDraft(
    val title: String = "",
    val description: String = "",
    val expires: LocalDate? = null,
    val amount: String? = null,
    val currency: String? = null,
    val code: String = "",
    val codeFormat: CodeFormat? = null,
) {
    val isEmpty get() = this == CouponDraft()
}

/**
 * Makes sense of the text on a coupon: which line is the store, which date is the last day, what is the code.
 *
 * A wrong value is worse than none, because the user may not notice it and lose the coupon. If the text allows
 * several readings, the field is therefore left empty. Understands English, German, French, Italian, Spanish and Dutch.
 */
object CouponReader {
    /**
     * @param codes QR and bar codes found in the same picture
     * @param knownTitles stores of existing coupons; if one of them is on the coupon, that is most likely it
     * @param monthFirst how to read 03/04/2027, which means a different day in the United States
     */
    fun read(lines: List<TextLine>, codes: List<ScannedCode>, today: LocalDate, knownTitles: Collection<String> = emptyList(), monthFirst: Boolean = false): CouponDraft {
        val page = Page(lines.filter { it.text.isNotBlank() }.sortedBy { it.middle }, today, monthFirst)
        val labelled = page.labelledCodes()
        // A QR code with a web address is often just advertising. A code printed as text takes precedence, unless it is part of the address.
        val drawn = codes.firstOrNull { !it.isWebAddress }
            ?: codes.firstOrNull { code -> labelled.isEmpty() || labelled.any { it.value.compact() in code.text.compact() } }
        val code = drawn?.text ?: labelled.firstOrNull { !it.isPin }?.value ?: labelled.firstOrNull()?.value ?: page.unlabelledCode() ?: codes.firstOrNull()?.text.orEmpty()
        // Gift cards often need a PIN in addition to the bar code.
        val otherCodes = labelled.filter { if (it.isPin) it.value != code else it.value.compact() !in code.compact() }.distinctBy { it.value.compact() }.map { "${it.label}: ${it.value}" }
        val money = page.amount()
        val title = page.title(knownTitles)
        return CouponDraft(
            title = title?.first.orEmpty(),
            description = (page.description(title?.second) + otherCodes).joinToString("\n"),
            expires = page.expiry(),
            amount = money?.first,
            currency = money?.second,
            code = code,
            codeFormat = codes.firstOrNull { it.text == code }?.format,
        )
    }

    /** For comparing codes. Text recognition confuses characters that look alike, so these count as the same. */
    private fun String.compact() = filter(Char::isLetterOrDigit).uppercase().map { lookalikes[it] ?: it }.joinToString("")
    private val lookalikes = mapOf('O' to '0', 'Q' to '0', 'D' to '0', 'I' to '1', 'L' to '1', 'S' to '5', 'B' to '8', 'Z' to '2', 'G' to '6')
}

private class LabelledCode(val label: String, val value: String, val isPin: Boolean)

private class FoundDate(val date: LocalDate, val range: IntRange)

private class Page(private val lines: List<TextLine>, private val today: LocalDate, private val monthFirst: Boolean) {
    private val folded = lines.associateWith { fold(it.text) }
    private val dates = lines.associateWith { findDates(folded.getValue(it)) }
    private val median = lines.map { it.height }.sorted().let { if (it.isEmpty()) 1f else it[it.size / 2].coerceAtLeast(1f) }
    private val usedAsValue = mutableSetOf<TextLine>()

    private fun leftOf(line: TextLine) =
        lines.filter { it !== line && it.right <= line.left + line.height && abs(it.middle - line.middle) < maxOf(it.height, line.height) * 0.6f }.maxByOrNull { it.right }

    private fun rightOf(line: TextLine) =
        lines.filter { it !== line && it.left >= line.right - line.height && abs(it.middle - line.middle) < maxOf(it.height, line.height) * 0.6f }.minByOrNull { it.left }

    private fun overlap(a: TextLine, b: TextLine) = minOf(a.right, b.right) > maxOf(a.left, b.left)
    private fun near(upper: TextLine, lower: TextLine) = lower.middle > upper.middle && lower.top - upper.bottom < 2f * maxOf(upper.height, lower.height)
    private fun above(line: TextLine) = lines.lastOrNull { it !== line && overlap(it, line) && near(it, line) && it.bottom <= line.middle }
    private fun below(line: TextLine) = lines.firstOrNull { it !== line && overlap(it, line) && near(line, it) && it.top >= line.middle }

    // ---- expiration date ----

    private enum class Meaning { NONE, START, VALIDITY, END }

    fun expiry(): LocalDate? {
        val found = mutableListOf<Pair<LocalDate, Meaning>>()
        for (line in lines) {
            val text = folded.getValue(line)
            var from = 0
            for (date in dates.getValue(line)) {
                val before = text.substring(from, date.range.first)
                var meaning = meaning(before)
                if (from > 0 && rangeWord.matches(before)) {
                    found[found.lastIndex] = found.last().first to Meaning.START
                    meaning = Meaning.END
                } else if (from == 0 && meaning == Meaning.NONE) {
                    // The label may be in a column to the left, or above.
                    val label = listOfNotNull(leftOf(line), above(line)).filter { dates.getValue(it).isEmpty() }
                    meaning = label.map { meaning(folded.getValue(it)) }.firstOrNull { it != Meaning.NONE } ?: Meaning.NONE
                }
                found += date.date to meaning
                from = date.range.last + 1
            }
        }
        // Of several last days, the first one is on the safe side.
        found.filter { it.second == Meaning.END }.minByOrNull { it.first }?.let { return it.first }
        val rest = found.filter { it.second == Meaning.VALIDITY }.ifEmpty { found.filter { it.second == Meaning.NONE && it.first >= today } }
        return rest.map { it.first }.distinct().singleOrNull()
    }

    /** The word closest to the date decides: "valid from 1 March until 31 March". */
    private fun meaning(before: String): Meaning {
        fun last(words: Regex) = words.findAll(before).lastOrNull()?.range?.last ?: -1
        val end = last(endWords)
        val start = last(startWords)
        return when {
            end >= 0 && end >= start -> Meaning.END
            start >= 0 -> Meaning.START
            validWords.containsMatchIn(before) -> Meaning.VALIDITY
            else -> Meaning.NONE
        }
    }

    private fun findDates(original: String): List<FoundDate> {
        // Text recognition mixes up "1" and "l", "0" and "o". All replacements keep the length, so positions stay valid.
        val text = misreadDate.replace(original) { it.value.replace('l', '1').replace('i', '1').replace('|', '1').replace('o', '0') }
        val found = mutableListOf<FoundDate>()
        fun search(pattern: Regex, toDate: (List<String>) -> LocalDate?) {
            for (match in pattern.findAll(text)) {
                if (found.any { it.range.first <= match.range.last && match.range.first <= it.range.last }) continue
                // A month alone means its last day, but not if there may have been a day that was not recognised.
                if ((pattern === monthYear || pattern === numericMonthYear) && !beforeMonth.containsMatchIn(text.substring(0, match.range.first))) continue
                val date = try { toDate(match.groupValues) } catch (_: DateTimeException) { null } ?: continue
                if (date.year in 2000..today.year + 30) found += FoundDate(date, match.range)
            }
        }
        fun year(text: String) = text.trim('\'').toInt().let { if (it < 100) 2000 + it else it }
        search(isoDate) { (_, y, m, d) -> LocalDate.of(y.toInt(), m.toInt(), d.toInt()) }
        search(numericDate) { (_, first, separator, second, y) ->
            val a = first.toInt()
            val b = second.toInt()
            val american = b > 12 || (a <= 12 && separator != "." && monthFirst)
            if (american) LocalDate.of(year(y), a, b) else LocalDate.of(year(y), b, a)
        }
        search(dayMonthYear) { (_, d, m, y) -> monthNumber(m)?.let { LocalDate.of(year(y), it, d.toInt()) } }
        search(monthDayYear) { (_, m, d, y) -> monthNumber(m)?.let { LocalDate.of(year(y), it, d.toInt()) } }
        search(monthYear) { (_, m, y) -> monthNumber(m)?.let { YearMonth.of(year(y), it).atEndOfMonth() } }
        search(numericMonthYear) { (_, m, y) -> YearMonth.of(year(y), m.toInt()).atEndOfMonth() }
        return found.sortedBy { it.range.first }
    }

    // ---- codes printed as text ----

    fun labelledCodes(): List<LabelledCode> = buildList {
        for (line in lines) {
            for (label in codeLabel.findAll(line.text)) {
                val rest = line.text.substring(label.range.last + 1)
                val name = label.value.trim(' ', ':', '#', '.')
                val isPin = name.endsWith("PIN", ignoreCase = true)
                val explicit = label.value.contains(':')
                var value = codeAtStart(rest, explicit, isPin)
                if (value == null && rest.isBlank()) {
                    // The code is in a column to the right, or below.
                    val source = listOfNotNull(rightOf(line), below(line)).firstOrNull { codeAtStart(it.text, true, isPin) != null }
                    value = source?.let { codeAtStart(it.text, true, isPin) }
                    if (value != null) usedAsValue += source!!
                }
                if (value != null) {
                    usedAsValue += line
                    add(LabelledCode(name, value, isPin))
                }
            }
        }
    }

    private fun codeAtStart(text: String, explicit: Boolean, isPin: Boolean): String? {
        val words = text.trim().split(Regex("\\s+"))
        val first = words.first().trimEnd('.', ',', ';', ')', '"', '”')
        val letters = first.count(Char::isLetterOrDigit)
        if (letters < (if (isPin) 3 else 2) || findDates(fold(text.trim())).any { it.range.first == 0 }) return null
        val hasDigit = first.any(Char::isDigit)
        if (!hasDigit && !(explicit && first == first.uppercase())) return null
        // Codes are often printed in groups: "ABCD EFGH 1234".
        val groups = words.drop(1).takeWhile { word ->
            word.matches(codeGroup) && (word.any(Char::isDigit) || word.length == first.length) && codeLabel.find("$word:")?.range?.first != 0
        }
        val code = if (first != words.first()) first else (listOf(first) + groups).joinToString(" ")
        return code.takeIf { it.count(Char::isLetterOrDigit) >= if (isPin) 3 else 4 }
    }

    /** A line that consists of nothing but something that can only be a code. */
    fun unlabelledCode(): String? {
        val candidates = lines.filter { line ->
            val text = line.text.trim()
            val characters = text.filter(Char::isLetterOrDigit)
            text.matches(codeLine) && dates.getValue(line).isEmpty() && !amountIn(folded.getValue(line)) && !text.matches(phoneOrTaxNumber) &&
                if (characters.all(Char::isDigit)) characters.length >= 10 else characters.length >= 6 && characters.count(Char::isDigit) >= 2
        }
        return candidates.map { it.text.trim() }.distinct().singleOrNull()?.also { code -> usedAsValue += candidates.filter { it.text.trim() == code } }
    }

    // ---- amount ----

    /** Only if there is exactly one amount: "CHF 10 off if you spend CHF 50" is for the user to sort out. */
    fun amount(): Pair<String, String?>? = lines.flatMap { amountsIn(folded.getValue(it)) }.distinctBy { it.first }.singleOrNull()

    private fun amountIn(text: String) = amountsIn(text).isNotEmpty()

    private fun amountsIn(text: String): List<Pair<String, String?>> = amountMatches(text).mapNotNull { match ->
        if (minimumWords.containsMatchIn(text.substring(0, match.range.first))) return@mapNotNull null
        val value = Amounts.parse(match.groups["value"]!!.value.trim().trimEnd('.', ',')) ?: return@mapNotNull null
        val currency = runCatching { match.groups["currency"]?.value }.getOrNull()
        if (value.signum() > 0) value.toPlainString() to currency?.let(::currencyCode) else null
    }

    private fun amountMatches(text: String) = amounts.flatMap { it.findAll(text) }.fold(emptyList<MatchResult>()) { found, match ->
        if (found.any { it.range.first <= match.range.last && match.range.first <= it.range.last }) found else found + match
    }

    private fun currencyCode(text: String) = when {
        text.startsWith("chf") || text.startsWith("sfr") || text.startsWith("fr") -> "CHF"
        text.startsWith("eur") || text == "€" -> "EUR"
        text == "gbp" || text == "£" -> "GBP"
        else -> "USD"
    }

    // ---- store and description ----

    private val webName: String? = lines.firstNotNullOfOrNull { line ->
        webAddress.find(folded.getValue(line))?.groupValues?.get(1)?.takeIf { it.length >= 3 && it !in mailProviders }
    }

    /** Lines without anything about the store or the offer. */
    private fun isNoise(line: TextLine): Boolean {
        val text = folded.getValue(line)
        val letters = text.count(Char::isLetter)
        return line in usedAsValue || letters < 3 || letters < text.count(Char::isDigit) || dates.getValue(line).isNotEmpty() ||
            webAddress.containsMatchIn(text) || address.containsMatchIn(text) || contact.containsMatchIn(text) || label.containsMatchIn(text) ||
            (text.split(' ').size <= 3 && meaning(text.substringBefore(' ').takeIf { it.length > 4 }.orEmpty()) != Meaning.NONE) // such as "Purchase date", with the date elsewhere
    }

    private fun isAmountOnly(line: TextLine): Boolean {
        val text = folded.getValue(line)
        return amountIn(text) && amounts.fold(text) { rest, pattern -> rest.replace(pattern, "") }.replace(amountLabel, "").count(Char::isLetter) < 3
    }

    /** The name and the line it was found in. */
    fun title(known: Collection<String>): Pair<String, TextLine?>? {
        val everything = " " + lines.joinToString(" ") { words(folded.getValue(it)) } + " "
        known.filter { name -> words(fold(name)).let { it.length >= 3 && " $it " in everything } }.maxByOrNull { it.length }?.let { name ->
            val key = words(fold(name))
            return name to lines.firstOrNull { words(folded.getValue(it)) == key }
        }
        val height = lines.maxOfOrNull { it.bottom }?.coerceAtLeast(1f) ?: return null
        val best = lines.mapNotNull { line ->
            if (isNoise(line) || isAmountOnly(line) || '%' in line.text) return@mapNotNull null
            val name = line.text.replace(voucherWords, " ").trim { !it.isLetterOrDigit() && it != ')' }.replace(Regex("\\s+"), " ")
            val text = fold(name)
            if (text.count(Char::isLetter) < 3 || offerStart.containsMatchIn(text)) return@mapNotNull null
            var score = line.height / median + 0.4f * (1 - line.middle / height)
            if (legalForm.containsMatchIn(name)) score += 0.7f
            if (webName != null && sameName(text, webName)) score += 2f
            if (offerWords.containsMatchIn(text)) score -= 1f
            if (text.split(' ').size > 5) score -= 1f
            Triple(name, line, score)
        }.maxByOrNull { it.third }
        if (webName != null && (best == null || best.third < 1.6f)) return webName.split('-').joinToString(" ") { it.replaceFirstChar(Char::uppercase) } to null
        return best?.let { it.first.take(60) to it.second }
    }

    /** Whether "www.hotel-post.ch" belongs to "Hotel Post". */
    private fun sameName(text: String, web: String): Boolean {
        val a = text.filter(Char::isLetterOrDigit)
        val b = web.filter(Char::isLetterOrDigit)
        return a.length >= 3 && (a in b || b in a)
    }

    /** The most prominent lines, in the order in which they are printed. */
    fun description(titleLine: TextLine?): List<String> {
        val candidates = lines.filter { it !== titleLine && !isNoise(it) && !isAmountOnly(it) }
        val telling = candidates.filter { line -> fold(line.text.replace(voucherWords, "")).count(Char::isLetter) >= 3 || '%' in line.text }.ifEmpty { candidates }
        val tallest = telling.maxOfOrNull { it.height } ?: return emptyList()
        val chosen = telling.filter { it.height >= tallest * 0.55f }.sortedByDescending { it.height }.take(3).toSet()
        return telling.filter { it in chosen }.map { it.text.trim().take(120) }.distinct()
    }

    private companion object {
        fun words(text: String) = text.replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

        val months = listOf(
            "january jan januar janner jaenner janvier janv gennaio gen enero ene januari",
            "february feb februar fevrier fevr fev febbraio febrero februari",
            "march mar marz maerz mrz mars marzo maart",
            "april apr avril avr aprile abril abr",
            "may mai maggio mag mayo mei",
            "june jun juni juin giugno giu junio",
            "july jul juli juillet juil luglio lug julio",
            "august aug aout agosto ago augustus",
            "september sep sept septembre settembre set septiembre",
            "october oct oktober okt octobre ottobre ott octubre",
            "november nov novembre noviembre",
            "december dec dezember dez decembre dicembre dic diciembre",
        ).flatMapIndexed { index, names -> names.split(' ').map { it to index + 1 } }.toMap()

        fun monthNumber(name: String) = months[name]

        // All patterns are applied to text in lower case without accents.
        const val NO_LETTER = "(?<!(?:^|[^a-z])[a-z])" // a single letter in front is probably a misread digit
        const val YEAR = "(20\\d\\d|'?\\d\\d)(?!\\d)"
        val isoDate = Regex("(?<!\\d)(20\\d\\d)\\s?[-./]\\s?(\\d{1,2})\\s?[-./]\\s?(\\d{1,2})(?!\\d)")
        val numericDate = Regex("$NO_LETTER(?<![\\d./-])(\\d{1,2})\\s?([./-])\\s?(\\d{1,2})\\s?\\2\\s?$YEAR(?!\\s?[./-]\\d)")
        val dayMonthYear = Regex("$NO_LETTER(?<!\\d)(\\d{1,2})(?:\\.|st|nd|rd|th|er|°|º)?\\s*(?:de\\s+)?([a-z]{3,10})\\.?,?\\s*(?:del?\\s+)?$YEAR")
        val monthDayYear = Regex("(?<![a-z])([a-z]{3,10})\\.?\\s*(\\d{1,2})(?:st|nd|rd|th)?(?:,\\s*|\\s+)(20\\d\\d)(?!\\d)")
        val monthYear = Regex("(?<![a-z])([a-z]{3,10})\\.?\\s*(20\\d\\d)(?!\\d)")
        val numericMonthYear = Regex("(?<![\\d./-])(0?[1-9]|1[0-2])\\s?[./]\\s?(20\\d\\d)(?!\\d)")
        val misreadDate = Regex(
            "(?<![a-z0-9])[0-9lio|]{1,2}\\s?([./-])\\s?[0-9lio|]{1,2}\\s?\\1\\s?[0-9lio|]{2,4}(?![a-z0-9])|" +
                "(?<![a-z0-9])[0-9lio|]{1,2}(?=(?:\\.|st|nd|rd|th|er)?\\s*(?:de\\s+)?(?:${months.keys.filter { it.length >= 3 }.joinToString("|")})(?![a-z]))",
        )
        val beforeMonth = Regex("(^|:|\\b(until|till|thru|through|expir\\w*|exp|by|before|bis|ablauf\\w*|verfall\\w*|valid|gultig|gueltig|valable|au|jusqu'au|jusqu'en|fin|fine|ende|end|of|al|il|hasta|entro|scad\\w*|tot|de|di))[\\s:.']*$")
        val rangeWord = Regex("\\W*(-|–|—|to|bis|au|al|a|t/m|tot)\\W*")

        val endWords = Regex(
            "\\b(until|till|thru|through|expir\\w*|exp|use by|redeem by|valid to|before|no later than|bis|verfall\\w*|verfallt|ablauf\\w*|lauft ab|spatestens|" +
                "jusqu\\w*|echeance|peremption|avant le|fino al\\w*|entro|scad\\w*|hasta|caduc\\w*|vence|vencimiento|geldig tot|tot|vervalt|vervaldatum)\\b",
        )
        val startWords = Regex(
            "\\b(from|starting|issued?|issue date|purchased?|printed|order(ed)?|invoice|ab|vom|von|seit|ausgestellt|ausstellung\\w*|ausgabedatum|kauf\\w*|gekauft|gedruckt|bestell\\w*|rechnung\\w*|" +
                "du|des|emis\\w*|emission|achat|achete|commande|a partir|dal|dall|emess\\w*|emissione|acquist\\w*|desde|emitid\\w*|compra\\w*|vanaf|uitgegeven|geboren|born|birth\\w*)\\b",
        )
        val validWords = Regex("\\b(valid\\w*|gultig\\w*|gueltig\\w*|einlosbar|valable\\w*|validit\\w*|geldig\\w*|redeem\\w*)\\b")

        val codeLabel = Regex(
            "(?<![\\p{L}\\d])(?:" +
                "(?:(?:gutschein|voucher|gift|coupon|promo\\p{L}*|rabatt|discount|aktions|bon|geschenk|karten|card|serien|serial|aktivierungs|activation|buchungs|booking|redemption|einlöse|" +
                "referenz|reference|zugangs|sicherheits|security|online)[\\s-]*){0,2}(?:code|pin|passwort|password|kennwort)|" +
                "(?:gutschein|voucher|coupon|gift ?card|geschenkkarten?|karten|card|serien|serial|bon)[\\s-]*(?:nummer|number|nr|no|n°)|" +
                "mot de passe|codice(?: \\p{L}+)?|c[oó]digo(?: \\p{L}+)?|(?:numéro|n°|numero) d[ue] (?:bon|carte|buono)" +
                ")(?![\\p{L}\\d])\\.?\\s*[:#]?\\s*",
            RegexOption.IGNORE_CASE,
        )
        val codeGroup = Regex("[A-Z0-9][A-Z0-9-]+")
        val codeLine = Regex("[A-Z0-9]+([ -][A-Z0-9]+)*")
        val phoneOrTaxNumber = Regex("(\\+|0|CHE|ATU|DE|CH|UID|IBAN).*")

        const val NUMBER = "(?<value>\\d{1,3}(?:['’ .,]\\d{3})+(?:[.,]\\d{2})?|\\d+(?:[.,]\\d{1,2})?)(?!\\d)"
        const val CURRENCY = "(?<currency>chf|sfr|fr|eur|euro|euros|€|usd|\\$|gbp|£)"
        val amounts = listOf(
            Regex("(?<![a-z])$CURRENCY\\.?\\s*$NUMBER(?!\\s*%)"),
            Regex("(?<![\\d.,])$NUMBER(?:\\.?[-–—]{1,2})?\\s*$CURRENCY(?![a-z])"),
            Regex("(?<![\\d.,'’])(?<value>\\d{1,3}['’]\\d{3}|\\d{1,5})[.,][-–—]{1,2}(?!\\d)"),
        )
        val amountLabel = Regex("\\b(im wert von|wert|betrag|guthaben|value|amount|worth|valeur|montant|d'une|valore|importo|valor|importe|waarde|of|de|di|del)\\b")
        val minimumWords = Regex("\\b(ab|over|above|minimum|min|mindest\\w*|spend|einkauf\\w*|purchase|from|von|des|a partir|achat|superieur|minimo|spesa|partire|desde|vanaf|statt|instead|was|au lieu)\\b")

        val voucherWords = Regex(
            "(?<![\\p{L}])(geschenk[- ]?gutschein|geschenk[- ]?karte|wert[- ]?gutschein|rabatt[- ]?gutschein|gutschein|gift[- ]?(card|voucher|certificate)|voucher|coupon|bon[- ]cadeau|bon d'achat|" +
                "chèque[- ]cadeau|carte[- ]cadeau|buono( regalo)?|vale( regalo)?|cadeau(bon|kaart)|gift|bon|rabatt|discount)(?![\\p{L}])",
            RegexOption.IGNORE_CASE,
        )
        val offerStart = Regex("^(fur|fuer|for|pour|per|para|voor|im wert|in the amount|value|wert|uber|d'une valeur|del valore|worth|with|mit|avec|con)\\b")
        val offerWords = Regex("\\b(fur|for|pour|per|gratis|free|gratuit\\w*|off|auf|on|sur|personen|persons|people|personnes|persone|your|ihr|ihre|dein|deine|votre|merry|frohe|joyeux|happy|thank|danke|merci|herzlich\\w*|alles gute)\\b")
        val legalForm = Regex("\\b(AG|GmbH|SA|Sàrl|Ltd|Inc|LLC|KG|S\\.?p\\.?A|SRL|BV)\\b\\.?")
        val webAddress = Regex("(?:https?://|www\\.|@|\\b)(?:www\\.)?([a-z0-9-]+)\\.(?:ch|com|de|at|li|fr|it|es|nl|be|lu|uk|co|net|org|eu|shop|app|swiss)\\b")
        val mailProviders = setOf("gmail", "gmx", "bluewin", "outlook", "hotmail", "facebook", "instagram", "youtube", "tiktok", "apple", "google")
        val address = Regex("(?<!\\d)\\d{4,5}\\s+[a-z]{3,}|(strasse|str\\.|gasse|platz|weg|street|road|avenue|allee)\\s*\\d+|^(rue|via|avenue|av\\.)\\s.*\\d")
        val contact = Regex("^(tel|telefon|telephone|phone|fax|mobile|e-?mail|mwst|vat|uid|iban)\\b")
        val label = Regex("^(valid|gultig|gueltig|valable|valido|valida|expir|verfall|ablauf|einlosbar bis|datum|date|ausgestellt|issued|nr|no|code|pin)\\b.{0,14}$|^(valid|expir\\w*|gultig bis|valable jusqu|valido fino)\\b")
    }
}
