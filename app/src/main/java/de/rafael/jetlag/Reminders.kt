package de.rafael.jetlag

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.app.Notification
import java.time.Instant

/**
 * Exact alarms for every reminder still ahead, in all trips. Rescheduled whenever the
 * trips or the profile change, after a reboot, an app update or a time-zone change.
 */
object Reminders {
    const val CHANNEL = "plan"
    private const val MAX = 400

    fun reschedule(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java)
        val old = c.getSharedPreferences("alarms", Context.MODE_PRIVATE).getInt("count", 0)
        for (i in 0 until old) {
            PendingIntent.getBroadcast(c, i, Intent(c, ReminderReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let { am.cancel(it); it.cancel() }
        }
        val profile = Store.profile(c)
        val now = Instant.now()
        // Reminders before, and questions ("did you do it?") after, each from the plan as the answers changed it.
        val due = if (!profile.reminders) emptyList() else Store.trips(c).flatMap { trip ->
            val fb = Store.feedback(c, trip.id)
            val plan = runCatching { Planner.plan(trip, profile, fb) }.getOrNull() ?: return@flatMap emptyList()
            plan.days.flatMap { it.events }.flatMap { e ->
                listOfNotNull(
                    e.remindAt?.let { Triple(it, e, "") },
                    e.askAt?.takeIf { e.key !in fb }?.let { Triple(it, e, trip.id) },
                )
            }
        }.filter { it.first.isAfter(now) }.sortedBy { it.first }.take(MAX)
        val exact = am.canScheduleExactAlarms()
        due.forEachIndexed { i, (at, e, askTrip) ->
            val intent = Intent(c, ReminderReceiver::class.java).putExtra("id", i)
            if (askTrip.isEmpty()) intent.putExtra("text", e.remindText).putExtra("detail", e.detail)
            else intent.putExtra("text", question(e)).putExtra("detail", e.title)
                .putExtra("trip", askTrip).putExtra("key", e.key).putExtra("min", e.minutes).putExtra("sleep", e.isSleep)
            val pi = PendingIntent.getBroadcast(c, i, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val t = at.toEpochMilli()
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
            else am.setWindow(AlarmManager.RTC_WAKEUP, t, 5 * 60_000L, pi)
        }
        c.getSharedPreferences("alarms", Context.MODE_PRIVATE).edit().putInt("count", due.size).apply()
    }

    fun question(e: Event) = when (e.kind) {
        Kind.SLEEP -> tr("How did you sleep?", "Wie hast du geschlafen?")
        Kind.PLANE_SLEEP -> tr("Did you sleep on the plane?", "Hast du im Flugzeug geschlafen?")
        Kind.NAP -> tr("How was the nap?", "Wie war das Nickerchen?")
        Kind.LIGHT -> tr("Did you get the bright light?", "Hattest du helles Licht?")
        else -> tr("Did you avoid bright light?", "Hast du helles Licht gemieden?")
    }

    /** Answer labels: sleep is rated, the rest done / partly / skipped. */
    fun answers(sleep: Boolean): List<Pair<String, Feedback>> =
        if (sleep) listOf(tr("Good", "Gut") to Feedback(Did.DONE, 3), tr("OK", "Okay") to Feedback(Did.DONE, 2),
            tr("Bad", "Schlecht") to Feedback(Did.DONE, 1), tr("No sleep", "Kein Schlaf") to Feedback(Did.SKIPPED))
        else listOf(tr("Done", "Gemacht") to Feedback(Did.DONE), tr("Partly", "Teilweise") to Feedback(Did.PARTLY), tr("Skipped", "Ausgelassen") to Feedback(Did.SKIPPED))

    fun channel(c: Context) {
        c.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, tr("Plan reminders", "Erinnerungen zum Plan"), NotificationManager.IMPORTANCE_HIGH)
                .apply { description = tr("Light, sleep and coffee times from your jet lag plan", "Licht-, Schlaf- und Kaffeezeiten aus deinem Jetlag-Plan") })
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        Reminders.channel(c)
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(c, Reminders.CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(0xFF4FD1C5.toInt())
            .setContentTitle(intent.getStringExtra("text"))
            .setContentText(intent.getStringExtra("detail"))
            .setStyle(Notification.BigTextStyle().bigText(intent.getStringExtra("detail")))
            .setContentIntent(open)
            .setAutoCancel(true)
        val id = 1000 + intent.getIntExtra("id", 0)
        intent.getStringExtra("trip")?.let { trip ->
            // Android shows three buttons: the worst answer is left for the app.
            Reminders.answers(intent.getBooleanExtra("sleep", false)).take(3).forEachIndexed { j, (label, f) ->
                val a = Intent(c, FeedbackReceiver::class.java).putExtra("trip", trip).putExtra("key", intent.getStringExtra("key"))
                    .putExtra("did", f.did.name).putExtra("q", f.quality).putExtra("min", intent.getIntExtra("min", 0)).putExtra("notif", id)
                val pi = PendingIntent.getBroadcast(c, id * 4 + j, a, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                n.addAction(Notification.Action.Builder(null, label, pi).build())
            }
        }
        c.getSystemService(NotificationManager::class.java).notify(id, n.build())
    }
}

/** An answer tapped in a notification: store it, recalculate, reschedule. */
class FeedbackReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        Store.putFeedback(c, intent.getStringExtra("trip") ?: return, intent.getStringExtra("key") ?: return,
            Feedback(Did.valueOf(intent.getStringExtra("did")!!), intent.getIntExtra("q", 0), intent.getIntExtra("min", 0)))
        c.getSystemService(NotificationManager::class.java).cancel(intent.getIntExtra("notif", 0))
        Reminders.reschedule(c)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) = Reminders.reschedule(c)
}
