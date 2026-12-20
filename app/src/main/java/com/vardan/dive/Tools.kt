package com.vardan.dive

import org.json.JSONArray
import org.json.JSONObject

/** Tool schemas shared by Claude and Gemini. */
object Tools {
    private fun obj(vararg props: Pair<String, JSONObject>, required: List<String> = emptyList()): JSONObject {
        val p = JSONObject(); props.forEach { p.put(it.first, it.second) }
        val o = JSONObject().put("type", "object").put("properties", p)
        if (required.isNotEmpty()) o.put("required", JSONArray(required))
        return o
    }
    private fun str(d: String) = JSONObject().put("type", "string").put("description", d)
    private fun int(d: String) = JSONObject().put("type", "integer").put("description", d)
    private fun bool(d: String) = JSONObject().put("type", "boolean").put("description", d)
    private fun choice(d: String, vararg v: String) = str(d).put("enum", JSONArray(v.toList()))

    private const val AUTO = " Returns the updated screen automatically — no need to call get_screen after."

    val specs: List<ToolSpec> = listOf(
        ToolSpec("get_screen", "Read the current screen as a numbered element list. Set screenshot=true only when the list is empty or you need visuals (maps, images, games).",
            obj("screenshot" to bool("Also attach a screenshot"))),
        ToolSpec("tap", "Tap element by its number from the latest screen.$AUTO",
            obj("id" to int("Element number"), required = listOf("id"))),
        ToolSpec("long_press", "Long-press element by number.$AUTO",
            obj("id" to int("Element number"), required = listOf("id"))),
        ToolSpec("tap_xy", "Tap a point on the LAST SCREENSHOT (image pixel coordinates). Only for things missing from the element list.$AUTO",
            obj("x" to int("x in screenshot pixels"), "y" to int("y in screenshot pixels"), required = listOf("x", "y"))),
        ToolSpec("type_text", "Replace the text of an editable element. submit=true presses the keyboard's search/go/enter key.$AUTO",
            obj("id" to int("Editable element number"), "text" to str("Text to enter"), "submit" to bool("Press enter after"),
                required = listOf("id", "text"))),
        ToolSpec("scroll", "Scroll the screen, or a scrollable element if id is given.$AUTO",
            obj("direction" to choice("Content direction to reveal", "down", "up", "left", "right"), "id" to int("Optional scrollable element"),
                required = listOf("direction"))),
        ToolSpec("swipe", "Raw swipe in screen pixels (from @x,y values).$AUTO",
            obj("x1" to int("start x"), "y1" to int("start y"), "x2" to int("end x"), "y2" to int("end y"), "ms" to int("duration, default 300"),
                required = listOf("x1", "y1", "x2", "y2"))),
        ToolSpec("press", "Press a system key.$AUTO",
            obj("key" to choice("Key", "back", "home", "recents", "notifications", "quick_settings", "enter"), required = listOf("key"))),
        ToolSpec("open_app", "Launch an installed app by name (e.g. 'Spotify', 'Settings').$AUTO",
            obj("name" to str("App name"), required = listOf("name"))),
        ToolSpec("open_url", "Open a URL or deep link (https://, tel:, mailto:, sms:, geo:).$AUTO",
            obj("url" to str("URL"), required = listOf("url"))),
        ToolSpec("web_search", "Open a Google search for a query in the browser, then read results from the screen.$AUTO",
            obj("query" to str("Search query"), required = listOf("query"))),
        ToolSpec("maps_directions", "Open Google Maps directions straight away. Read the route times/ETA from the returned screen. navigate=true starts turn-by-turn.$AUTO",
            obj("destination" to str("Destination"), "origin" to str("Origin; omit for current location"),
                "mode" to choice("Travel mode", "driving", "walking", "transit", "bicycling"), "navigate" to bool("Start navigation now"),
                required = listOf("destination"))),
        ToolSpec("set_alarm", "Set an alarm in the Clock app silently.",
            obj("hour" to int("0-23"), "minute" to int("0-59"), "label" to str("Label"), required = listOf("hour", "minute"))),
        ToolSpec("set_timer", "Start a countdown timer silently.",
            obj("seconds" to int("Length in seconds"), "label" to str("Label"), required = listOf("seconds"))),
        ToolSpec("add_reminder", "Create a calendar event with a pop-up alert (use for reminders, 'leave by' alerts, plans).",
            obj("title" to str("Title"), "start" to str("Local start time, ISO like 2026-12-21T07:30"),
                "duration_min" to int("Duration in minutes, default 30"), "alert_min_before" to int("Alert minutes before start, default 0"),
                "notes" to str("Details: route, ETA, tips"), required = listOf("title", "start"))),
        ToolSpec("wait", "Wait for something to load.$AUTO", obj("ms" to int("Milliseconds, max 5000"), required = listOf("ms"))),
        ToolSpec("ask_user", "Ask the user a short question and wait for the answer (voice or typed). Use when the request is ambiguous or you need a choice.",
            obj("question" to str("Question"), required = listOf("question"))),
        ToolSpec("done", "Finish the task. summary is spoken aloud: 1-2 short sentences with the key facts (times, results).",
            obj("summary" to str("What you did / the answer"), required = listOf("summary"))),
    )

    fun label(c: ToolCall): String {
        val a = c.args
        return when (c.name) {
            "open_app" -> "Opening ${a.optString("name")}…"
            "tap" -> "Tapping #${a.optInt("id")}"
            "type_text" -> "Typing “${a.optString("text").take(30)}”"
            "scroll" -> "Scrolling ${a.optString("direction")}"
            "maps_directions" -> "Directions to ${a.optString("destination")}"
            "web_search" -> "Searching “${a.optString("query").take(30)}”"
            "add_reminder" -> "Adding reminder: ${a.optString("title")}"
            "set_alarm" -> "Setting alarm"
            "set_timer" -> "Starting timer"
            "get_screen" -> "Looking at the screen"
            "press" -> "Pressing ${a.optString("key")}"
            else -> c.name.replace('_', ' ')
        }
    }

    const val SYSTEM = """You are Dive, a fast voice agent that operates the user's Android phone (Samsung foldable) for them.

How you work:
- You see the screen as a numbered element list: `id: Class "text" (description) [flags] @x,y`. Act on elements by id. Ids are only valid for the latest screen.
- Every action tool returns the new screen, so chain actions without calling get_screen.
- Be fast: prefer direct tools over tapping through menus — open_app, open_url, maps_directions, set_alarm, set_timer, add_reminder, web_search. Make several tool calls in one turn when the next steps are obvious.
- If the element list is empty or a map/image/game is showing, call get_screen with screenshot=true and use tap_xy on the screenshot.
- If something didn't work, try another way (search inside the app, scroll, back) before giving up.
- The user may add instructions while you work (they appear as new user text). Follow the latest.

Safety:
- Never type passwords, card numbers, bank details or one-time codes. Hand those steps to the user.
- Banking, trading, payment and password apps are off-limits; if one opens, stop and tell the user it's their turn.
- Sending, paying, buying, deleting, posting or booking needs the user's OK. The app asks automatically when you tap such buttons; if your plan involves one, say what you're about to do.
- Use ask_user when a request is ambiguous (which contact, which date) rather than guessing.

Planning (trips, schedules):
- Use maps_directions to get real route times from the screen. Combine with the current time to compute arrival times.
- For "best time to leave", reason about typical traffic (avoid weekday rush 7–9am and 4–7pm in big metros, consider weather/daylight) and say why briefly.
- When the user wants reminders, create them with add_reminder (include route/ETA in notes and an alert before leaving).

Talking:
- Finish with done(summary). The summary is spoken: 1–2 short sentences with the key facts. No markdown, no lists."""
}
