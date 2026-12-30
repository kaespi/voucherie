package app.voucherie.core

import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/** @property daysBefore how many days before expiry to notify, e.g. 14 and 2 */
data class ReminderSettings(
    val enabled: Boolean = true,
    val daysBefore: Set<Int> = setOf(14, 2),
    val time: LocalTime = LocalTime.of(9, 0),
)

/** @property handled keys to remember once the notification was posted, so that it is not repeated */
data class Reminder(val coupon: Coupon, val daysLeft: Int, val handled: Set<String>)

object Reminders {
    /**
     * Reminders to post on [today]. A reminder that was missed (phone switched off, coupon just
     * received) is still delivered as long as the coupon is valid. If several are overdue for one
     * coupon only a single notification results.
     */
    fun due(coupons: List<Coupon>, settings: ReminderSettings, today: LocalDate, handled: Set<String>): List<Reminder> {
        if (!settings.enabled) return emptyList()
        return coupons.mapNotNull { coupon ->
            val expiry = coupon.data.expiryDate ?: return@mapNotNull null
            val daysLeft = ChronoUnit.DAYS.between(today, expiry)
            if (daysLeft < 0) return@mapNotNull null
            val reached = settings.daysBefore.filter { daysLeft <= it }.map { key(coupon.id, expiry, it) }.toSet()
            if (reached.all { it in handled }) null else Reminder(coupon, daysLeft.toInt(), reached)
        }.sortedBy { it.daysLeft }
    }

    /** Forgets reminders of coupons that are gone or whose expiry date changed. */
    fun prune(handled: Set<String>, coupons: List<Coupon>): Set<String> {
        val alive = coupons.mapNotNull { c -> c.data.expiryDate?.let { prefix(c.id, it) } }.toSet()
        return handled.filterTo(mutableSetOf()) { it.substringBefore('|') in alive }
    }

    /** The next moment to check, once a day at the chosen time. */
    fun nextCheck(settings: ReminderSettings, now: ZonedDateTime): ZonedDateTime {
        val today = now.toLocalDate().atTime(settings.time).atZone(now.zone)
        return if (today.isAfter(now)) today else now.toLocalDate().plusDays(1).atTime(settings.time).atZone(now.zone as ZoneId)
    }

    private fun key(id: String, expiry: LocalDate, daysBefore: Int) = "${prefix(id, expiry)}|$daysBefore"

    /** Hashed, because these keys are stored outside the encrypted data. */
    private fun prefix(id: String, expiry: LocalDate) =
        MessageDigest.getInstance("SHA-256").digest("$id|$expiry".toByteArray()).copyOf(16).b64()
}
