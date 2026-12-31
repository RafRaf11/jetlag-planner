package de.rafael.jetlag

import org.junit.Assert.*
import org.junit.Test
import java.time.Duration
import java.time.LocalDateTime

class AirportTimeTest {
    private fun t(s: String) = LocalDateTime.parse(s)
    private val trip = Samples.trips[1]          // leaves LAX at 17:40, no airport time
    private val dep = trip.legs.first().dep

    @Test fun hours() {
        for (s in listOf("1", "1.0", "1,0", " 1. ")) assertEquals(s, AirportEntry.Before(60), AirportEntry.parse(s, dep))
        assertEquals(AirportEntry.Before(90), AirportEntry.parse("1,5", dep))
        assertEquals(AirportEntry.Usual, AirportEntry.parse(" ", dep))
        // Readable before the flight is filled in.
        assertEquals(AirportEntry.Before(60), AirportEntry.parse("1", null))
    }

    @Test fun times() {
        assertEquals(AirportEntry.At(t("2025-07-03T16:40")), AirportEntry.parse("16:40", dep))
        assertEquals(AirportEntry.At(t("2025-07-03T09:05")), AirportEntry.parse("9:05", dep))
        assertEquals(AirportEntry.At(t("2025-07-03T15:00")), AirportEntry.parse("2025-07-03 15:00", dep))
        assertEquals(AirportEntry.At(t("2025-07-02T22:00")), AirportEntry.parse("22:00", t("2025-07-03T00:30")))
    }

    @Test fun refused() {
        for (s in listOf("0", "13", "99", "-1", "abc", "25:00", "1.234", "2025-07-03 17:40", "2025-07-04 10:00"))
            assertNull(s, AirportEntry.parse(s, dep))
    }

    @Test fun planFollows() {
        fun before(x: Trip) = Duration.between(x.airportInstant(), x.legs.first().depInstant).toMinutes()
        assertEquals(150, before(trip))
        assertEquals(60, before(trip.copy(airportBefore = 60)))
        assertEquals(165, before(Samples.trips[0]))
        val e = Planner.plan(trip.copy(airportBefore = 60, toAirportMinutes = 25), Profile()).days.flatMap { it.events }
        assertTrue(e.any { it.kind == Kind.INFO && it.start == dep.minusMinutes(60).atZone(trip.legs[0].depZone).toInstant() })
        assertTrue(e.any { it.kind == Kind.INFO && it.start == dep.minusMinutes(85).atZone(trip.legs[0].depZone).toInstant() })
    }

    @Test fun textComesBackTheSame() {
        for (min in 1..720) trip.copy(airportBefore = min).let {
            assertEquals(AirportEntry.Before(min), AirportEntry.parse(AirportEntry.text(it), dep)) }
        assertEquals("", AirportEntry.text(trip))
        assertEquals("1.5", AirportEntry.text(trip.copy(airportBefore = 90)))
        assertEquals("9:30", AirportEntry.text(Samples.trips[0]))
        assertEquals("2025-07-01 10:00", AirportEntry.text(trip.copy(airportBy = t("2025-07-01T10:00"))))
    }

    @Test fun savedTrips() {
        val all = listOf(trip.copy(airportBefore = 60), trip, Samples.trips[0])
        assertEquals(all, Store.tripsFromJson(Store.tripsToJson(all)))
        // A trip saved by 0.11 keeps its time.
        val old = """[{"id":"a","name":"Old","pre":1,"airportBy":"2025-06-16T09:30","toAirport":45,"toAirportNote":"","legs":[]}]"""
        Store.tripsFromJson(old).single().let { assertEquals(t("2025-06-16T09:30"), it.airportBy); assertNull(it.airportBefore) }
    }
}
