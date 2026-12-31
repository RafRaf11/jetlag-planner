package de.rafael.jetlag

import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** One flight. Times are local at each airport, as printed on the booking. */
data class Leg(
    val flight: String,
    val from: String,
    val to: String,
    val dep: LocalDateTime,
    val arr: LocalDateTime,
) {
    val depZone: ZoneId get() = Airports.zone(from)
    val arrZone: ZoneId get() = Airports.zone(to)
    val depInstant get() = dep.atZone(depZone).toInstant()
    val arrInstant get() = arr.atZone(arrZone).toInstant()
}

/** One journey, door to door: the legs in order, and how many days to shift beforehand. */
data class Trip(
    val id: String,
    val name: String,
    val legs: List<Leg>,
    val preShiftDays: Int,
    /** When you want to be at the departure airport, local time; null means [airportBefore]. */
    val airportBy: LocalDateTime? = null,
    /** Door to airport, in minutes, including waiting for the bus and a buffer. */
    val toAirportMinutes: Int = 60,
    val toAirportNote: String = "",
    /** Minutes before departure at the airport; null (and no [airportBy]) means 2.5 h. */
    val airportBefore: Int? = null,
)

/** Whether a recommendation was followed. */
enum class Did(val score: Double) { DONE(1.0), PARTLY(0.5), SKIPPED(0.0) }

/**
 * The answer to "did you do it?". For sleep and naps, [quality] is 3 good, 2 OK, 1 bad
 * (0 = not rated) and [plannedMin] is how long the sleep was meant to be.
 */
data class Feedback(val did: Did, val quality: Int = 0, val plannedMin: Int = 0) {
    /** Sleep missed, in minutes. */
    val deficit: Int get() = when {
        did == Did.SKIPPED -> plannedMin
        did == Did.PARTLY -> plannedMin / 2
        quality == 1 -> minOf(plannedMin, 150)
        quality == 2 -> minOf(plannedMin, 60)
        else -> 0
    }
}

/** The usual night at home. */
data class Profile(
    val bed: LocalTime = LocalTime.of(0, 0),
    val wake: LocalTime = LocalTime.of(7, 30),
    val caffeine: Boolean = true,
    val meals: Boolean = true,
    val naps: Boolean = true,
    val reminders: Boolean = true,
)

object Airports {
    private val zones = mapOf(
        "MUC" to "Europe/Berlin", "FRA" to "Europe/Berlin", "BER" to "Europe/Berlin",
        "DUS" to "Europe/Berlin", "HAM" to "Europe/Berlin", "STR" to "Europe/Berlin",
        "NUE" to "Europe/Berlin", "ZRH" to "Europe/Zurich", "VIE" to "Europe/Vienna",
        "AMS" to "Europe/Amsterdam", "CDG" to "Europe/Paris", "LHR" to "Europe/London",
        "WAW" to "Europe/Warsaw", "KTW" to "Europe/Warsaw", "WRO" to "Europe/Warsaw",
        "SNA" to "America/Los_Angeles", "SFO" to "America/Los_Angeles", "LAX" to "America/Los_Angeles",
        "SAN" to "America/Los_Angeles", "SEA" to "America/Los_Angeles", "LAS" to "America/Los_Angeles",
        "DEN" to "America/Denver", "PHX" to "America/Phoenix", "ORD" to "America/Chicago",
        "DFW" to "America/Chicago", "IAH" to "America/Chicago", "ATL" to "America/New_York",
        "JFK" to "America/New_York", "EWR" to "America/New_York", "IAD" to "America/New_York",
        "BOS" to "America/New_York", "YYZ" to "America/Toronto", "HNL" to "Pacific/Honolulu",
        "NRT" to "Asia/Tokyo", "HND" to "Asia/Tokyo", "SIN" to "Asia/Singapore", "DXB" to "Asia/Dubai",
    )

    val known: Set<String> get() = zones.keys

    /** An IATA code from the table, or a zone id typed in directly ("Europe/Berlin"). */
    fun zone(code: String): ZoneId {
        val c = code.trim()
        zones[c.uppercase()]?.let { return ZoneId.of(it) }
        return runCatching { ZoneId.of(c) }.getOrElse { throw IllegalArgumentException(tr("Unknown airport $code", "Unbekannter Flughafen $code")) }
    }

    fun isValid(code: String) = runCatching { zone(code) }.isSuccess
}
