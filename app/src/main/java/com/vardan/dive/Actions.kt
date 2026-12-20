package com.vardan.dive

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.CalendarContract
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.TimeZone

/** Direct Android intents: one call instead of many taps. */
object Actions {

    // ---------- apps ----------
    class App(val label: String, val pkg: String)

    private var apps: List<App> = emptyList()
    private var appsAt = 0L

    fun apps(ctx: Context): List<App> {
        if (apps.isEmpty() || SystemClock.uptimeMillis() - appsAt > 5 * 60_000) {
            val pm = ctx.packageManager
            val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            apps = pm.queryIntentActivities(i, 0)
                .map { App(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
                .distinctBy { it.pkg }
            appsAt = SystemClock.uptimeMillis()
        }
        return apps
    }

    fun labelOf(ctx: Context, pkg: String): String = apps(ctx).firstOrNull { it.pkg == pkg }?.label ?: pkg

    fun findApp(ctx: Context, name: String): App? {
        val q = name.lowercase().trim().removePrefix("the ").removeSuffix(" app").trim()
        if (q.isEmpty()) return null
        val all = apps(ctx)
        return all.firstOrNull { it.label.lowercase() == q }
            ?: all.firstOrNull { it.pkg.lowercase() == q }
            ?: all.firstOrNull { it.label.lowercase().startsWith(q) }
            ?: all.firstOrNull { it.label.lowercase().replace(" ", "") == q.replace(" ", "") }
            ?: all.firstOrNull { it.label.lowercase().contains(q) }
            ?: all.firstOrNull { it.pkg.lowercase().contains(q.replace(" ", "")) }
    }

    fun suggestions(ctx: Context, name: String): String {
        val q = name.lowercase()
        return apps(ctx).sortedBy { lev(it.label.lowercase(), q) }.take(6).joinToString { it.label }
    }

    fun launch(ctx: Context, app: App): Boolean {
        val i = ctx.packageManager.getLaunchIntentForPackage(app.pkg) ?: return false
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        ctx.startActivity(i)
        return true
    }

    private fun lev(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) {
                val tmp = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return d[b.length]
    }

    // ---------- links, maps, search ----------
    fun view(ctx: Context, uri: String, pkg: String? = null): Boolean {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (pkg != null && installed(ctx, pkg)) i.setPackage(pkg)
        return try { ctx.startActivity(i); true } catch (_: Exception) {
            if (pkg != null) view(ctx, uri, null) else false
        }
    }

    private fun installed(ctx: Context, pkg: String) =
        try { ctx.packageManager.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }

    const val MAPS = "com.google.android.apps.maps"

    fun directions(ctx: Context, dest: String, origin: String?, mode: String, navigate: Boolean): Boolean {
        val m = when (mode) { "walking" -> "walking"; "transit" -> "transit"; "bicycling" -> "bicycling"; else -> "driving" }
        if (navigate) {
            val short = when (m) { "walking" -> "w"; "bicycling" -> "b"; "transit" -> "r"; else -> "d" }
            return view(ctx, "google.navigation:q=${Uri.encode(dest)}&mode=$short", MAPS)
        }
        val sb = StringBuilder("https://www.google.com/maps/dir/?api=1&destination=").append(Uri.encode(dest))
        if (!origin.isNullOrBlank()) sb.append("&origin=").append(Uri.encode(origin))
        sb.append("&travelmode=").append(m)
        return view(ctx, sb.toString(), MAPS)
    }

    fun search(ctx: Context, q: String) = view(ctx, "https://www.google.com/search?q=" + Uri.encode(q))

    // ---------- clock ----------
    fun alarm(ctx: Context, hour: Int, minute: Int, label: String): Boolean = start(
        ctx, Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
    )

    fun timer(ctx: Context, seconds: Int, label: String): Boolean = start(
        ctx, Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
    )

    private fun start(ctx: Context, i: Intent): Boolean =
        try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: Exception) { false }

    // ---------- calendar reminder ----------
    fun parseTime(s: String): Long {
        val t = s.trim()
        return try {
            OffsetDateTime.parse(t).toInstant().toEpochMilli()
        } catch (_: Exception) {
            LocalDateTime.parse(t.removeSuffix("Z")).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
    }

    /** Writes the event straight into the calendar with an alert. Falls back to the calendar's own screen. */
    fun reminder(ctx: Context, title: String, startMs: Long, durMin: Int, alertMin: Int, notes: String): String {
        val granted = ctx.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
            ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
        val calId = if (granted) pickCalendar(ctx) else null
        if (calId == null) {
            val i = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, startMs + durMin * 60_000L)
                .putExtra(CalendarContract.Events.TITLE, title)
                .putExtra(CalendarContract.Events.DESCRIPTION, notes)
            return if (start(ctx, i)) "Opened the calendar's new-event screen (no calendar permission). Tap Save on screen."
            else "Could not open a calendar app."
        }
        val cr = ctx.contentResolver
        val v = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.DTSTART, startMs)
            put(CalendarContract.Events.DTEND, startMs + durMin * 60_000L)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DESCRIPTION, notes)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            put(CalendarContract.Events.HAS_ALARM, 1)
        }
        val uri = cr.insert(CalendarContract.Events.CONTENT_URI, v) ?: return "Calendar insert failed."
        val eventId = uri.lastPathSegment?.toLongOrNull() ?: return "Calendar insert failed."
        cr.insert(CalendarContract.Reminders.CONTENT_URI, ContentValues().apply {
            put(CalendarContract.Reminders.EVENT_ID, eventId)
            put(CalendarContract.Reminders.MINUTES, alertMin)
            put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
        })
        return "Saved to calendar with an alert $alertMin min before."
    }

    private fun pickCalendar(ctx: Context): Long? {
        val proj = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.ACCOUNT_TYPE
        )
        val sel = "${CalendarContract.Calendars.VISIBLE}=1 AND " +
            "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL}>=${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR}"
        var best: Long? = null
        var bestScore = -1
        ctx.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, proj, sel, null, null)?.use { c ->
            while (c.moveToNext()) {
                val score = (if (c.getInt(1) == 1) 2 else 0) + (if (c.getString(2) == "com.google") 1 else 0)
                if (score > bestScore) { bestScore = score; best = c.getLong(0) }
            }
        }
        return best
    }
}
