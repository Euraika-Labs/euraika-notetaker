package so.yogurt.android.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.Formatter
import so.yogurt.android.R
import so.yogurt.kit.store.Attendee
import so.yogurt.kit.store.Meeting
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Dates, durations and people, written the way desktop Yogurt writes them (app/src/shared/dates.ts). */
object Format {
    private fun date(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

    /** "Today", "Yesterday", a weekday this week, else "Tue, Nov 4" (with the year when it isn't this one). */
    fun day(context: Context, ms: Long, nowMs: Long = System.currentTimeMillis()): String {
        val d = date(ms)
        val now = date(nowMs)
        val days = ChronoUnit.DAYS.between(d, now)
        val locale = Locale.getDefault()
        return when {
            days == 0L -> context.getString(R.string.today)
            days == 1L -> context.getString(R.string.yesterday)
            days in 2..6 -> d.format(DateTimeFormatter.ofPattern("EEEE", locale))
            d.year == now.year -> d.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "EEEMMMd"), locale))
            else -> d.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "MMMdyyyy"), locale))
        }
    }

    /** The time of day, in the phone's 12 or 24-hour style. */
    fun time(context: Context, ms: Long): String = DateFormat.getTimeFormat(context).format(java.util.Date(ms))

    fun duration(context: Context, m: Meeting): String? {
        val end = m.endedAt ?: return null
        val minutes = maxOf(1, Math.round((end - m.startedAt) / 60_000.0).toInt())
        return context.resources.getQuantityString(R.plurals.minutes, minutes, minutes)
    }

    /** First names, up to three, then "+ n". */
    fun people(context: Context, attendees: List<Attendee>, limit: Int = 3): String {
        val names = attendees.mapNotNull { a -> a.name?.trim()?.split(" ")?.firstOrNull()?.takeIf { it.isNotEmpty() } ?: a.email }
        if (names.isEmpty()) return context.getString(R.string.personal_notes)
        val shown = names.take(limit).joinToString(", ")
        return if (names.size > limit) context.getString(R.string.and_more, shown, names.size - limit) else shown
    }

    /** Two letters for one person, like desktop's meeting tile. */
    fun initials(attendees: List<Attendee>): String? {
        if (attendees.size != 1) return null
        val name = attendees[0].name ?: return null
        val letters = name.split(" ").filter { it.isNotEmpty() }.take(2).map { it.first() }
        return if (letters.isEmpty()) null else letters.joinToString("").uppercase()
    }

    /** "3:05" into a transcript. */
    fun offset(ms: Int): String {
        val s = maxOf(0, ms) / 1000
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }

    fun bytes(context: Context, n: Long): String = Formatter.formatShortFileSize(context, n)
}
