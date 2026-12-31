package de.rafael.jetlag

import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** What was typed into "At the airport": hours before departure, or a time at the airport. */
sealed interface AirportEntry {
    /** Empty: the usual 2.5 h. */
    data object Usual : AirportEntry
    data class Before(val minutes: Int) : AirportEntry
    data class At(val time: LocalDateTime) : AirportEntry

    companion object {
        private val full = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        private val clock = DateTimeFormatter.ofPattern("H:mm")
        private val number = Regex("""\d{1,2}([.,]\d{0,2})?""")
        const val MAX_HOURS = 12

        /** null if it cannot be read, or is not before [dep] (the first departure; null while that is incomplete). */
        fun parse(text: String, dep: LocalDateTime?): AirportEntry? {
            val s = text.trim()
            if (s.isEmpty()) return Usual
            if (number.matches(s)) {
                val min = Math.round(s.replace(',', '.').toDouble() * 60).toInt()
                return if (min in 1..MAX_HOURS * 60) Before(min) else null
            }
            val at = runCatching { LocalDateTime.parse(s, full) }.getOrNull()
                ?: runCatching { LocalTime.parse(s, clock) }.getOrNull()?.let { onTheWay(it, dep ?: return null) }
                ?: return null
            return At(at).takeIf { dep == null || at.isBefore(dep) }
        }

        /** The last such time before the departure: 22:00 for a flight at 00:30 is the evening before. */
        private fun onTheWay(t: LocalTime, dep: LocalDateTime): LocalDateTime =
            dep.toLocalDate().atTime(t).let { if (it.isBefore(dep)) it else it.minusDays(1) }

        /** The text for the field of a saved trip. */
        fun text(trip: Trip): String {
            trip.airportBefore?.let { return hours(it) }
            val at = trip.airportBy ?: return ""
            val short = clock.format(at)
            val dep = trip.legs.firstOrNull()?.dep
            return if (dep != null && parse(short, dep) == At(at)) short else full.format(at)
        }

        private fun hours(min: Int): String =
            if (min % 60 == 0) "${min / 60}" else (Math.round(min / 0.6) / 100.0).toString().let { tr(it, it.replace('.', ',')) }
    }
}

/** When to be at the first airport. */
fun Trip.airportInstant(): Instant {
    val first = legs.first()
    return airportBy?.atZone(first.depZone)?.toInstant()
        ?: first.depInstant.minusSeconds((airportBefore ?: 150) * 60L)
}

/** When to leave for it. */
fun Trip.leaveInstant(): Instant = airportInstant().minusSeconds(toAirportMinutes * 60L)
