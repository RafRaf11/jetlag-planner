package de.rafael.jetlag

import org.junit.Assert.*
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Two made-up journeys, nine time zones there and back. */
object Samples {
    private fun t(s: String) = LocalDateTime.parse(s)
    val trips = listOf(
        Trip("out", "Munich → Los Angeles", listOf(
            Leg("XY 101", "MUC", "SFO", t("2025-06-16T12:15"), t("2025-06-16T15:10")),
            Leg("XY 202", "SFO", "LAX", t("2025-06-16T18:50"), t("2025-06-16T20:20")),
        ), preShiftDays = 1, airportBy = t("2025-06-16T09:30"), toAirportMinutes = 45),
        Trip("back", "Los Angeles → Munich", listOf(
            Leg("XY 203", "LAX", "SFO", t("2025-07-03T17:40"), t("2025-07-03T19:15")),
            Leg("XY 102", "SFO", "MUC", t("2025-07-03T21:10"), t("2025-07-04T17:15")),
        ), preShiftDays = 3),
    )
}

class PlannerTest {
    private val profile = Profile()
    private val hm = DateTimeFormatter.ofPattern("EEE dd.MM HH:mm")
    private val out = Planner.plan(Samples.trips[0], profile)
    private val back = Planner.plan(Samples.trips[1], profile)

    private fun dump(p: Plan) = buildString {
        appendLine("${p.trip.name}: ${p.shiftMinutes / 60.0} h, adjusted ${p.adjustedOn}")
        for (d in p.days) {
            appendLine("== ${d.date} ${d.label} (lag ${d.lagMinutes} min, ${d.zone})")
            for (e in d.events) appendLine("  ${hm.format(e.start.atZone(d.zone))} - ${e.end?.let { hm.format(it.atZone(d.zone)) } ?: ""}  ${e.kind} ${e.title}")
        }
    }

    @Test fun print() { if (System.getenv("PLAN_DUMP") != null) { java.io.File(System.getenv("PLAN_DUMP")).writeText(dump(out) + dump(back)) } }

    @Test fun outboundIsNineHoursWest() {
        assertEquals(-540, out.shiftMinutes)
        assertEquals(LocalDate.of(2025, 6, 15), out.days.first().date)
        assertEquals("Travel day", out.days[1].label)
        assertEquals(0, out.days[0].lagMinutes)
    }

    @Test fun outboundFirstNightIsLocalEvening() {
        val la = ZoneId.of("America/Los_Angeles")
        val first = out.days[1].events.last { it.kind == Kind.SLEEP }.start.atZone(la)
        assertEquals(22, first.hour); assertEquals(30, first.minute)
        // Evening light after landing, nothing asks for light in the small hours.
        assertTrue(out.days[1].events.any { it.kind == Kind.LIGHT && it.start.atZone(la).hour >= 17 })
    }

    @Test fun outboundAdjustsWithinAWeek() {
        val adj = out.adjustedOn!!
        assertTrue(adj <= LocalDate.of(2025, 6, 22))
        assertEquals(0, out.days.last().lagMinutes)
    }

    @Test fun returnSleepsOnTheLongFlight() {
        val sleep = back.days.first { it.label == "Travel day" }.events.filter { it.kind == Kind.PLANE_SLEEP }
        assertEquals(1, sleep.size)
        assertTrue(Duration.between(sleep[0].start, sleep[0].end).toHours() >= 4)
    }

    @Test fun returnPreShiftsEarlier() {
        val berlin = ZoneId.of("America/Los_Angeles")
        val beds = back.days.take(3).map { d -> d.events.last { it.kind == Kind.SLEEP }.start.atZone(berlin).toLocalTime() }
        assertEquals(listOf(23, 22, 21), beds.map { it.hour })
    }

    @Test fun noOverlapBetweenSleepAndCoffee() {
        for (p in listOf(out, back)) for (d in p.days) {
            val coffee = d.events.filter { it.kind == Kind.COFFEE }
            val sleeps = d.events.filter { it.kind in setOf(Kind.SLEEP, Kind.PLANE_SLEEP) }
            for (c in coffee) for (s in sleeps) assertTrue(!c.end!!.isAfter(s.start.minus(Duration.ofHours(6))))
        }
    }

    @Test fun inFlightTimesStayOnTheDepartureClock() {
        val munich = ZoneId.of("Europe/Berlin")
        val travel = out.days.first { it.label == "Travel day" }
        assertEquals(munich, travel.zone)
        val nap = travel.events.first { it.kind == Kind.NAP }
        assertEquals(15, nap.start.atZone(munich).hour)
    }

    @Test fun leaveForTheAirportAt0845() {
        val munich = ZoneId.of("Europe/Berlin")
        val travel = out.days.first { it.label == "Travel day" }
        val leave = travel.events.first { it.title == "Leave for the airport" }.start.atZone(munich)
        assertEquals(8, leave.hour); assertEquals(45, leave.minute)
        val wake = out.days[0].events.last { it.kind == Kind.SLEEP }.end!!.atZone(munich)
        assertEquals(7, wake.hour); assertEquals(45, wake.minute)
        assertTrue(travel.events.any { it.kind == Kind.ZONE })
    }

    @Test fun keysAreUniqueAndStable() {
        val keys = out.days.flatMap { d -> d.events.map { it.key } }
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(keys, Planner.plan(Samples.trips[0], profile).days.flatMap { d -> d.events.map { it.key } })
    }

    @Test fun skippedLightDelaysAdjustment() {
        val fb = out.days.drop(2).take(3).flatMap { it.events }.filter { it.kind == Kind.LIGHT }
            .associate { it.key to Feedback(Did.SKIPPED) }
        assertTrue(fb.isNotEmpty())
        val p = Planner.plan(Samples.trips[0], profile, fb)
        assertTrue(p.adjustedOn!! > out.adjustedOn!!)
        assertTrue(p.changes.isNotEmpty())
    }

    @Test fun badNightAddsRecoveryNapAndEarlierBed() {
        val night = out.days[2].events.first { it.kind == Kind.SLEEP }
        val p = Planner.plan(Samples.trips[0], profile, mapOf(night.key to Feedback(Did.DONE, 1, night.minutes)))
        assertTrue(p.days[3].events.any { it.kind == Kind.NAP && it.title.startsWith("Recovery") })
        val bed = { pl: Plan -> pl.days[3].events.first { it.kind == Kind.SLEEP }.start }
        assertTrue(bed(p) < bed(out))
    }

    @Test fun skippedPreShiftMovesNothing() {
        val sleep = back.days[0].events.first { it.kind == Kind.SLEEP }
        val p = Planner.plan(Samples.trips[1], profile, mapOf(sleep.key to Feedback(Did.SKIPPED)))
        // Not shifted: the body is still on local time, where the plan had it an hour ahead.
        assertEquals(0, p.days[1].lagMinutes)
        assertNotEquals(0, back.days[1].lagMinutes)
    }
}

class LanguageTest {
    /** The plan itself must not depend on the language: same keys, same times, only other words. */
    @Test fun germanPlanIsTheSamePlan() {
        val en = Planner.plan(Samples.trips[0], Profile())
        Lang.use("de")
        try {
            val de = Planner.plan(Samples.trips[0], Profile())
            assertEquals(en.days.flatMap { it.events }.map { it.key to it.start }, de.days.flatMap { it.events }.map { it.key to it.start })
            assertEquals("Reisetag", de.days[1].label)
            assertTrue(de.days.flatMap { it.events }.none { e -> listOf("the ", " your ", "Sleep", "light").any { it in e.title + e.detail + e.remindText } })
        } finally { Lang.use("en") }
    }
}
