package de.rafael.jetlag

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign

enum class Kind { SLEEP, PLANE_SLEEP, NAP, LIGHT, DARK, COFFEE, MEAL, FLIGHT, INFO, ZONE }

data class Event(
    val kind: Kind,
    val start: Instant,
    val end: Instant?,
    val title: String,
    val detail: String = "",
    /** When to send the reminder; null for none. */
    val remindAt: Instant? = null,
    val remindText: String = title,
    /** Stable id for feedback: kind, day, index. */
    val key: String = "",
) {
    val askable: Boolean get() = kind in ASKABLE && end != null
    /** When to ask whether it was done: after waking for sleep, at the end otherwise. */
    val askAt: Instant? get() = if (!askable) null else if (kind == Kind.SLEEP) end!!.plus(Duration.ofMinutes(20)) else end
    val isSleep: Boolean get() = kind == Kind.SLEEP || kind == Kind.PLANE_SLEEP || kind == Kind.NAP
    val minutes: Int get() = end?.let { Duration.between(start, it).toMinutes().toInt() } ?: 0
}

val ASKABLE = setOf(Kind.SLEEP, Kind.PLANE_SLEEP, Kind.NAP, Kind.LIGHT, Kind.DARK)

data class Day(
    val date: LocalDate,
    val zone: ZoneId,
    val label: String,
    val events: List<Event>,
    /** Minutes the body clock is still away from local time at the start of the day. */
    val lagMinutes: Int,
)

data class Plan(
    val trip: Trip,
    val shiftMinutes: Int,
    val home: ZoneId,
    val away: ZoneId,
    val days: List<Day>,
    val adjustedOn: LocalDate?,
    /** What the feedback changed, for the summary. */
    val changes: List<String> = emptyList(),
)

/**
 * Works out the plan from a simple model of the body clock.
 *
 * The body clock is kept as a UTC offset: the time zone the body "thinks" it is in. Its
 * low point (core body temperature minimum, CBTmin) is two hours before the usual wake-up.
 * Light in the hours before CBTmin pushes the clock later (helps going west); light in the
 * hours after it pulls the clock earlier (helps going east). With the light done right, the
 * clock moves about 1.5 h a day later or 1 h a day earlier; before departure, by shifting
 * bed and wake by 1 h a day, it moves 1 h a day.
 */
object Planner {
    private const val PRE_RATE = 60
    private const val DELAY_RATE = 90
    private const val ADVANCE_RATE = 60
    private const val MAX_DAYS = 16
    private const val MIN_WINDOW = 30L

    private class Night(val bed: Instant, val wake: Instant, val bodyOff: Int, val wakeDate: LocalDate)

    /**
     * [fb] holds the answers given so far, by [Event.key]. Skipped light slows the body clock
     * down, a skipped pre-shift night doesn't move it, and lost sleep brings a recovery nap
     * and an earlier bed. Without answers the plan assumes everything was followed.
     */
    fun plan(trip: Trip, p: Profile, fb: Map<String, Feedback> = emptyMap()): Plan {
        require(trip.legs.isNotEmpty()) { tr("A trip needs at least one flight", "Eine Reise braucht mindestens einen Flug") }
        val legs = trip.legs.sortedBy { it.depInstant }
        val origin = legs.first().depZone
        val dest = legs.last().arrZone
        val depart = legs.first().depInstant
        val arrive = legs.last().arrInstant
        val offO = origin.rules.getOffset(depart).totalSeconds / 60
        val offD = dest.rules.getOffset(arrive).totalSeconds / 60
        var shift = offD - offO
        if (shift > 720) shift -= 1440
        if (shift <= -720) shift += 1440
        val dir = sign(shift.toDouble()).toInt()
        val sleepLen = Duration.between(p.bed, p.wake).let { if (it.isNegative || it.isZero) it.plusDays(1) else it }

        fun wakeAt(date: LocalDate, off: Int): Instant = date.atTime(p.wake).toInstant(ZoneOffset.ofTotalSeconds(off * 60))
        fun step(body: Int, rate: Int): Int {
            val rem = offD - body
            return body + sign(rem.toDouble()).toInt() * min(rate, abs(rem))
        }
        // The phone keeps the clock of the last airport it was on the ground at; it switches on landing.
        fun zoneAt(t: Instant): ZoneId = legs.lastOrNull { !t.isBefore(it.arrInstant) }?.arrZone ?: origin
        // The landing where the clock changes (SFO on the way out, MUC on the way back).
        val zoneLeg = legs.firstOrNull { it.depZone.rules.getOffset(it.arrInstant) != it.arrZone.rules.getOffset(it.arrInstant) }
        val airportBy = trip.airportBy?.atZone(origin)?.toInstant() ?: depart.minus(Duration.ofMinutes(150))
        val changes = mutableListOf<String>()
        fun dayDate(t: Instant): LocalDate = t.atZone(zoneAt(t)).toLocalDate()
        fun answers(kind: Kind, d: LocalDate) = fb.filterKeys { it.startsWith("${kind.name}|$d|") }.values
        fun deficit(d: LocalDate, vararg kinds: Kind) = kinds.sumOf { k -> answers(k, d).sumOf { it.deficit } }
        /** 1.0 if the light (and dark) advice of that day was followed, less if not. */
        fun lightScore(d: LocalDate): Double {
            val l = answers(Kind.LIGHT, d).map { it.did.score }
            val k = answers(Kind.DARK, d).map { it.did.score }
            if (l.isEmpty() && k.isEmpty()) return 1.0
            return 0.25 + 0.6 * (if (l.isEmpty()) 1.0 else l.average()) + 0.15 * (if (k.isEmpty()) 1.0 else k.average())
        }
        val leave = airportBy.minus(Duration.ofMinutes(trip.toAirportMinutes.toLong()))

        // Nights before departure: 0 is the last ordinary one, 1..N are shifted 1 h a day.
        val n = if (dir == 0) 0 else trip.preShiftDays.coerceIn(0, 7)
        val departDate = depart.atZone(origin).toLocalDate()
        var body = offO
        val nights = mutableListOf<Night>()
        for (i in 0..n) {
            if (i > 0) {
                // The shifted bedtime of this night was set on the evening before.
                val d = dayDate(nights[i - 1].wake)
                val did = fb["SLEEP|$d|0"]?.did
                val rate = when (did) { Did.SKIPPED -> 0; Did.PARTLY -> PRE_RATE / 2; else -> PRE_RATE }
                if (rate < PRE_RATE) changes += tr("Shift on ${Lang.day.format(d)} not done: the body clock starts further from local time.",
                    "Verschiebung am ${Lang.day.format(d)} nicht geschafft: Die innere Uhr startet weiter weg von der Ortszeit.")
                body = step(body, rate)
            }
            val wd = departDate.minusDays((n - i).toLong())
            var wake = wakeAt(wd, body)
            var bed = wake.minus(sleepLen)
            // Departure morning: up an hour before leaving, and to bed early enough for a full night.
            if (i == n && wake.isAfter(leave.minus(Duration.ofHours(1)))) {
                wake = leave.minus(Duration.ofHours(1)); bed = wake.minus(sleepLen)
            }
            nights += Night(bed, wake, body, wd)
        }
        val departNight = nights.size - 1

        // Sleep on the plane where a leg overlaps the body's night.
        val bodyNights = (0..2L).map { k ->
            val w = wakeAt(departDate.plusDays(k), body)
            w.minus(sleepLen) to w
        }
        val planeSleep = mutableListOf<Pair<Instant, Instant>>()
        for (leg in legs) {
            val s = leg.depInstant.plus(Duration.ofMinutes(45))
            val e = leg.arrInstant.minus(Duration.ofMinutes(45))
            for ((b, w) in bodyNights) {
                val a = maxOf(s, b); val z = minOf(e, w)
                if (Duration.between(a, z).toMinutes() >= 120) planeSleep += a to z
            }
        }

        // Nights after arrival: sleep at local night, nudged towards where the body still is.
        val targetOff = offD
        var wd = arrive.atZone(dest).toLocalDate()
        while (wd.atTime(p.wake).atZone(dest).toInstant().isBefore(arrive.plus(Duration.ofHours(6)))) wd = wd.plusDays(1)
        var adjustedOn: LocalDate? = null
        while (nights.size - departNight <= MAX_DAYS) {
            val prev = dayDate(nights.last().wake)
            val score = lightScore(prev)
            val full = if (dir < 0) DELAY_RATE else ADVANCE_RATE
            if (score < 0.99) changes += tr("Light on ${Lang.day.format(prev)} only partly done: the body clock moved ${(full * score).toInt()} min instead of $full.",
                "Licht am ${Lang.day.format(prev)} nur teilweise geschafft: Die innere Uhr hat sich um ${(full * score).toInt()} statt $full min verschoben.")
            body = step(body, (full * score).toInt())
            val tWake = wd.atTime(p.wake).atZone(dest).toInstant()
            val tBed = tWake.minus(sleepLen)
            val bWake = wakeAt(wd, body)
            val bBed = bWake.minus(sleepLen)
            val dBed = Duration.between(tBed, bBed).toMinutes().coerceIn(-90, 60)
            val dWake = Duration.between(tWake, bWake).toMinutes().coerceIn(-60, 60)
            // Lost sleep: last night (bed set two days back) plus plane sleep and naps of yesterday.
            val debt = deficit(prev, Kind.PLANE_SLEEP, Kind.NAP) +
                (nights.getOrNull(nights.size - 2)?.let { deficit(dayDate(it.wake), Kind.SLEEP) } ?: 0)
            val early = if (debt >= 90) minOf(60, debt / 2).toLong() else 0L
            if (early > 0) changes += tr("Short on sleep (${fmt(debt)}): bed $early min earlier on ${Lang.day.format(wd)}.",
                "Zu wenig Schlaf (${fmt(debt)}): am ${Lang.day.format(wd)} $early min früher ins Bett.")
            val bed = maxOf(tBed.plus(Duration.ofMinutes(dBed - early)), arrive.plus(Duration.ofMinutes(45)))
            nights += Night(bed, tWake.plus(Duration.ofMinutes(dWake)), body, wd)
            if (body == targetOff) {
                if (adjustedOn == null) adjustedOn = wd
                else break
            }
            wd = wd.plusDays(1)
        }
        // A single same-zone trip: the loop above adds one ordinary night; that is enough.

        val days = mutableListOf<Day>()
        val postStart = departNight + 1
        for (i in 0 until nights.size - 1) {
            val night = nights[i]; val next = nights[i + 1]
            val w = night.wake; val b = next.bed
            val zone = zoneAt(w)
            val events = mutableListOf<Event>()
            val travel = i == departNight
            val rem = offD - night.bodyOff
            val adjusted = rem == 0 && i >= postStart

            val label = when {
                i < departNight -> tr("Shift ${i + 1} of $n before you fly", "Verschiebung ${i + 1} von $n vor dem Flug")
                travel -> tr("Travel day", "Reisetag")
                adjusted -> tr("Adjusted", "Angepasst")
                else -> tr("Day ${i - departNight + 1} in ${legs.last().to}", "Tag ${i - departNight + 1} in ${legs.last().to}")
            }

            // Sleep that starts at the end of this day (in a bed, or on the plane).
            val sleeps = mutableListOf<Pair<Instant, Instant>>()
            if (travel) {
                for ((a, z) in planeSleep) {
                    sleeps += a to z
                    events += Event(Kind.PLANE_SLEEP, a, z, tr("Sleep on the plane", "Im Flugzeug schlafen"),
                        tr("Eye mask and earplugs on, no screens. If you can't sleep, rest with your eyes closed.", "Schlafmaske und Ohrstöpsel, keine Bildschirme. Wenn du nicht schlafen kannst, ruh dich mit geschlossenen Augen aus."),
                        a.minus(Duration.ofMinutes(15)), tr("Sleep on the plane soon: mask on, screens off", "Gleich im Flugzeug schlafen: Maske auf, Bildschirme aus"))
                }
                events += Event(Kind.INFO, leave, null, tr("Leave for the airport", "Zum Flughafen aufbrechen"), trip.toAirportNote,
                    leave.minus(Duration.ofMinutes(15)), tr("Leave for the airport in 15 minutes", "In 15 Minuten zum Flughafen aufbrechen"))
                events += Event(Kind.INFO, airportBy, null, tr("At the airport", "Am Flughafen"))
                if (zoneLeg != null) {
                    events += Event(Kind.ZONE, zoneLeg.arrInstant, null,
                        tr("Landed in ${zoneLeg.to}: times from here on are local time", "Gelandet in ${zoneLeg.to}: ab hier gilt die Ortszeit"),
                        tr("Your phone switches over the cellular network. Clocks go ", "Dein Handy stellt sich über das Mobilfunknetz um. Die Uhr geht ") +
                            fmt(abs(shift)) + (if (shift < 0) tr(" back.", " zurück.") else tr(" forward.", " vor.")))
                }
                for (leg in legs) events += Event(Kind.FLIGHT, leg.depInstant, leg.arrInstant,
                    "${leg.flight}  ${leg.from} → ${leg.to}")
            }
            events += Event(Kind.SLEEP, b, next.wake, if (i + 1 >= postStart && i < postStart) tr("First night", "Erste Nacht") else tr("Sleep", "Schlafen"),
                sleepDetail(i + 1, departNight, n, dir),
                b.minus(Duration.ofMinutes(30)), tr("Wind down: bed in 30 minutes", "Langsam zur Ruhe kommen: in 30 Minuten ins Bett"))

            // Naps: a long awake stretch on the travel day, short ones the first two days after.
            if (p.naps && travel && planeSleep.isEmpty()) {
                val awakeH = Duration.between(w, b).toHours()
                val longest = legs.maxBy { Duration.between(it.depInstant, it.arrInstant) }
                if (awakeH >= 20) {
                    // In the body's afternoon dip (about 14:00 body time), inside the longest flight.
                    val dip = night.wake.atOffset(ZoneOffset.ofTotalSeconds(night.bodyOff * 60))
                        .toLocalDate().atTime(LocalTime.of(14, 0)).toInstant(ZoneOffset.ofTotalSeconds(night.bodyOff * 60))
                    val s = maxOf(dip, longest.depInstant.plus(Duration.ofHours(1)))
                    val e = minOf(s.plus(Duration.ofMinutes(90)), longest.arrInstant.minus(Duration.ofMinutes(45)))
                    if (Duration.between(s, e).toMinutes() >= 30) {
                        sleeps += s to e
                        events += Event(Kind.NAP, s, e, tr("Nap on the plane (up to 90 min)", "Nickerchen im Flugzeug (bis 90 min)"),
                            tr("You will be awake for about $awakeH hours. One nap now, then stay awake until bedtime.", "Du wirst etwa $awakeH Stunden wach sein. Jetzt ein Nickerchen, dann wach bleiben bis zur Schlafenszeit."),
                            s, tr("Nap time: up to 90 minutes", "Zeit für ein Nickerchen: bis zu 90 Minuten"))
                    }
                }
            }
            // A bad night before (in bed or on the plane): a recovery nap, early afternoon.
            val lost = if (i == 0) 0 else deficit(dayDate(nights[i - 1].wake), Kind.SLEEP, Kind.PLANE_SLEEP)
            if (!travel && lost >= 90) {
                val s = w.atZone(zone).toLocalDate().atTime(13, 30).atZone(zone).toInstant()
                val len = if (lost >= 180) 45L else 25L
                if (s.isAfter(w.plus(Duration.ofHours(3))) && s.plus(Duration.ofMinutes(len)).isBefore(b.minus(Duration.ofHours(7)))) {
                    sleeps += s to s.plus(Duration.ofMinutes(len))
                    events += Event(Kind.NAP, s, s.plus(Duration.ofMinutes(len)), tr("Recovery nap ($len min max)", "Nickerchen zum Ausgleich (höchstens $len min)"),
                        tr("You lost about ${fmt(lost)} of sleep last night. Set an alarm; get up and into daylight after.", "Dir fehlen etwa ${fmt(lost)} Schlaf von letzter Nacht. Stell einen Wecker und geh danach ans Tageslicht."),
                        s, tr("Recovery nap: $len minutes, set an alarm", "Nickerchen zum Ausgleich: $len Minuten, Wecker stellen"))
                    changes += tr("Bad night before ${Lang.day.format(dayDate(w))}: recovery nap added.",
                        "Schlechte Nacht vor ${Lang.day.format(dayDate(w))}: Nickerchen zum Ausgleich ergänzt.")
                }
            } else if (p.naps && i in postStart..postStart + 1 && !adjusted) {
                val s = w.atZone(zone).toLocalDate().atTime(14, 0).atZone(zone).toInstant()
                if (s.isAfter(w) && s.isBefore(b)) events += Event(Kind.NAP, s, s.plus(Duration.ofMinutes(20)),
                    tr("Short nap allowed (20 min max)", "Kurzes Nickerchen erlaubt (höchstens 20 min)"), tr("Only if you must. Set an alarm; no naps after 15:00.", "Nur wenn es sein muss. Stell einen Wecker; nach 15:00 kein Nickerchen mehr."))
            }

            // Light and dark.
            if (!adjusted && dir != 0) {
                val cbt = wakeAt(night.wakeDate, night.bodyOff).minus(Duration.ofHours(2))
                val cbtNext = wakeAt(next.wakeDate, next.bodyOff).minus(Duration.ofHours(2))
                val (seek, avoid) = if (dir < 0)
                    (cbtNext.minus(Duration.ofHours(5)) to cbtNext.minus(Duration.ofHours(1))) to (cbt to cbt.plus(Duration.ofHours(4)))
                else
                    (cbt to cbt.plus(Duration.ofHours(5))) to (cbtNext.minus(Duration.ofHours(5)) to cbtNext)
                for ((a, z) in awake(seek, w, b, sleeps)) events += Event(Kind.LIGHT, a, z, tr("Get bright light", "Helles Licht suchen"),
                    if (travel) tr("Cabin lights or a bright screen on board; daylight outside if you can.", "An Bord Kabinenlicht oder ein heller Bildschirm, draußen möglichst Tageslicht.")
                    else tr("Outdoors is best, even cloudy. Otherwise sit by a window or use bright lamps.", "Am besten draußen, auch bei Wolken. Sonst ans Fenster setzen oder helle Lampen nutzen."),
                    a, tr("Get bright light now", "Jetzt helles Licht suchen"))
                for ((a, z) in awake(avoid, w, b, sleeps)) events += Event(Kind.DARK, a, z, tr("Avoid bright light", "Helles Licht meiden"),
                    tr("Sunglasses outside, dim the lights, screens on night mode.", "Draußen Sonnenbrille, Licht dimmen, Bildschirme auf Nachtmodus."), a, tr("Sunglasses on: avoid bright light", "Sonnenbrille auf: helles Licht meiden"))
            }

            // Caffeine: from waking until seven hours before the next sleep.
            if (p.caffeine) {
                val nextSleep = planeSleep.filter { travel }.minByOrNull { it.first }?.first?.let { minOf(it, b) } ?: b
                val cutoff = nextSleep.minus(Duration.ofHours(7))
                if (Duration.between(w, cutoff).toMinutes() >= 60) events += Event(Kind.COFFEE, w, cutoff,
                    tr("Coffee OK", "Kaffee okay"), tr("Caffeine helps you stay awake now, but none after the cut-off.", "Koffein hilft dir jetzt wach zu bleiben, danach aber keins mehr."),
                    cutoff, tr("Last coffee of the day", "Letzter Kaffee des Tages"))
            }

            // Meals, by the clock of where you are.
            if (p.meals) {
                val meals = listOf(
                    w.plus(Duration.ofMinutes(30)) to tr("Breakfast", "Frühstück"),
                    w.plus(Duration.ofHours(5)) to tr("Lunch", "Mittagessen"),
                    b.minus(Duration.ofHours(4)) to tr("Dinner", "Abendessen"),
                )
                for ((t, name) in meals) {
                    if (sleeps.any { !t.isBefore(it.first) && t.isBefore(it.second) }) continue
                    if (!t.isAfter(w) || !t.isBefore(b)) continue
                    events += Event(Kind.MEAL, t, null, name,
                        if (travel) tr("Eat by the clock of where you are going, even if not hungry.", "Iss nach der Uhrzeit am Ziel, auch ohne Hunger.") else "")
                }
            }

            val lag = zone.rules.getOffset(w).totalSeconds / 60 - night.bodyOff
            val date = w.atZone(zone).toLocalDate()
            val seen = mutableMapOf<Kind, Int>()
            val keyed = events.sortedBy { it.start }.map { e ->
                val n = seen.merge(e.kind, 1, Int::plus)!! - 1
                e.copy(key = "${e.kind.name}|$date|$n")
            }
            days += Day(date, zone, label, keyed, lag)
        }
        return Plan(trip, shift, origin, dest, days, adjustedOn, changes.distinct())
    }

    private fun fmt(min: Int) = if (min % 60 == 0) "${min / 60} h" else "%.1f h".format(Lang.locale, min / 60.0)

    private fun sleepDetail(night: Int, departNight: Int, n: Int, dir: Int): String = when {
        night in 1..n -> if (dir < 0) tr("One hour later than the night before.", "Eine Stunde später als in der Nacht davor.") else tr("One hour earlier than the night before.", "Eine Stunde früher als in der Nacht davor.")
        night == departNight + 1 && dir < 0 -> tr("You'll be tired: go to bed, but not earlier than this.", "Du wirst müde sein: Geh ins Bett, aber nicht früher als hier angegeben.")
        night == departNight + 1 -> tr("You may not feel sleepy. Lie down anyway, dark and cool room.", "Vielleicht bist du nicht müde. Leg dich trotzdem hin, in einem dunklen, kühlen Raum.")
        else -> ""
    }

    /** The part of [window] that falls in the awake time [w, b], minus [sleeps]. */
    private fun awake(window: Pair<Instant, Instant>, w: Instant, b: Instant, sleeps: List<Pair<Instant, Instant>>): List<Pair<Instant, Instant>> {
        var parts = listOf(maxOf(window.first, w) to minOf(window.second, b)).filter { it.first < it.second }
        for ((s, e) in sleeps) parts = parts.flatMap { (a, z) ->
            listOf(a to minOf(z, s), maxOf(a, e) to z).filter { it.first < it.second }
        }
        return parts.filter { Duration.between(it.first, it.second).toMinutes() >= MIN_WINDOW }
    }
}
