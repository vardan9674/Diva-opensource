package com.vardan.dive

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Home screen: live setup checklist, AI keys, behaviour, protected apps, quick try. */
class MainActivity : Activity() {

    // ---------- palette ----------
    private val BG = Color.rgb(14, 15, 19)
    private val CARD = Color.rgb(24, 26, 32)
    private val FIELD = Color.rgb(32, 35, 43)
    private val TEXT = Color.rgb(242, 243, 245)
    private val SUB = Color.rgb(154, 160, 170)
    private val ACCENT = Color.rgb(124, 156, 255)
    private val OK = Color.rgb(61, 220, 132)
    private val WARN = Color.rgb(255, 184, 77)
    private val BAD = Color.rgb(255, 107, 107)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var heroTitle: TextView
    private lateinit var heroSub: TextView
    private lateinit var heroBtn: TextView
    private lateinit var progress: ProgressBar
    private lateinit var steps: LinearLayout
    private lateinit var keyStatus: TextView
    private var keyOk: Boolean? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------- setup steps ----------
    private class Step(
        val title: String,
        val why: String,
        val required: Boolean,
        val done: () -> Boolean,
        val actionLabel: String,
        val action: () -> Unit,
    )

    private val stepList: List<Step> by lazy {
        listOf(
            Step("Accessibility access", "Lets Dive see the screen and tap for you.", true,
                { a11yOn() }, "Turn on") { openA11y() },
            Step("Microphone", "So you can just talk to it.", true,
                { granted(Manifest.permission.RECORD_AUDIO) }, "Allow") { askPerm(Manifest.permission.RECORD_AUDIO) },
            Step("AI key", "Your Claude or Gemini key powers the agent.", true,
                { activeKey().isNotBlank() && keyOk != false }, "Add key") { scrollToAi() },
            Step("Run in background", "Stops Samsung from putting Dive to sleep.", true,
                { batteryOk() }, "Allow") { askBattery() },
            Step("Calendar", "To create reminders like ‘leave at 7:30’.", false,
                { granted(Manifest.permission.WRITE_CALENDAR) && granted(Manifest.permission.READ_CALENDAR) }, "Allow") {
                askPerm(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
            },
            Step("Speech recognition", "Needs Google or Samsung voice input installed.", false,
                { SpeechRecognizer.isRecognitionAvailable(this) }, "Fix") {
                open(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.tts")))
            },
        )
    }

    private lateinit var scroll: ScrollView
    private lateinit var aiCard: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        val crash = CrashLog.read(this)
        if (crash != null) showCrash(crash) else buildUi()
    }

    private fun buildUi() {
        window.statusBarColor = BG
        window.navigationBarColor = BG

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(48))
        }

        // ---------- hero ----------
        col.addView(text("Dive", 34f, TEXT, bold = true))
        col.addView(text("Talk to your phone. It taps, types and plans for you.", 14f, SUB).padTop(2))

        val hero = card()
        heroTitle = text("", 20f, TEXT, bold = true)
        heroSub = text("", 14f, SUB).padTop(4)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(FIELD)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply { topMargin = dp(14) }
        }
        heroBtn = pill("Fix next step", ACCENT, Color.BLACK) { fixNext() }.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(16)
        }
        hero.addView(heroTitle); hero.addView(heroSub); hero.addView(progress); hero.addView(heroBtn)
        col.addView(hero)

        // ---------- checklist ----------
        col.addView(section("Setup"))
        val stepsCard = card(pad = 4)
        steps = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        stepsCard.addView(steps)
        col.addView(stepsCard)
        col.addView(text("Toggle greyed out in Accessibility? Tap below, then ⋮ (top right) → Allow restricted settings.", 12f, SUB).padTop(8).padX(4))
        col.addView(link("Open App info") {
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        })

        // ---------- AI ----------
        col.addView(section("AI"))
        val ai = card(); aiCard = ai
        ai.addView(segmented(listOf("Claude", "Gemini"), if (Prefs.provider == "gemini") 1 else 0) { i ->
            Prefs.provider = if (i == 1) "gemini" else "claude"
            keyOk = null; refresh()
        })
        ai.addView(label("Claude API key"))
        ai.addView(secretField("sk-ant-…", Prefs.claudeKey) { Prefs.claudeKey = it; keyOk = null; refresh() })
        ai.addView(label("Claude model"))
        ai.addView(field("claude-sonnet-5-5", Prefs.claudeModel) { Prefs.claudeModel = it.ifBlank { "claude-sonnet-5-5" } })
        ai.addView(text("Faster: claude-haiku-5-5", 12f, SUB).padTop(4))
        ai.addView(label("Gemini API key"))
        ai.addView(secretField("AIza…", Prefs.geminiKey) { Prefs.geminiKey = it; keyOk = null; refresh() })
        ai.addView(label("Gemini model"))
        ai.addView(field("gemini-3.8-flash", Prefs.geminiModel) { Prefs.geminiModel = it.ifBlank { "gemini-3.8-flash" } })
        ai.addView(text("Cheapest: gemini-3.5-flash-lite", 12f, SUB).padTop(4))
        val testRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) }
        }
        keyStatus = text("", 13f, SUB).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        testRow.addView(keyStatus)
        testRow.addView(pill("Test key", FIELD, TEXT) { testKey() })
        ai.addView(testRow)
        col.addView(ai)

        // ---------- behaviour ----------
        col.addView(section("Behaviour"))
        val beh = card(pad = 4)
        beh.addView(toggle("Speak replies", "Reads answers out loud", Prefs.speak) { Prefs.speak = it })
        beh.addView(divider())
        beh.addView(toggle("Listen on start", "Mic turns on when Dive starts", Prefs.autoListen) { Prefs.autoListen = it })
        col.addView(beh)

        // ---------- protected ----------
        col.addView(section("Protected apps"))
        val prot = card()
        prot.addView(text("Dive never acts in apps matching these words. Everywhere else it asks before send, pay, delete or post.", 13f, SUB))
        prot.addView(field("keywords", Prefs.blocklist, multi = true) { Prefs.blocklist = it.ifBlank { Prefs.DEFAULT_BLOCKLIST } }.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(10)
        })
        prot.addView(link("Reset to defaults") { Prefs.blocklist = Prefs.DEFAULT_BLOCKLIST; recreate() })
        col.addView(prot)

        // ---------- try ----------
        col.addView(section("Try it"))
        val tryCard = card()
        tryCard.addView(text("Tap 🎤 on the floating bar and talk, or type here. Say “stop” any time.", 13f, SUB))
        val input = field("What should Dive do?", "", multi = true) {}.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(10)
        }
        tryCard.addView(input)
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            "Plan a drive from Denver to Dallas tomorrow and remind me when to leave",
            "Turn on dark mode",
            "Open YouTube and search lo-fi music",
            "Set a timer for 10 minutes",
        ).forEach { ex -> chips.addView(chip(ex) { input.setText(ex); input.setSelection(ex.length) }) }
        tryCard.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(chips)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        })
        tryCard.addView(pill("Run", ACCENT, Color.BLACK) {
            val cmd = input.text.toString().trim()
            val svc = AgentService.instance
            when {
                cmd.isEmpty() -> toast("Type a command first")
                svc == null -> { toast("Turn on Accessibility access first"); openA11y() }
                else -> { svc.submit(cmd); moveTaskToBack(true) }
            }
        }.apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(14) })
        col.addView(tryCard)

        scroll = ScrollView(this).apply { setBackgroundColor(BG); addView(col) }
        // Android 15+ draws edge-to-edge: keep content clear of the status and nav bars.
        scroll.setOnApplyWindowInsetsListener { _, insets ->
            val b = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.ime())
            col.setPadding(dp(16), b.top + dp(20), dp(16), b.bottom + dp(48))
            insets
        }
        setContentView(scroll)
    }

    override fun onResume() { super.onResume(); if (::steps.isInitialized) refresh() }

    /** Shown once after a crash. Kept simple so it still opens if the normal screen is what crashed. */
    private fun showCrash(report: String) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(56), dp(16), dp(56)) }
        col.addView(text("Dive crashed last time", 22f, TEXT, bold = true))
        col.addView(text("Copy this report and share it to get it fixed. It stays on your phone until you do.", 14f, SUB).padTop(6))
        col.addView(pill("Copy report", ACCENT, Color.BLACK) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Dive crash", report))
            toast("Copied")
        }.apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(16) })
        col.addView(pill("Open Dive", FIELD, TEXT) { CrashLog.clear(this); buildUi(); refresh() }
            .apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(10) })
        col.addView(text(report, 11f, SUB).apply { setPadding(0, dp(16), 0, 0); setTextIsSelectable(true) })
        setContentView(ScrollView(this).apply { setBackgroundColor(BG); addView(col) })
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        refresh()
    }

    // ---------- state ----------

    private fun refresh() {
        steps.removeAllViews()
        stepList.forEachIndexed { i, s ->
            if (i > 0) steps.addView(divider())
            steps.addView(stepRow(s))
        }
        val required = stepList.filter { it.required }
        val doneCount = required.count { it.done() }
        val allOptional = stepList.all { it.done() }
        progress.progress = doneCount * 100 / required.size
        if (doneCount == required.size) {
            heroTitle.text = if (allOptional) "✅ All set" else "✅ Ready to go"
            heroSub.text = if (AgentService.instance != null) "Look for the floating bar. Tap 🎤 and talk." else "Turning on…"
            heroBtn.text = "Open floating bar"
            heroBtn.background = round(OK, 24)
        } else {
            val left = required.size - doneCount
            heroTitle.text = "$left step${if (left == 1) "" else "s"} left"
            heroSub.text = "Next: " + (required.first { !it.done() }.title)
            heroBtn.text = "Fix next step"
            heroBtn.background = round(ACCENT, 24)
        }
        keyStatus.text = when {
            activeKey().isBlank() -> "No ${providerName()} key yet"
            keyOk == true -> "✓ ${providerName()} key works"
            keyOk == false -> "✗ ${providerName()} key failed"
            else -> "${providerName()} key saved · not tested"
        }
        keyStatus.setTextColor(when (keyOk) { true -> OK; false -> BAD; else -> SUB })
    }

    private fun fixNext() {
        val next = stepList.firstOrNull { it.required && !it.done() }
        if (next != null) { next.action(); return }
        AgentService.instance?.overlay?.show()
        moveTaskToBack(true)
    }

    private fun providerName() = if (Prefs.provider == "gemini") "Gemini" else "Claude"
    private fun activeKey() = if (Prefs.provider == "gemini") Prefs.geminiKey else Prefs.claudeKey

    private fun a11yOn(): Boolean {
        if (AgentService.instance != null) return true
        val list = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val cn = ComponentName(this, AgentService::class.java)
        return list.split(':').any {
            it.equals(cn.flattenToString(), true) || it.equals(cn.flattenToShortString(), true)
        }
    }

    private fun openA11y() {
        // Try the service's own page first (Android 13+), then the general list.
        val direct = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
            .putExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName(this, AgentService::class.java).flattenToString())
        if (!open(direct, quiet = true)) open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        toast("Installed apps → Dive → On")
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun askPerm(vararg ps: String) {
        val sp = getSharedPreferences("dive", MODE_PRIVATE)
        val askedBefore = ps.all { sp.getBoolean("asked_$it", false) }
        val blocked = askedBefore && ps.any { !granted(it) && !shouldShowRequestPermissionRationale(it) }
        if (blocked) {
            // Android won't show the dialog again: send the user to App info → Permissions.
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            toast("Permissions → allow it there")
            return
        }
        ps.forEach { sp.edit().putBoolean("asked_$it", true).apply() }
        requestPermissions(ps.toList().toTypedArray(), 7)
    }

    private fun batteryOk() = (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

    private fun askBattery() {
        val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        if (!open(i, quiet = true)) open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    private fun scrollToAi() = scroll.post { scroll.smoothScrollTo(0, aiCard.top - dp(40)) }

    private fun open(i: Intent, quiet: Boolean = false): Boolean = try {
        startActivity(i); true
    } catch (_: Exception) {
        if (!quiet) toast("Couldn't open that screen"); false
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    /** One tiny real request to prove the key + model work. */
    private fun testKey() {
        val key = activeKey()
        if (key.isBlank()) { toast("Add a ${providerName()} key first"); return }
        keyStatus.text = "Testing…"; keyStatus.setTextColor(SUB)
        scope.launch {
            keyOk = try {
                if (Prefs.provider == "gemini") {
                    Http.post(
                        "https://generativelanguage.googleapis.com/v1beta/models/${Prefs.geminiModel}:generateContent",
                        mapOf("x-goog-api-key" to key),
                        JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", "Say ok")))))
                    )
                } else {
                    Http.post(
                        "https://api.anthropic.com/v1/messages",
                        mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01"),
                        JSONObject().put("model", Prefs.claudeModel).put("max_tokens", 5)
                            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Say ok")))
                    )
                }
                true
            } catch (e: Exception) {
                toast((e as? HttpError)?.let {
                    when (it.code) { 401, 403 -> "Key rejected"; 404 -> "Model name not found"; else -> it.message } } ?: "Network error")
                false
            }
            refresh()
        }
    }

    // ---------- view helpers ----------

    private fun round(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun TextView.padTop(v: Int) = apply { setPadding(paddingLeft, dp(v), paddingRight, paddingBottom) }
    private fun TextView.padX(v: Int) = apply { setPadding(dp(v), paddingTop, dp(v), paddingBottom) }

    private fun section(t: String) = text(t.uppercase(), 12f, SUB, bold = true).apply {
        letterSpacing = 0.08f; setPadding(dp(4), dp(26), 0, dp(8))
    }

    private fun label(t: String) = text(t, 13f, SUB).apply { setPadding(0, dp(14), 0, dp(6)) }

    private fun card(pad: Int = 18) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = round(CARD, 20)
        setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(Color.argb(30, 255, 255, 255))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(14); marginEnd = dp(14) }
    }

    private fun pill(t: String, bg: Int, fg: Int, onClick: () -> Unit) = TextView(this).apply {
        text = t; textSize = 15f; setTextColor(fg); gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = round(bg, 24)
        setPadding(dp(20), dp(12), dp(20), dp(12))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setOnClickListener { onClick() }
    }

    private fun link(t: String, onClick: () -> Unit) = text(t, 14f, ACCENT).apply {
        setPadding(dp(4), dp(10), dp(4), dp(4)); setOnClickListener { onClick() }
    }

    private fun chip(t: String, onClick: () -> Unit) = TextView(this).apply {
        text = t; textSize = 13f; setTextColor(TEXT); maxWidth = dp(240); maxLines = 2
        background = round(FIELD, 16)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) }
        setOnClickListener { onClick() }
    }

    private fun field(hint: String, value: String, multi: Boolean = false, onChange: (String) -> Unit) = EditText(this).apply {
        this.hint = hint; setText(value); textSize = 15f
        setTextColor(TEXT); setHintTextColor(Color.argb(110, 255, 255, 255))
        background = round(FIELD, 14)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        inputType = if (multi) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        if (multi) { minLines = 2; maxLines = 6 } else isSingleLine = true
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            // Changing inputType also fires this, even while the screen is still being built: only report real edits.
            private var last = value.trim()
            override fun afterTextChanged(s: Editable?) {
                val now = s?.toString()?.trim().orEmpty()
                if (now != last) { last = now; onChange(now) }
            }
        })
    }

    private fun secretField(hint: String, value: String, onChange: (String) -> Unit): View {
        val f = field(hint, value, onChange = onChange).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setPadding(dp(14), dp(12), dp(48), dp(12))
        }
        val eye = TextView(this).apply {
            text = "👁"; textSize = 16f; gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            var shown = false
            setOnClickListener {
                shown = !shown
                f.inputType = InputType.TYPE_CLASS_TEXT or
                    if (shown) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
                f.setSelection(f.text.length)
                alpha = if (shown) 1f else 0.6f
            }
            alpha = 0.6f
        }
        return FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(f, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(eye, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END or Gravity.CENTER_VERTICAL))
        }
    }

    private fun segmented(options: List<String>, selected: Int, onPick: (Int) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = round(FIELD, 14)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val views = mutableListOf<TextView>()
        fun paint(sel: Int) = views.forEachIndexed { i, v ->
            v.background = if (i == sel) round(ACCENT, 11) else null
            v.setTextColor(if (i == sel) Color.BLACK else TEXT)
        }
        options.forEachIndexed { i, o ->
            val v = TextView(this).apply {
                text = o; textSize = 15f; gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(0, dp(10), 0, dp(10))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { paint(i); onPick(i) }
            }
            views += v; row.addView(v)
        }
        paint(selected)
        return row
    }

    private fun toggle(title: String, sub: String, on: Boolean, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(text(title, 16f, TEXT)); addView(text(sub, 13f, SUB).padTop(2))
        }
        val sw = Switch(this).apply {
            isChecked = on
            thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Color.WHITE, SUB))
            trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(ACCENT, FIELD))
            setOnCheckedChangeListener { _, c -> onChange(c) }
        }
        row.addView(texts); row.addView(sw)
        row.setOnClickListener { sw.toggle() }
        return row
    }

    private fun stepRow(s: Step): View {
        val ok = s.done()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val icon = TextView(this).apply {
            text = if (ok) "✓" else if (s.required) "!" else "•"
            textSize = 15f; gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (ok) Color.BLACK else if (s.required) Color.BLACK else TEXT)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (ok) OK else if (s.required) WARN else FIELD)
            }
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(14) }
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(text(s.title + if (s.required) "" else "  · optional", 15f, TEXT))
            addView(text(s.why, 12f, SUB).padTop(2))
        }
        row.addView(icon); row.addView(texts)
        if (!ok) {
            row.addView(TextView(this).apply {
                text = s.actionLabel; textSize = 13f; setTextColor(ACCENT)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                background = round(Color.TRANSPARENT, 16, ACCENT)
                setPadding(dp(14), dp(7), dp(14), dp(7))
                setOnClickListener { s.action() }
            })
            row.setOnClickListener { s.action() }
        }
        return row
    }
}
