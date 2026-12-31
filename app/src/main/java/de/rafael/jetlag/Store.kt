package de.rafael.jetlag

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.LocalTime

/** Trips and the sleep profile, kept as JSON in SharedPreferences. */
object Store {
    private fun prefs(c: Context) = c.getSharedPreferences("jetlag", Context.MODE_PRIVATE)

    fun trips(c: Context): List<Trip> =
        prefs(c).getString("trips", null)?.let { raw -> runCatching { tripsFromJson(raw) }.getOrNull() } ?: emptyList()

    fun saveTrips(c: Context, trips: List<Trip>) = prefs(c).edit().putString("trips", tripsToJson(trips)).apply()

    /** Answers to "did you do it?", per trip, by event key. */
    fun feedback(c: Context, trip: String): Map<String, Feedback> {
        val o = runCatching { JSONObject(prefs(c).getString("fb_$trip", "{}")!!) }.getOrDefault(JSONObject())
        return o.keys().asSequence().associateWith { k ->
            val f = o.getJSONObject(k)
            Feedback(Did.valueOf(f.getString("did")), f.optInt("q", 0), f.optInt("min", 0))
        }
    }

    fun putFeedback(c: Context, trip: String, key: String, f: Feedback?) {
        val o = runCatching { JSONObject(prefs(c).getString("fb_$trip", "{}")!!) }.getOrDefault(JSONObject())
        if (f == null) o.remove(key) else o.put(key, JSONObject().put("did", f.did.name).put("q", f.quality).put("min", f.plannedMin))
        prefs(c).edit().putString("fb_$trip", o.toString()).commit()
    }

    fun profile(c: Context): Profile {
        val p = prefs(c)
        val d = Profile()
        return Profile(
            bed = p.getString("bed", null)?.let(LocalTime::parse) ?: d.bed,
            wake = p.getString("wake", null)?.let(LocalTime::parse) ?: d.wake,
            caffeine = p.getBoolean("caffeine", d.caffeine),
            meals = p.getBoolean("meals", d.meals),
            naps = p.getBoolean("naps", d.naps),
            reminders = p.getBoolean("reminders", d.reminders),
        )
    }

    fun saveProfile(c: Context, p: Profile) = prefs(c).edit()
        .putString("bed", p.bed.toString()).putString("wake", p.wake.toString())
        .putBoolean("caffeine", p.caffeine).putBoolean("meals", p.meals)
        .putBoolean("naps", p.naps).putBoolean("reminders", p.reminders).apply()

    fun tripsToJson(trips: List<Trip>): String = JSONArray().apply {
        for (t in trips) put(JSONObject().apply {
            put("id", t.id); put("name", t.name); put("pre", t.preShiftDays)
            t.airportBy?.let { put("airportBy", it.toString()) }
            t.airportBefore?.let { put("airportBefore", it) }
            put("toAirport", t.toAirportMinutes); put("toAirportNote", t.toAirportNote)
            put("legs", JSONArray().apply {
                for (l in t.legs) put(JSONObject().apply {
                    put("flight", l.flight); put("from", l.from); put("to", l.to)
                    put("dep", l.dep.toString()); put("arr", l.arr.toString())
                })
            })
        })
    }.toString()

    fun tripsFromJson(raw: String): List<Trip> {
        val a = JSONArray(raw)
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val legs = o.getJSONArray("legs")
            Trip(
                o.getString("id"), o.getString("name"),
                (0 until legs.length()).map { j ->
                    val l = legs.getJSONObject(j)
                    Leg(l.getString("flight"), l.getString("from"), l.getString("to"),
                        LocalDateTime.parse(l.getString("dep")), LocalDateTime.parse(l.getString("arr")))
                },
                o.optInt("pre", 0),
                o.optString("airportBy", "").takeIf { it.isNotEmpty() }?.let(LocalDateTime::parse),
                o.optInt("toAirport", 60),
                o.optString("toAirportNote", ""),
                if (o.has("airportBefore")) o.getInt("airportBefore") else null,
            )
        }
    }
}
