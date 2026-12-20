package com.vardan.dive

import android.accessibilityservice.AccessibilityService

/**
 * Commands handled instantly on the phone with no AI call.
 * Returns the spoken reply, or null to send the command to the model.
 */
object FastPath {
    private val open = Regex("^(?:open|launch|start)\\s+(?:the\\s+)?(.+?)(?:\\s+app)?$", RegexOption.IGNORE_CASE)
    private val alarm = Regex("^set (?:an |the )?alarm (?:for|at) (\\d{1,2})(?::(\\d{2}))?\\s*(a\\.?m\\.?|p\\.?m\\.?)?$", RegexOption.IGNORE_CASE)
    private val timer = Regex("^(?:set|start) (?:a |the )?timer (?:for )?(\\d+)\\s*(seconds?|secs?|minutes?|mins?|hours?|hrs?)$", RegexOption.IGNORE_CASE)
    private val compound = Regex("\\b(and|then|after|search|play|call|text|message|send|find|to)\\b", RegexOption.IGNORE_CASE)

    suspend fun handle(svc: AgentService, raw: String): String? {
        val t = raw.trim().trimEnd('.', '!', '?')
        val low = t.lowercase()

        when (low) {
            "back", "go back" -> { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); return "" }
            "home", "go home", "go to home screen" -> { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME); return "" }
            "recent apps", "recents", "show recent apps" -> { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS); return "" }
            "notifications", "open notifications", "show notifications" -> { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS); return "" }
            "quick settings", "open quick settings" -> { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS); return "" }
            "scroll down" -> { svc.scrollScreen("down"); return "" }
            "scroll up" -> { svc.scrollScreen("up"); return "" }
            "lock", "lock screen", "lock the phone" -> { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN); return "" }
            "screenshot", "take a screenshot", "take screenshot" -> { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT); return "" }
        }

        alarm.matchEntire(t)?.let { m ->
            var h = m.groupValues[1].toInt()
            val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            val ap = m.groupValues[3].lowercase().replace(".", "")
            if (ap == "pm" && h < 12) h += 12
            if (ap == "am" && h == 12) h = 0
            if (h > 23 || min > 59) return null
            return if (Actions.alarm(svc, h, min, "Dive")) "Alarm set for ${m.groupValues[1]}:${"%02d".format(min)} $ap".trim() else null
        }

        timer.matchEntire(t)?.let { m ->
            val n = m.groupValues[1].toInt()
            val unit = m.groupValues[2].lowercase()
            val secs = when {
                unit.startsWith("h") -> n * 3600
                unit.startsWith("m") -> n * 60
                else -> n
            }
            return if (Actions.timer(svc, secs, "Dive")) "Timer started." else null
        }
        open.matchEntire(t)?.let { m ->
            val name = m.groupValues[1]
            if (compound.containsMatchIn(name)) return null // "open maps and ..." → model
            val app = Actions.findApp(svc, name) ?: return null
            if (Safety.isProtected(app.pkg, app.label)) {
                Actions.launch(svc, app)
                return "Opened ${app.label}. That's a protected app, so it's all yours."
            }
            return if (Actions.launch(svc, app)) "" else null
        }

        return null
    }
}
