package com.vardan.dive

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** The loop: command → model → tools on the phone → model … → done. */
class Agent(private val svc: AgentService) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private val history = mutableListOf<Turn>()
    private val inbox = Channel<String>(Channel.UNLIMITED)
    @Volatile private var pendingConfirm: CompletableDeferred<Boolean>? = null
    @Volatile private var pendingAnswer: CompletableDeferred<String>? = null
    private var lastActive = 0L
    private var lastProvider = ""
    private var snap: Snapshot? = null

    val running: Boolean get() = job?.isActive == true

    companion object {
        private const val MAX_STEPS = 40
        private val STOP = Regex("^(stop|cancel|never ?mind|abort|that's enough)[.!]?$", RegexOption.IGNORE_CASE)
        private val YES = Regex("^(yes|yeah|yep|sure|ok(ay)?|allow|do it|go ahead|confirm|send it)\\b.*", RegexOption.IGNORE_CASE)
        private val NO = Regex("^(no|nope|don't|do not|deny|cancel|stop)\\b.*", RegexOption.IGNORE_CASE)
    }

    fun warm() {
        if (Prefs.provider == "gemini") Http.warm("https://generativelanguage.googleapis.com/")
        else Http.warm("https://api.anthropic.com/")
    }

    // ---------- input ----------

    fun handleUser(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return

        pendingConfirm?.let { d ->
            if (d.isActive) {
                when {
                    YES.matches(t) -> { d.complete(true); return }
                    NO.matches(t) -> { d.complete(false); return }
                }
            }
        }
        if (STOP.matches(t)) { cancel(); return }

        pendingAnswer?.let { d -> if (d.isActive) { d.complete(t); return } }

        if (running) {
            inbox.trySend(t)
            svc.overlay.status("➕ $t")
            return
        }
        val previous = job
        job = scope.launch { previous?.join(); run(t) } // a stopped run still clears the history on its way out
    }

    fun cancel(silent: Boolean = false) {
        val wasRunning = running
        job?.cancel()
        pendingConfirm?.cancel(); pendingAnswer?.cancel()
        svc.overlay.clearConfirm()
        if (!silent && wasRunning) { svc.overlay.status("Stopped"); svc.voice.say("Stopped.") }
    }

    /** Called on every app switch. Bails out the moment a protected app is in front. */
    fun onForeground(pkg: String) {
        if (!running || pkg == svc.packageName || pkg == "com.android.systemui") return
        if (Safety.isProtected(pkg, Actions.labelOf(svc, pkg))) {
            job?.cancel()
            pendingConfirm?.cancel(); pendingAnswer?.cancel()
            svc.overlay.clearConfirm()
            val msg = "${Actions.labelOf(svc, pkg)} is a protected app — your turn."
            svc.overlay.status("🔒 $msg"); svc.voice.say(msg)
        }
    }

    // ---------- loop ----------

    private fun makeLlm(): Llm? = when (Prefs.provider) {
        "gemini" -> Prefs.geminiKey.takeIf { it.isNotBlank() }?.let { GeminiLlm(it, Prefs.geminiModel) }
        else -> Prefs.claudeKey.takeIf { it.isNotBlank() }?.let { ClaudeLlm(it, Prefs.claudeModel) }
    }

    private fun status(s: String) = svc.overlay.status(s)

    private suspend fun run(cmd: String) {
        try {
            status("▶ $cmd")
            FastPath.handle(svc, cmd)?.let { reply ->
                status(if (reply.isEmpty()) "✓ $cmd" else reply)
                if (reply.isNotEmpty()) svc.voice.say(reply)
                return
            }

            val llm = makeLlm()
            if (llm == null) {
                val msg = "Add your ${if (Prefs.provider == "gemini") "Gemini" else "Claude"} API key in the Dive app."
                status(msg); svc.voice.say(msg); return
            }

            // Fresh context after 3 idle minutes or a provider switch; otherwise follow-ups keep context.
            if (SystemClock.uptimeMillis() - lastActive > 180_000 || lastProvider != Prefs.provider) history.clear()
            lastProvider = Prefs.provider

            val now = ZonedDateTime.now()
            val time = now.format(DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy h:mm a z"))
            val first = ScreenReader.capture(svc)
            snap = first
            prune() // drop old screens first, then add the current one
            addUserText("$cmd\n\n[Now: $time. Android ${Build.VERSION.RELEASE}.]\n${first.text}")

            var steps = 0
            while (steps++ < MAX_STEPS) {
                drainInbox()
                status("💭 Thinking…")
                val reply = llm.send(Tools.SYSTEM, Tools.specs, history)
                val parts = mutableListOf<Part>()
                if (reply.text.isNotBlank()) parts += Part.Text(reply.text)
                reply.calls.forEach { parts += Part.Call(it) }
                if (parts.isNotEmpty()) history += Turn("assistant", parts, reply.geminiRaw)

                if (reply.calls.isEmpty()) { finish(reply.text.ifBlank { "Done." }); return }
                if (reply.text.isNotBlank()) status(reply.text)

                val results = mutableListOf<Part>()
                var endMsg: String? = null
                for (c in reply.calls) {
                    if (endMsg != null) { results += Part.Result(c.id, c.name, "skipped"); continue }
                    status(Tools.label(c))
                    val out = try { exec(c) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                        Out("Error: ${e.message}")
                    }
                    results += Part.Result(c.id, c.name, out.text, out.image)
                    if (out.final != null) endMsg = out.final
                }
                prune()
                history += Turn("user", results)
                endMsg?.let { finish(it); return }
            }
            finish("I hit my step limit. Tell me how to continue.")
        } catch (e: CancellationException) {
            history.clear(); throw e
        } catch (e: Exception) {
            history.clear()
            val msg = when ((e as? HttpError)?.code) {
                401, 403 -> "API key rejected. Check it in the Dive app."
                404 -> "Model not found. Check the model name in the Dive app."
                429 -> "Rate limited by the API. Try again in a moment."
                else -> "Error: ${e.message?.take(120)}"
            }
            status("⚠ $msg"); svc.voice.say(msg)
        } finally {
            lastActive = SystemClock.uptimeMillis()
        }
    }

    private fun finish(summary: String) {
        status("✓ $summary")
        svc.voice.say(summary)
    }

    private fun addUserText(t: String) {
        val last = history.lastOrNull()
        if (last != null && last.role == "user") last.parts += Part.Text(t)
        else history += Turn("user", mutableListOf(Part.Text(t)))
    }

    private fun drainInbox() {
        while (true) {
            val extra = inbox.tryReceive().getOrNull() ?: break
            addUserText("[User, while you were working]: $extra")
        }
    }

    /** Only the newest screen stays in context: smaller requests = faster answers. */
    private fun prune() {
        for (t in history) for (p in t.parts) {
            when (p) {
                is Part.Result -> {
                    p.imageB64 = null
                    val i = p.text.indexOf(ScreenReader.MARKER)
                    if (i >= 0) p.text = p.text.substring(0, i) + "[older screen omitted]"
                }
                is Part.Text -> {
                    val i = p.text.indexOf(ScreenReader.MARKER)
                    if (i >= 0) p.text = p.text.substring(0, i) + "[older screen omitted]"
                }
                else -> {}
            }
        }
    }

    // ---------- tools ----------

    private class Out(val text: String, val image: String? = null, val final: String? = null)

    private suspend fun screenOut(prefix: String, screenshot: Boolean = false): Out {
        svc.waitIdle()
        val s = ScreenReader.capture(svc)
        snap = s
        if (Safety.isProtected(s.pkg, Actions.labelOf(svc, s.pkg))) {
            val msg = "${Actions.labelOf(svc, s.pkg)} is a protected app — your turn."
            return Out("$prefix\nSTOP: protected app in front. Do not act.", final = msg)
        }
        var img: String? = null
        var note = ""
        if (screenshot || s.textCount < 3) {
            svc.screenshot()?.let { img = it.b64; note = "\n[screenshot ${it.w}x${it.h} attached; tap_xy uses its pixels]" }
        }
        return Out("$prefix\n${s.text}$note", img)
    }

    private fun node(id: Int) = snap?.nodes?.get(id)

    /** Asks before taps that send, pay, delete, post… */
    private suspend fun allowed(what: String): Boolean {
        val d = CompletableDeferred<Boolean>()
        pendingConfirm = d
        val q = "Allow: $what?"
        svc.overlay.confirm(q) { d.complete(it) }
        svc.voice.say("Should I $what? Say yes or no.")
        val ok = withTimeoutOrNull(60_000) { d.await() } ?: false
        pendingConfirm = null
        svc.overlay.clearConfirm()
        return ok
    }

    private suspend fun exec(c: ToolCall): Out {
        val a = c.args
        when (c.name) {
            "get_screen" -> return screenOut("OK", a.optBoolean("screenshot"))

            "tap", "long_press" -> {
                val n = node(a.optInt("id")) ?: return Out("No element ${a.optInt("id")} on the latest screen. Call get_screen.")
                val label = ScreenReader.label(n)
                if (Safety.isRisky(label) && !allowed("tap “${label.take(40)}”")) return Out("User denied. Do not retry; ask or stop.")
                val ok = if (c.name == "tap") svc.click(n) else svc.longPress(n)
                return screenOut(if (ok) "Tapped “${label.take(40)}”." else "Tap may have failed.")
            }

            "tap_xy" -> {
                val sc = svc.lastShotScale.takeIf { it > 0f } ?: 1f
                svc.tapAt(a.optInt("x") / sc, a.optInt("y") / sc)
                return screenOut("Tapped point.")
            }

            "type_text" -> {
                val n = node(a.optInt("id")) ?: return Out("No element ${a.optInt("id")}. Call get_screen.")
                val ok = svc.setText(n, a.optString("text"))
                if (a.optBoolean("submit")) { delay(80); svc.imeEnter() }
                return screenOut(if (ok) "Typed." else "Couldn't set text; try tapping the field first.")
            }

            "scroll" -> {
                val dir = a.optString("direction", "down")
                val n = if (a.has("id")) node(a.optInt("id")) else null
                val done = n?.let {
                    it.performAction(
                        if (dir == "down" || dir == "right") android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        else android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    )
                } ?: false
                if (!done) svc.scrollScreen(dir)
                return screenOut("Scrolled $dir.")
            }

            "swipe" -> {
                svc.swipe(a.optInt("x1").toFloat(), a.optInt("y1").toFloat(), a.optInt("x2").toFloat(), a.optInt("y2").toFloat(),
                    a.optLong("ms", 300).coerceIn(50, 3000))
                return screenOut("Swiped.")
            }

            "press" -> {
                val k = a.optString("key")
                when (k) {
                    "back" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    "home" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                    "recents" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
                    "notifications" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                    "quick_settings" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
                    "enter" -> svc.imeEnter()
                }
                return screenOut("Pressed $k.")
            }

            "open_app" -> {
                val name = a.optString("name")
                val app = Actions.findApp(svc, name)
                    ?: return Out("No app named '$name'. Closest: ${Actions.suggestions(svc, name)}")
                if (Safety.isProtected(app.pkg, app.label)) {
                    return Out("${app.label} is protected. Do not open it.", final = "${app.label} is a protected app, so I'll leave that one to you.")
                }
                Actions.launch(svc, app)
                return screenOut("Opened ${app.label}.")
            }

            "open_url" -> {
                if (!Actions.view(svc, a.optString("url"))) return Out("Nothing can open that URL.")
                return screenOut("Opened.")
            }

            "web_search" -> {
                Actions.search(svc, a.optString("query"))
                return screenOut("Search opened.")
            }

            "maps_directions" -> {
                val ok = Actions.directions(svc, a.optString("destination"), a.optString("origin").ifBlank { null },
                    a.optString("mode", "driving"), a.optBoolean("navigate"))
                if (!ok) return Out("Couldn't open Maps.")
                svc.waitIdle(quietMs = 600, maxMs = 6000) // routes take a moment to compute
                return screenOut("Maps opened. Read route durations/ETA below.")
            }

            "set_alarm" -> {
                val ok = Actions.alarm(svc, a.optInt("hour"), a.optInt("minute"), a.optString("label", "Dive"))
                return Out(if (ok) "Alarm set." else "Couldn't set alarm.")
            }

            "set_timer" -> {
                val ok = Actions.timer(svc, a.optInt("seconds"), a.optString("label", "Dive"))
                return Out(if (ok) "Timer started." else "Couldn't start timer.")
            }

            "add_reminder" -> {
                val start = try { Actions.parseTime(a.optString("start")) } catch (_: Exception) {
                    return Out("Bad start time. Use local ISO like 2026-12-21T07:30.")
                }
                val r = Actions.reminder(
                    svc, a.optString("title"), start, a.optInt("duration_min", 30).coerceAtLeast(1),
                    a.optInt("alert_min_before", 0).coerceAtLeast(0), a.optString("notes")
                )
                return Out(r)
            }

            "wait" -> {
                delay(a.optLong("ms", 800).coerceIn(100, 5000))
                return screenOut("Waited.")
            }

            "ask_user" -> {
                val q = a.optString("question")
                val d = CompletableDeferred<String>()
                pendingAnswer = d
                status("❓ $q")
                svc.voice.say(q)
                if (!svc.voice.listening) svc.overlay.openInput()
                val ans = withTimeoutOrNull(90_000) { d.await() }
                pendingAnswer = null
                return Out(ans?.let { "User answered: $it" } ?: "No answer. Stop and summarise.")
            }

            "done" -> return Out("ok", final = a.optString("summary").ifBlank { "Done." })
        }
        return Out("Unknown tool ${c.name}")
    }
}
