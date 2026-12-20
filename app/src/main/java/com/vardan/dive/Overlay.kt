package com.vardan.dive

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Floating pill: live status, mic, keyboard fallback, stop, and Allow/Deny for risky steps.
 * All methods are safe to call from any thread.
 */
class Overlay(private val svc: AgentService) {
    private companion object {
        val IDLE = Color.rgb(120, 126, 138)
        val THINK = Color.rgb(124, 156, 255)
        val DONE = Color.rgb(61, 220, 132)
        val ALERT = Color.rgb(255, 107, 107)
        val LISTEN = Color.rgb(255, 82, 82)
        val ASK = Color.rgb(255, 184, 77)
    }

    private val main = Handler(Looper.getMainLooper())
    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: LinearLayout? = null
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var status: TextView
    private lateinit var dot: View
    private lateinit var mic: TextView
    private lateinit var inputRow: LinearLayout
    private lateinit var input: EditText
    private lateinit var confirmRow: LinearLayout
    private lateinit var confirmText: TextView
    private var onConfirm: ((Boolean) -> Unit)? = null

    private fun ui(f: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) f() else main.post(f) }
    private fun dp(v: Int) = (v * svc.resources.displayMetrics.density).toInt()

    private fun btn(label: String, onClick: () -> Unit) = TextView(svc).apply {
        text = label; textSize = 18f; setTextColor(Color.WHITE)
        setPadding(dp(11), dp(8), dp(11), dp(8))
        setOnClickListener { onClick() }
    }

    fun show() = ui {
        if (root != null) { root?.visibility = View.VISIBLE; return@ui }
        val bg = GradientDrawable().apply {
            setColor(Color.argb(240, 18, 20, 26)); cornerRadius = dp(26).toFloat()
            setStroke(dp(1), Color.argb(40, 255, 255, 255))
        }
        dot = View(svc).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(IDLE) }
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginStart = dp(12) }
        }

        status = TextView(svc).apply {
            text = "Dive ready"; setTextColor(Color.WHITE); textSize = 14f
            maxLines = 3; ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(10), dp(6), dp(4), dp(6))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        mic = btn("🎤") { svc.toggleListen() }
        val kb = btn("⌨") { toggleInput() }
        val stop = btn("■") { svc.agent.cancel() }
        val hide = btn("–") { collapse() }

        val top = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(dot); addView(status); addView(mic); addView(kb); addView(stop); addView(hide)
        }
        attachDrag(status)

        input = EditText(svc).apply {
            hint = "Type a command…"; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            background = GradientDrawable().apply { setColor(Color.argb(255, 32, 35, 43)); cornerRadius = dp(14).toFloat() }
            setPadding(dp(12), dp(10), dp(12), dp(10))
            imeOptions = EditorInfo.IME_ACTION_SEND; isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, id, ev ->
                if (id == EditorInfo.IME_ACTION_SEND || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { sendTyped(); true } else false
            }
        }
        inputRow = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL; visibility = View.GONE
            setPadding(dp(8), 0, dp(4), dp(4))
            addView(input); addView(btn("➤") { sendTyped() })
        }

        confirmText = TextView(svc).apply {
            setTextColor(Color.rgb(255, 214, 102)); textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(12), dp(4), dp(4), dp(4))
        }
        confirmRow = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL; visibility = View.GONE; gravity = Gravity.CENTER_VERTICAL
            addView(confirmText)
            addView(btn("Allow") { answerConfirm(true) })
            addView(btn("Deny") { answerConfirm(false) })
        }

        val r = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL; background = bg
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(top); addView(inputRow); addView(confirmRow)
        }
        params = WindowManager.LayoutParams(
            (svc.resources.displayMetrics.widthPixels * 0.94f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = dp(48) }
        // The service can be switched off just before a late status or question arrives.
        try { wm.addView(r, params); root = r } catch (_: WindowManager.BadTokenException) {}
    }

    fun hide() = ui { root?.let { try { wm.removeView(it) } catch (_: Exception) {} }; root = null }

    /** Minimise to just the status line + buttons (tap status to expand). */
    private fun collapse() {
        inputRow.visibility = View.GONE
        setFocusable(false)
        status.text = "Dive (tap ⌨ or 🎤)"
    }

    fun status(t: String) = ui {
        if (root == null) return@ui
        status.text = t
        val c = when {
            t.startsWith("💭") || t.startsWith("▶") -> THINK
            t.startsWith("✓") -> DONE
            t.startsWith("⚠") || t.startsWith("🔒") -> ALERT
            t.startsWith("🗣") || t.startsWith("Listening") -> LISTEN
            t.startsWith("❓") -> ASK
            else -> IDLE
        }
        (dot.background as GradientDrawable).setColor(c)
    }
    fun setMic(on: Boolean) = ui { if (root != null) mic.text = if (on) "🔴" else "🎤" }

    fun setHidden(h: Boolean) = ui { root?.visibility = if (h) View.INVISIBLE else View.VISIBLE }

    fun passThrough(on: Boolean) = ui {
        val r = root ?: return@ui
        params.flags = if (on) params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        else params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        try { wm.updateViewLayout(r, params) } catch (_: Exception) {}
    }

    /** Shows "Allow / Deny". onAnswer runs once. */
    fun confirm(question: String, onAnswer: (Boolean) -> Unit) = ui {
        show()
        onConfirm = onAnswer
        confirmText.text = question
        confirmRow.visibility = View.VISIBLE
    }

    fun clearConfirm() = ui { onConfirm = null; if (root != null) confirmRow.visibility = View.GONE }

    private fun answerConfirm(yes: Boolean) {
        val cb = onConfirm; onConfirm = null
        confirmRow.visibility = View.GONE
        cb?.invoke(yes)
    }

    /** Opens the text box (used when voice didn't catch it, or ask_user). */
    fun openInput(prefill: String = "") = ui {
        show()
        inputRow.visibility = View.VISIBLE
        if (prefill.isNotEmpty()) { input.setText(prefill); input.setSelection(prefill.length) }
        setFocusable(true)
        input.requestFocus()
        main.postDelayed({
            (svc.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }, 120)
    }

    private fun toggleInput() {
        if (inputRow.visibility == View.VISIBLE) {
            inputRow.visibility = View.GONE; setFocusable(false)
        } else openInput()
    }

    private fun sendTyped() {
        val t = input.text.toString().trim()
        if (t.isEmpty()) return
        input.setText("")
        (svc.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        inputRow.visibility = View.GONE
        setFocusable(false)
        svc.submit(t)
    }

    private fun setFocusable(f: Boolean) {
        val r = root ?: return
        params.flags = if (f) params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        else params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        try { wm.updateViewLayout(r, params) } catch (_: Exception) {}
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDrag(v: View) {
        var startY = 0; var downY = 0f; var moved = false
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { startY = params.y; downY = e.rawY; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (e.rawY - downY).toInt()
                    if (kotlin.math.abs(dy) > dp(6)) moved = true
                    params.y = (startY + dy).coerceAtLeast(0)
                    root?.let { try { wm.updateViewLayout(it, params) } catch (_: Exception) {} }
                    true
                }
                MotionEvent.ACTION_UP -> { if (!moved) toggleInput(); true }
                else -> false
            }
        }
    }
}
