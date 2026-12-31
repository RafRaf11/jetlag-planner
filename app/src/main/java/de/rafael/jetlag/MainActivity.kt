package de.rafael.jetlag

import android.Manifest
import android.app.AlarmManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Phones stay upright; tablets turn with the device.
        if (resources.configuration.smallestScreenWidthDp < 600)
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        enableEdgeToEdge()
        Reminders.channel(this)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        Reminders.reschedule(this)
        setContent { NightlineTheme { App() } }
    }

    override fun onResume() {
        super.onResume()
        Reminders.reschedule(this)
    }
}

private val Teal = Color(0xFF4FD1C5)
private val Amber = Color(0xFFFFC542)

private fun kindColor(k: Kind): Color = when (k) {
    Kind.SLEEP, Kind.PLANE_SLEEP -> Color(0xFF5B6EAE)
    Kind.NAP -> Color(0xFF8C9BD0)
    Kind.LIGHT -> Amber
    Kind.DARK -> Color(0xFF6B4E9B)
    Kind.COFFEE -> Color(0xFF9C6B45)
    Kind.MEAL -> Color(0xFF2E9E6A)
    Kind.FLIGHT -> Teal
    Kind.INFO -> Color.Gray
    Kind.ZONE -> Amber
}

private fun kindIcon(k: Kind) = when (k) {
    Kind.SLEEP -> "🛏"; Kind.PLANE_SLEEP -> "😴"; Kind.NAP -> "💤"; Kind.LIGHT -> "☀️"
    Kind.DARK -> "🕶"; Kind.COFFEE -> "☕"; Kind.MEAL -> "🍽"; Kind.FLIGHT -> "✈️"; Kind.INFO -> "🚌"; Kind.ZONE -> "🕓"
}

private val hm = DateTimeFormatter.ofPattern("HH:mm")
private val dayFmt get() = Lang.day

/** The clock the phone shows at [t]: the zone of the last airport you were on the ground at, since it only syncs over cellular after landing. */
private fun zoneAt(p: Plan, t: Instant): ZoneId =
    p.trip.legs.sortedBy { it.arrInstant }.lastOrNull { !t.isBefore(it.arrInstant) }?.arrZone ?: p.home

private fun shortZone(z: ZoneId, p: Plan): String = when (z) {
    p.home -> p.trip.legs.first().from.uppercase()
    else -> p.trip.legs.last().to.uppercase()
}

private enum class Screen { PLAN, TRIPS, SETTINGS }

@Composable
private fun App() {
    val ctx = LocalContext.current
    var trips by remember { mutableStateOf(Store.trips(ctx)) }
    var profile by remember { mutableStateOf(Store.profile(ctx)) }
    var screen by remember { mutableStateOf(Screen.PLAN) }
    var selected by remember { mutableStateOf(defaultTrip(trips)) }
    var now by remember { mutableStateOf(Instant.now()) }
    var fbTick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = Instant.now(); fbTick++ } }

    fun saveTrips(t: List<Trip>) { trips = t; Store.saveTrips(ctx, t); Reminders.reschedule(ctx) }
    fun saveProfile(p: Profile) { profile = p; Store.saveProfile(ctx, p); Reminders.reschedule(ctx) }

    val trip = trips.firstOrNull { it.id == selected } ?: trips.firstOrNull()
    // Answers can also come from notification buttons: read them again every tick.
    val fb = remember(trip?.id, fbTick) { trip?.let { Store.feedback(ctx, it.id) } ?: emptyMap() }
    val plan = remember(trip, profile, fb, Lang.german) { trip?.let { runCatching { Planner.plan(it, profile, fb) } } }
    val base = remember(trip, profile, Lang.german) { trip?.let { runCatching { Planner.plan(it, profile) }.getOrNull() } }
    fun answer(key: String, f: Feedback?) {
        val t = trip ?: return
        Store.putFeedback(ctx, t.id, key, f); fbTick++; Reminders.reschedule(ctx)
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            if (screen == Screen.SETTINGS) SettingsScreen(profile, ::saveProfile) { screen = Screen.PLAN } else {
            BackHandler(screen == Screen.TRIPS) { screen = Screen.PLAN }
            AppBar(if (screen == Screen.PLAN) "Jetlag Planner" else tr("Trips", "Reisen"), { screen = Screen.SETTINGS }) {
                if (screen == Screen.PLAN) TextButton({ screen = Screen.TRIPS }) { Text(tr("Trips", "Reisen")) }
                else TextButton({ screen = Screen.PLAN }) { Text("Plan") }
            }
            if (screen == Screen.PLAN) PlanScreen(trips, trip, plan, base, fb, now, ::answer) { selected = it } else TripsScreen(trips, ::saveTrips)
            }
        }
    }
}

/** The trip that is under way or comes next; else the last one. */
private fun defaultTrip(trips: List<Trip>): String? {
    val now = Instant.now()
    return (trips.firstOrNull { t ->
        val end = t.legs.maxOfOrNull { it.arrInstant } ?: return@firstOrNull false
        end.plus(Duration.ofDays(10)).isAfter(now)
    } ?: trips.lastOrNull())?.id
}

@Composable
private fun PlanScreen(
    trips: List<Trip>, trip: Trip?, result: Result<Plan>?, base: Plan?, fb: Map<String, Feedback>, now: Instant,
    answer: (String, Feedback?) -> Unit, select: (String) -> Unit,
) {
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    if (trip == null || result == null) {
        Text(tr("No trips yet. Add one under Trips.", "Noch keine Reisen. Füge unter Reisen eine hinzu."), Modifier.padding(24.dp)); return
    }
    val plan = result.getOrElse {
        Text(tr("This trip can't be planned: ${it.message}", "Diese Reise lässt sich nicht planen: ${it.message}"), Modifier.padding(24.dp)); return
    }
    val today = plan.days.indexOfLast { d -> d.events.isNotEmpty() && !d.events.first().start.isAfter(now) }.coerceAtLeast(0)
    var dayIdx by remember(plan) { mutableStateOf(today) }

    val chips: @Composable () -> Unit = {
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(trips) { t -> FilterChip(t.id == trip.id, { select(t.id) }, { Text(t.name) }) }
        }
    }
    if (wide) {
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(360.dp).fillMaxHeight()) {
                Spacer(Modifier.height(8.dp)); chips()
                Summary(plan, base, fb, now)
                LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(plan.days) { i, d ->
                        Card(
                            Modifier.fillMaxWidth().clickable { dayIdx = i },
                            colors = CardDefaults.cardColors(
                                if (i == dayIdx) MaterialTheme.colorScheme.primary.copy(alpha = .18f) else MaterialTheme.colorScheme.surfaceContainer),
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Row { Text(dayFmt.format(d.date), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                    if (i == today) Text(tr("today", "heute"), color = MaterialTheme.colorScheme.primary) }
                                Text(d.label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                                Spacer(Modifier.height(6.dp)); DayStrip(plan, d, Modifier.fillMaxWidth().height(14.dp))
                            }
                        }
                    }
                }
            }
            VerticalDivider()
            plan.days.getOrNull(dayIdx)?.let { d ->
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(20.dp)) {
                    DayDetail(plan, d, now, big = true, fb, answer)
                }
            }
        }
    } else {
        val list = rememberLazyListState()
        LaunchedEffect(plan) { list.scrollToItem(today + 1) }
        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
            item { Spacer(Modifier.height(8.dp)); chips(); Summary(plan, base, fb, now) }
            items(plan.days) { d ->
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
                    Column(Modifier.padding(14.dp)) { DayDetail(plan, d, now, big = false, fb, answer) }
                }
            }
        }
    }
}

@Composable
private fun Summary(plan: Plan, base: Plan?, fb: Map<String, Feedback>, now: Instant) {
    val h = plan.shiftMinutes / 60.0
    val dir = when { plan.shiftMinutes < 0 -> tr("west", "nach Westen"); plan.shiftMinutes > 0 -> tr("east", "nach Osten"); else -> "" }
    val next = plan.days.flatMap { it.events }.filter { (it.end ?: it.start).isAfter(now) && it.kind != Kind.MEAL }
        .sortedBy { it.start }.take(3)
    Card(Modifier.fillMaxWidth().padding(12.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(14.dp)) {
            Text(if (dir.isEmpty()) tr("No time difference", "Kein Zeitunterschied") else "${fmtH(kotlin.math.abs(h))} $dir",
                fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            plan.adjustedOn?.let { Text(tr("Body clock on local time by ${dayFmt.format(it)}, if you follow the plan.",
                "Innere Uhr ab ${dayFmt.format(it)} auf Ortszeit, wenn du dem Plan folgst.") +
                (base?.adjustedOn?.takeIf { b -> b != it }?.let { b -> tr(" (was ${dayFmt.format(b)})", " (vorher ${dayFmt.format(b)})") } ?: ""),
                color = MaterialTheme.colorScheme.onSurfaceVariant) }
            val open = plan.days.flatMap { it.events }.count { it.askAt?.isBefore(now) == true && it.key !in fb }
            if (open > 0) Text(tr("$open to review below: tell the app how it went and it adjusts the plan.", "$open Punkte unten offen: Sag der App, wie es lief, dann passt sie den Plan an."),
                color = Amber, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            if (plan.changes.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(tr("Adjusted from your answers", "Nach deinen Antworten angepasst"), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                for (c in plan.changes.takeLast(4)) Text("• $c", fontSize = 13.sp)
            }
            if (next.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(tr("Now and next", "Jetzt und als Nächstes"), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                for (e in next) {
                    val z = zoneAt(plan, e.start)
                    val active = !e.start.isAfter(now)
                    Text("${kindIcon(e.kind)}  ${if (active) tr("now", "jetzt") else dayFmt.format(e.start.atZone(z)) + " " + hm.format(e.start.atZone(z))}" +
                        (e.end?.let { " – " + hm.format(it.atZone(z)) } ?: "") + "  ${e.title}",
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
    }
}

private fun fmtH(h: Double) = if (h % 1.0 == 0.0) "${h.toInt()} h" else String.format(Lang.locale, "%.1f h", h)

/** The day from 00:00 to 24:00 local, with sleep, light, dark and flights painted in. */
@Composable
private fun DayStrip(plan: Plan, d: Day, modifier: Modifier) {
    val start = d.date.atStartOfDay(d.zone).toInstant()
    val end = d.date.plusDays(1).atStartOfDay(d.zone).toInstant()
    val total = Duration.between(start, end).toMinutes().toFloat()
    // Include the sleep that ends this morning, from the day before.
    val idx = plan.days.indexOf(d)
    val events = d.events + (plan.days.getOrNull(idx - 1)?.events?.filter { it.kind == Kind.SLEEP } ?: emptyList())
    val bg = MaterialTheme.colorScheme.surfaceVariant
    val order = listOf(Kind.COFFEE, Kind.LIGHT, Kind.DARK, Kind.FLIGHT, Kind.SLEEP, Kind.PLANE_SLEEP, Kind.NAP)
    Canvas(modifier.clip(RoundedCornerShape(4.dp))) {
        drawRect(bg)
        for (k in order) for (e in events.filter { it.kind == k && it.end != null }) {
            val a = Duration.between(start, maxOf(e.start, start)).toMinutes() / total
            val b = Duration.between(start, minOf(e.end!!, end)).toMinutes() / total
            if (b <= a) continue
            val (y, hgt) = if (k == Kind.COFFEE || k == Kind.FLIGHT) size.height * .7f to size.height * .3f else 0f to size.height
            drawRect(kindColor(k), Offset(a * size.width, y), Size((b - a) * size.width, hgt))
        }
        for (h in listOf(6, 12, 18)) drawLine(Color.White.copy(alpha = .35f), Offset(size.width * h / 24f, 0f), Offset(size.width * h / 24f, size.height), 1f)
    }
}

/** 0, 6, 12, 18 and 24 under the strip, each centred below its hour; the outer two stay inside the edges. */
@Composable
private fun HourLabels() {
    Layout({ for (l in listOf("0", "6", "12", "18", "24")) Text(l, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        Modifier.fillMaxWidth()) { texts, limits ->
        val placed = texts.map { it.measure(limits.copy(minWidth = 0)) }
        val width = limits.maxWidth
        layout(width, placed.maxOf { it.height }) {
            placed.forEachIndexed { i, p -> p.place((width * i / 4 - p.width / 2).coerceIn(0, width - p.width), 0) }
        }
    }
}

@Composable
private fun DayDetail(plan: Plan, d: Day, now: Instant, big: Boolean, fb: Map<String, Feedback>, answer: (String, Feedback?) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(dayFmt.format(d.date), fontSize = if (big) 24.sp else 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text(d.label, color = MaterialTheme.colorScheme.primary)
    }
    if (d.lagMinutes != 0) Text(fmtH(kotlin.math.abs(d.lagMinutes) / 60.0).let { h ->
        if (d.lagMinutes > 0) tr("Body clock $h behind local time", "Innere Uhr $h hinter der Ortszeit")
        else tr("Body clock $h ahead of local time", "Innere Uhr $h vor der Ortszeit") },
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    Spacer(Modifier.height(8.dp))
    DayStrip(plan, d, Modifier.fillMaxWidth().height(if (big) 22.dp else 14.dp))
    HourLabels()
    Spacer(Modifier.height(6.dp))
    for (e in d.events) {
        EventRow(plan, e, now, big)
        if (e.askAt?.isBefore(now) == true) Review(e, fb[e.key], answer)
    }
}

@Composable
private fun EventRow(plan: Plan, e: Event, now: Instant, big: Boolean) {
    if (e.kind == Kind.ZONE) {
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .background(Amber.copy(alpha = .18f), RoundedCornerShape(8.dp)).padding(10.dp)) {
            Text("🕓 ${e.title}", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text(tr("Landing", "Landung") + " ${hm.format(e.start.atZone(plan.home))} ${shortZone(plan.home, plan)} = " +
                "${hm.format(e.start.atZone(plan.away))} ${shortZone(plan.away, plan)}. ${e.detail}",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val z = zoneAt(plan, e.start)
    val other = if (z == plan.home) plan.away else plan.home
    val active = !e.start.isAfter(now) && (e.end ?: e.start.plusSeconds(60)).isAfter(now)
    val past = (e.end ?: e.start).isBefore(now)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp)
            .then(if (active) Modifier.background(kindColor(e.kind).copy(alpha = .15f), RoundedCornerShape(6.dp)) else Modifier),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.padding(top = 4.dp).size(4.dp, 30.dp).background(kindColor(e.kind), RoundedCornerShape(2.dp)))
        Column(Modifier.width(if (big) 120.dp else 96.dp).padding(start = 8.dp)) {
            Text(hm.format(e.start.atZone(z)) + (e.end?.let { "–" + hm.format(it.atZone(zoneAt(plan, it))) } ?: ""),
                fontWeight = FontWeight.SemiBold, fontSize = if (big) 16.sp else 14.sp)
            if (z != other) Text("${hm.format(e.start.atZone(other))} ${shortZone(other, plan)}", fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f)) {
            Text("${kindIcon(e.kind)} ${e.title}", fontSize = if (big) 16.sp else 14.sp,
                color = if (past) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (e.detail.isNotEmpty()) Text(e.detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** "Did you do it?" under a past event; the answer can be changed by tapping it again. */
@Composable
private fun Review(e: Event, given: Feedback?, answer: (String, Feedback?) -> Unit) {
    val opts = Reminders.answers(e.isSleep)
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, bottom = 6.dp)) {
        if (given == null) Text(Reminders.question(e), fontSize = 13.sp, color = Amber)
        // On a line of their own, and on a second one if the text is set large: every answer must stay in reach.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, f) in opts) {
                val on = given != null && given.did == f.did && given.quality == f.quality
                if (given != null && !on) continue
                FilterChip(on, {
                    answer(e.key, if (on) null else f.copy(plannedMin = e.minutes))
                }, { Text(if (on) "✓ $label" else label, fontSize = 13.sp, maxLines = 1, softWrap = false) })
            }
        }
    }
}

// ---------- Trips ----------

private val editFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

@Composable
private fun TripsScreen(trips: List<Trip>, save: (List<Trip>) -> Unit) {
    var editing by remember { mutableStateOf<Trip?>(null) }
    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(trips) { t ->
            Card(Modifier.fillMaxWidth().clickable { editing = t }, colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(14.dp)) {
                    Text(t.name, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    for (l in t.legs) Text("${l.flight}  ${l.from}→${l.to}  ${editFmt.format(l.dep)} → ${hm.format(l.arr)}",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(tr("Shift ${t.preShiftDays} day(s) before", "Verschiebung ab ${t.preShiftDays} Tag(en) vorher"), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item {
            Button({ editing = Trip(UUID.randomUUID().toString(), tr("New trip", "Neue Reise"), emptyList(), 2) }) { Text(tr("Add trip", "Reise hinzufügen")) }
        }
    }
    editing?.let { t ->
        TripEditor(t, onDismiss = { editing = null },
            onDelete = { save(trips.filter { it.id != t.id }); editing = null },
            onSave = { nt ->
                save(if (trips.any { it.id == nt.id }) trips.map { if (it.id == nt.id) nt else it } else trips + nt)
                editing = null
            })
    }
}

private class LegDraft(l: Leg?) {
    var flight by mutableStateOf(l?.flight ?: "")
    var from by mutableStateOf(l?.from ?: "")
    var to by mutableStateOf(l?.to ?: "")
    var dep by mutableStateOf(l?.dep?.let(editFmt::format) ?: "")
    var arr by mutableStateOf(l?.arr?.let(editFmt::format) ?: "")
    fun parse(): Leg? = runCatching {
        if (!Airports.isValid(from) || !Airports.isValid(to)) return null
        Leg(flight.trim(), from.trim().uppercase(), to.trim().uppercase(),
            LocalDateTime.parse(dep.trim(), editFmt), LocalDateTime.parse(arr.trim(), editFmt))
    }.getOrNull()
}

@Composable
private fun TripEditor(t: Trip, onDismiss: () -> Unit, onDelete: () -> Unit, onSave: (Trip) -> Unit) {
    var name by remember { mutableStateOf(t.name) }
    var pre by remember { mutableStateOf(t.preShiftDays) }
    var airportBy by remember { mutableStateOf(AirportEntry.text(t)) }
    var toAirport by remember { mutableStateOf(t.toAirportMinutes.toString()) }
    val legs = remember { mutableStateListOf(*t.legs.map { LegDraft(it) }.toTypedArray()) }
    val parsed = legs.map { it.parse() }
    val flights = parsed.filterNotNull().sortedBy { it.depInstant }
    // While a flight is incomplete the first departure is not known for sure.
    val firstDep = flights.firstOrNull()?.dep?.takeIf { flights.size == parsed.size }
    val airport = AirportEntry.parse(airportBy, firstDep)
    val draft = t.copy(name = name.trim(), legs = flights, preShiftDays = pre, toAirportMinutes = toAirport.toIntOrNull() ?: 60,
        airportBy = (airport as? AirportEntry.At)?.time, airportBefore = (airport as? AirportEntry.Before)?.minutes)
    val ok = name.isNotBlank() && airport != null && parsed.isNotEmpty() && parsed.all { it != null } &&
        parsed.filterNotNull().all { it.arrInstant.isAfter(it.depInstant) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Trip", "Reise")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Shift before flying: $pre day(s)", "Verschiebung vor dem Flug: $pre Tag(e)"), Modifier.weight(1f))
                    TextButton({ if (pre > 0) pre-- }) { Text("−") }
                    TextButton({ if (pre < 5) pre++ }) { Text("+") }
                }
                OutlinedTextField(airportBy, { airportBy = it }, label = { Text(tr("At the airport, hours before departure", "Am Flughafen, Stunden vor Abflug")) },
                    placeholder = { Text(tr("2.5", "2,5")) },
                    isError = airport == null && (firstDep != null || !airportBy.contains(':')), singleLine = true,
                    supportingText = {
                        Text(when {
                            airport != null && firstDep != null -> {
                                fun at(i: Instant) = i.atZone(flights.first().depZone).toLocalDateTime()
                                    .let { if (it.toLocalDate() == firstDep.toLocalDate()) hm.format(it) else editFmt.format(it) }
                                val there = at(draft.airportInstant()); val leave = at(draft.leaveInstant())
                                tr("At the airport $there, leave at $leave", "Am Flughafen $there, Aufbruch $leave")
                            }
                            airport != null || firstDep == null && airportBy.contains(':') -> tr("Hours such as 1.5, or a time such as 17:05", "Stunden wie 1,5 oder eine Uhrzeit wie 17:05")
                            else -> tr("Hours up to 12 (1.5) or a time before departure (17:05)", "Stunden bis 12 (1,5) oder Uhrzeit vor dem Abflug (17:05)")
                        })
                    })
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(toAirport, { toAirport = it.filter(Char::isDigit) }, label = { Text(tr("Door to airport, minutes", "Tür bis Flughafen, Minuten")) }, singleLine = true)
                Text(tr("Flight times are local at each airport (yyyy-MM-dd HH:mm). Airports: IATA code or a zone like Europe/Berlin.", "Flugzeiten sind die Ortszeit am jeweiligen Flughafen (JJJJ-MM-TT HH:MM). Flughäfen: IATA-Code oder eine Zone wie Europe/Berlin."),
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                legs.forEachIndexed { i, l ->
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("Flight ${i + 1}", "Flug ${i + 1}"), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        if (parsed[i] == null) Text(tr("incomplete", "unvollständig"), color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                        TextButton({ legs.removeAt(i) }) { Text(tr("Remove", "Entfernen")) }
                    }
                    OutlinedTextField(l.flight, { l.flight = it }, label = { Text(tr("Flight no.", "Flugnummer")) }, singleLine = true)
                    Row {
                        OutlinedTextField(l.from, { l.from = it }, Modifier.weight(1f), label = { Text(tr("From", "Von")) }, singleLine = true)
                        Spacer(Modifier.width(8.dp))
                        OutlinedTextField(l.to, { l.to = it }, Modifier.weight(1f), label = { Text(tr("To", "Nach")) }, singleLine = true)
                    }
                    OutlinedTextField(l.dep, { l.dep = it }, label = { Text(tr("Departs", "Abflug")) }, singleLine = true)
                    OutlinedTextField(l.arr, { l.arr = it }, label = { Text(tr("Arrives", "Ankunft")) }, singleLine = true)
                }
                TextButton({ legs.add(LegDraft(null)) }) { Text(tr("Add flight", "Flug hinzufügen")) }
                TextButton(onDelete) { Text(tr("Delete trip", "Reise löschen"), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton({ onSave(draft) }, enabled = ok) { Text(tr("Save", "Speichern")) }
        },
        dismissButton = { TextButton(onDismiss) { Text(tr("Cancel", "Abbrechen")) } },
    )
}

// ---------- Settings ----------

@Composable
private fun SettingsScreen(p: Profile, save: (Profile) -> Unit, close: () -> Unit) {
    val ctx = LocalContext.current
    var bed by remember { mutableStateOf(hm.format(p.bed)) }
    var wake by remember { mutableStateOf(hm.format(p.wake)) }
    fun time(s: String) = runCatching { LocalTime.parse(s.trim(), hm) }.getOrNull()
    SettingsPage("Jetlag Planner", close, onLanguage = { Reminders.channel(ctx); Reminders.reschedule(ctx) }) {
        SettingsGroup(tr("Your usual night at home", "Deine übliche Nacht zu Hause")) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                OutlinedTextField(bed, { bed = it; time(it)?.let { t -> save(p.copy(bed = t)) } }, Modifier.weight(1f),
                    label = { Text(tr("Bedtime", "Schlafenszeit")) }, isError = time(bed) == null, singleLine = true)
                Spacer(Modifier.width(12.dp))
                OutlinedTextField(wake, { wake = it; time(it)?.let { t -> save(p.copy(wake = t)) } }, Modifier.weight(1f),
                    label = { Text(tr("Wake-up", "Aufwachen")) }, isError = time(wake) == null, singleLine = true)
            }
        }
        SettingsGroup(tr("In the plan", "Im Plan")) {
            SwitchRow(tr("Coffee times", "Kaffeezeiten"), null, p.caffeine) { save(p.copy(caffeine = it)) }
            SwitchRow(tr("Meal times", "Essenszeiten"), null, p.meals) { save(p.copy(meals = it)) }
            SwitchRow(tr("Naps", "Nickerchen"), null, p.naps) { save(p.copy(naps = it)) }
            SwitchRow(tr("Reminders", "Erinnerungen"), null, p.reminders) { save(p.copy(reminders = it)) }
            if (!ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()) {
                Text(tr("Reminders may come a few minutes late until exact alarms are allowed.", "Erinnerungen können ein paar Minuten zu spät kommen, bis genaue Wecker erlaubt sind."),
                    Modifier.padding(horizontal = 16.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton({ ctx.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}"))) }, Modifier.padding(horizontal = 4.dp)) {
                    Text(tr("Allow exact alarms", "Genaue Wecker erlauben"))
                }
            }
        }
        SettingsGroup(tr("How it works", "So funktioniert es")) {
        Text(tr("Your body clock is lowest about two hours before you usually wake. Light in the hours before that point " +
            "moves the clock later (going west); light in the hours after it moves the clock earlier (going east). " +
            "The plan places light, darkness, sleep, coffee and meals so the clock moves about 1.5 h a day west or 1 h a day east, " +
            "and shifts your nights 1 h a day before you fly. It is a rule-of-thumb model, not medical advice.",
            "Deine innere Uhr hat ihren Tiefpunkt etwa zwei Stunden vor deiner üblichen Aufwachzeit. Licht in den Stunden davor " +
            "stellt sie später (Richtung Westen), Licht in den Stunden danach früher (Richtung Osten). " +
            "Der Plan legt Licht, Dunkelheit, Schlaf, Kaffee und Mahlzeiten so, dass sie sich nach Westen um etwa 1,5 h und nach Osten um 1 h am Tag " +
            "verschiebt, und verschiebt deine Nächte schon vor dem Flug um 1 h am Tag. Das ist eine Faustregel, kein medizinischer Rat."),
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp), fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
