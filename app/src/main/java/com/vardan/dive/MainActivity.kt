package com.vardan.dive

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Setup screen: permissions, API keys, models, protected apps, quick test. */
class MainActivity : Activity() {
    private lateinit var a11yStatus: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(40))
        }
        fun h(t: String) = col.addView(TextView(this).apply { text = t; textSize = 18f; setPadding(0, dp(18), 0, dp(6)) })
        fun note(t: String) = col.addView(TextView(this).apply { text = t; textSize = 13f; alpha = 0.75f })
        fun button(t: String, f: () -> Unit) = col.addView(Button(this).apply { text = t; isAllCaps = false; setOnClickListener { f() } })
        fun field(hint: String, value: String, secret: Boolean = false, multi: Boolean = false) = EditText(this).apply {
            this.hint = hint; setText(value)
            inputType = when {
                secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                multi -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                else -> InputType.TYPE_CLASS_TEXT
            }
            if (multi) minLines = 3
            col.addView(this)
        }

        col.addView(TextView(this).apply { text = "Dive"; textSize = 30f })
        note("Talk to your phone. It taps, types and plans for you.")

        h("1 · Turn it on")
        a11yStatus = TextView(this).apply { textSize = 14f }
        col.addView(a11yStatus)
        button("Open Accessibility settings → Installed apps → Dive") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        note("Greyed out? Sideloaded apps are restricted: open App info below → ⋮ (top right) → Allow restricted settings, then try again.")
        button("Open App info") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        button("Grant microphone + calendar") {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), 1)
        }

        h("2 · AI provider")
        val group = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rc = RadioButton(this).apply { text = "Claude"; id = View.generateViewId() }
        val rg = RadioButton(this).apply { text = "Gemini"; id = View.generateViewId() }
        group.addView(rc); group.addView(rg)
        group.check(if (Prefs.provider == "gemini") rg.id else rc.id)
        col.addView(group)

        val ck = field("Claude API key (sk-ant-…)", Prefs.claudeKey, secret = true)
        val cm = field("Claude model", Prefs.claudeModel)
        note("Fastest: claude-haiku-5-5 · Smarter: claude-sonnet-5-5")
        val gk = field("Gemini API key", Prefs.geminiKey, secret = true)
        val gm = field("Gemini model", Prefs.geminiModel)
        note("Fast: gemini-3.8-flash · Fastest/cheapest: gemini-3.5-flash-lite")

        h("3 · Behaviour")
        val speak = CheckBox(this).apply { text = "Speak replies out loud"; isChecked = Prefs.speak }
        val auto = CheckBox(this).apply { text = "Start listening when Dive turns on"; isChecked = Prefs.autoListen }
        col.addView(speak); col.addView(auto)

        h("4 · Protected apps")
        note("Dive never acts in apps whose name or package contains any of these words (comma-separated). It asks before any send / pay / delete / post tap everywhere else.")
        val block = field("keywords", Prefs.blocklist, multi = true)

        fun save() {
            Prefs.provider = if (group.checkedRadioButtonId == rg.id) "gemini" else "claude"
            Prefs.claudeKey = ck.text.toString()
            Prefs.claudeModel = cm.text.toString().ifBlank { "claude-sonnet-5-5" }
            Prefs.geminiKey = gk.text.toString()
            Prefs.geminiModel = gm.text.toString().ifBlank { "gemini-3.8-flash" }
            Prefs.speak = speak.isChecked
            Prefs.autoListen = auto.isChecked
            Prefs.blocklist = block.text.toString().ifBlank { Prefs.DEFAULT_BLOCKLIST }
        }
        button("Save") { save(); Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show() }

        h("5 · Try it")
        note("Tap 🎤 on the floating bar (or the accessibility button) and talk. Say “stop” any time.")
        val test = field("e.g. plan a drive from Denver to Dallas and remind me when to leave", "")
        button("Run") {
            save()
            val svc = AgentService.instance
            if (svc == null) Toast.makeText(this, "Turn on Dive in Accessibility first", Toast.LENGTH_LONG).show()
            else { svc.submit(test.text.toString()); moveTaskToBack(true) }
        }

        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onResume() {
        super.onResume()
        a11yStatus.text = if (AgentService.instance != null) "✅ Dive is on — look for the floating bar." else "⛔ Dive is off."
    }
}
