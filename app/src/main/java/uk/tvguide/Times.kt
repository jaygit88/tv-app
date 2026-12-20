package uk.tvguide

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object Times {
    const val MINUTE = 60_000L
    const val HALF_HOUR = 30 * MINUTE
    const val HOUR = 60 * MINUTE

    private val HM = DateTimeFormatter.ofPattern("HH:mm")
    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM")

    private fun zone() = ZoneId.systemDefault()

    fun hm(t: Long): String = HM.format(Instant.ofEpochMilli(t).atZone(zone()))

    fun range(start: Long, end: Long) = "${hm(start)} – ${hm(end)}"

    /** Rounds down to the half hour (in local time; UK offsets are whole hours). */
    fun floorHalfHour(t: Long) = t - Math.floorMod(t + zone().rules.getOffset(Instant.ofEpochMilli(t)).totalSeconds * 1000L, HALF_HOUR)

    fun dayLabel(t: Long): String {
        val d = Instant.ofEpochMilli(t).atZone(zone()).toLocalDate()
        val today = LocalDate.now(zone())
        return when (d) {
            today -> "Today"
            today.plusDays(1) -> "Tomorrow"
            else -> DAY.format(d)
        }
    }

    /** "On now · 25 min left", "Starts in 40 min", "Tomorrow 19:00". */
    fun relative(p: Programme, now: Long): String = when {
        p.isOn(now) -> "On now · ${duration(p.end - now)} left"
        p.end <= now -> "Finished"
        p.start - now < 3 * HOUR -> "Starts in ${duration(p.start - now)}"
        else -> "${dayLabel(p.start)} ${hm(p.start)}"
    }

    /** For the line under the title: "30 min left", "Starts in 40 min", "Tomorrow 19:00". */
    fun status(p: Programme, now: Long): String = when {
        p.isOn(now) -> "${duration(p.end - now)} left"
        else -> relative(p, now)
    }

    fun duration(ms: Long): String {
        val mins = ((ms + MINUTE - 1) / MINUTE).toInt()
        return if (mins < 60) "$mins min" else "${mins / 60} h ${mins % 60} min"
    }
}
