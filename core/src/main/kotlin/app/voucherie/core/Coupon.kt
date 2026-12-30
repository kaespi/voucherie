package app.voucherie.core

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.Normalizer
import java.time.LocalDate
import java.util.Locale

/** The largest document the server accepts. */
const val MAX_DOCUMENT_BYTES = 5 * 1024 * 1024

internal val json = Json { ignoreUnknownKeys = true }

/** A PDF, picture or any other file attached to a coupon. [type] is its MIME type. */
@Serializable
data class Document(val id: String, val name: String, val type: String, val size: Int)

/** A document about to be attached, not encrypted yet. */
class NewDocument(val name: String, val type: String, val bytes: ByteArray) {
    init { require(bytes.size <= MAX_DOCUMENT_BYTES) }
}

/**
 * The contents of a coupon. This is what gets encrypted; the server never sees any of it.
 *
 * Coupons are kept for years, and phones with different versions of the app share them. Fields must therefore never be renamed,
 * removed or given another meaning. New ones need a default value and belong here, not into [Document].
 *
 * @property amount plain decimal number such as "25.50"
 * @property currency such as "CHF", or [Amounts.PERCENT] for a discount
 * @property expires ISO date; the coupon is still valid on that day
 * @property codeFormat a [CodeFormat] name if [code] can be drawn as a QR/bar code, null if it is just text
 * @property folder folder name, or "" for none. It travels with the coupon, so a shared coupon sits
 *   in the same folder for everyone in the group.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class CouponData(
    val title: String,
    val description: String = "",
    val amount: String? = null,
    val currency: String? = null,
    val expires: String? = null,
    val code: String = "",
    val codeFormat: String? = null,
    val imageId: String? = null,
    val folder: String = "",
    /** Always written, even if null: without the field, the coupon was edited by version 1.0, which did not know it. */
    @EncodeDefault val document: Document? = null,
    /** Fields added by a newer version of the app. This version does not understand them, but must not lose them. */
    @Transient val unknown: Map<String, JsonElement> = emptyMap(),
) {
    val expiryDate: LocalDate? get() = expires?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    val amountValue: BigDecimal? get() = amount?.toBigDecimalOrNull()
    val isPercentage get() = currency == Amounts.PERCENT
    val amountText: String? get() = amountValue?.let { Amounts.format(it, currency) }

    fun encode(): ByteArray {
        val known = json.encodeToJsonElement(serializer(), this).jsonObject
        return JsonObject(unknown + known).toString().toByteArray()
    }

    companion object {
        private val fields = serializer().descriptor.elementNames.toSet()

        fun decode(bytes: ByteArray): CouponData {
            val all = json.parseToJsonElement(bytes.decodeToString()).jsonObject
            return json.decodeFromJsonElement(serializer(), all).copy(unknown = all - fields)
        }
    }
}

/**
 * A coupon as shown to the user.
 *
 * @property needsReview two people changed the same thing at the same time; the user should check it
 * @property pending has changes that are not on the server yet
 */
data class Coupon(
    val id: String,
    val vaultId: String,
    val data: CouponData,
    val updatedBy: String? = null,
    val pending: Boolean = false,
    val needsReview: Boolean = false,
)

object Amounts {
    const val PERCENT = "%"

    /** The most common ones in Western Europe and America, offered for selection. Any other can be typed. */
    val CURRENCIES = listOf("EUR", "CHF", "GBP", "USD", "CAD", "DKK", "NOK", "SEK", "ISK", "MXN", "BRL")

    /** Accepts "25", "25.5", "25,50", "1'250.00" and "1.250,00". Returns null if it is not a positive amount. */
    fun parse(text: String): BigDecimal? {
        val clean = text.trim().replace(Regex("['’\\s\u00a0]"), "")
        val decimalAt = maxOf(clean.lastIndexOf('.'), clean.lastIndexOf(','))
        val separators = clean.count { it == '.' || it == ',' }
        val decimals = clean.length - decimalAt - 1
        val normalized = when {
            separators == 0 -> clean
            // "1,250" is ambiguous. Refusing is better than storing a voucher a thousand times too small.
            separators == 1 && decimals > 2 -> return null
            decimals <= 2 -> clean.substring(0, decimalAt).filterNot { it == '.' || it == ',' } + "." + clean.substring(decimalAt + 1)
            else -> clean.filterNot { it == '.' || it == ',' }
        }
        if (!Regex("\\d{1,9}(\\.\\d{0,2})?").matches(normalized)) return null
        return BigDecimal(normalized.trimEnd('.')).setScale(2, RoundingMode.UNNECESSARY)
    }

    /** Like [parse], but for a discount: a whole number from 1 to 100. */
    fun parsePercentage(text: String): BigDecimal? =
        parse(text.trim().removeSuffix(PERCENT))?.takeIf { it.signum() > 0 && it <= BigDecimal(100) && isWhole(it) }?.setScale(0)

    private fun isWhole(value: BigDecimal) = value.stripTrailingZeros().scale() <= 0

    fun format(amount: BigDecimal, currency: String?): String =
        // Entered with an older version, a percentage may have decimals. Rounding would show a wrong discount.
        if (currency == PERCENT) (if (isWhole(amount)) amount.setScale(0) else amount.stripTrailingZeros()).toPlainString() + PERCENT
        else listOfNotNull(currency?.takeIf(String::isNotBlank), amount.setScale(2, RoundingMode.HALF_UP).toPlainString()).joinToString(" ")
}

enum class SearchScope { ALL, TITLE, DESCRIPTION }
enum class SortBy { NAME, AMOUNT, EXPIRY }

data class ListQuery(
    val text: String = "",
    val scope: SearchScope = SearchScope.ALL,
    val sortBy: SortBy = SortBy.EXPIRY,
    val descending: Boolean = false,
    /** null shows everything */
    val folder: String? = null,
)

/** Filters and sorts. Every word has to occur somewhere; case and accents do not matter. */
fun List<Coupon>.query(query: ListQuery, groupName: (vaultId: String) -> String? = { null }): List<Coupon> {
    val words = fold(query.text).split(Regex("\\s+")).filter(String::isNotEmpty)
    val matching = filter { coupon ->
        val d = coupon.data
        val haystack = fold(
            when (query.scope) {
                SearchScope.TITLE -> d.title
                SearchScope.DESCRIPTION -> d.description
                SearchScope.ALL -> listOfNotNull(d.title, d.description, d.code, d.folder, d.amount, d.currency, d.amountText, d.expires, d.document?.name, groupName(coupon.vaultId))
                    .joinToString("\n")
            },
        )
        (query.folder == null || d.folder.equals(query.folder, ignoreCase = true)) && words.all { it in haystack }
    }
    val byName = compareBy<Coupon> { fold(it.data.title) }
    fun <T : Comparable<T>> by(key: (CouponData) -> T?): Comparator<Coupon> {
        // Coupons without the value go last in both directions.
        val direction = if (query.descending) reverseOrder<T>() else naturalOrder()
        return Comparator<Coupon> { a, b -> nullsLast(direction).compare(key(a.data), key(b.data)) }.then(byName)
    }
    return matching.sortedWith(
        when (query.sortBy) {
            SortBy.NAME -> if (query.descending) byName.reversed() else byName
            // Percentages cannot be compared with money, so they come after it.
            SortBy.AMOUNT -> compareBy<Coupon> { if (it.data.amountValue == null) 2 else if (it.data.isPercentage) 1 else 0 }.then(by { it.amountValue })
            SortBy.EXPIRY -> by { it.expiryDate }
        },
    )
}

private val accents = Regex("\\p{Mn}+")
internal fun fold(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKD).replace(accents, "").lowercase(Locale.ROOT)

data class MergeResult(val data: CouponData, val conflict: Boolean)

/**
 * Combines two edits of the same coupon made on different phones. Fields only one side touched are
 * taken from that side. If both changed the amount, the lower one wins, because amounts normally go
 * down as a voucher is used; the user is asked to check.
 */
fun mergeCoupons(base: CouponData?, mine: CouponData, theirs: CouponData): MergeResult {
    if (mine == theirs) return MergeResult(theirs, false)
    var conflict = false
    fun <T> pick(field: (CouponData) -> T, both: (T, T) -> T = { m, _ -> m }): T {
        val m = field(mine)
        val t = field(theirs)
        return when {
            m == t -> t
            base != null && m == field(base) -> t
            base != null && t == field(base) -> m
            else -> both(m, t).also { conflict = true }
        }
    }
    // Amount and currency belong together, and so do the parts of a code.
    val money = pick({ it.amount to it.currency }) { m, t ->
        val mValue = m.first?.toBigDecimalOrNull()
        val tValue = t.first?.toBigDecimalOrNull()
        if (mValue != null && tValue != null && tValue < mValue) t else m
    }
    val code = pick({ Triple(it.code, it.codeFormat, it.imageId) })
    val merged = CouponData(
        title = pick(CouponData::title),
        description = pick(CouponData::description),
        amount = money.first,
        currency = money.second,
        expires = pick(CouponData::expires),
        code = code.first,
        codeFormat = code.second,
        imageId = code.third,
        folder = pick(CouponData::folder),
        document = pick(CouponData::document),
        unknown = (mine.unknown.keys + theirs.unknown.keys).mapNotNull { key -> pick({ it.unknown[key] })?.let { key to it } }.toMap(),
    )
    return MergeResult(merged, conflict)
}
