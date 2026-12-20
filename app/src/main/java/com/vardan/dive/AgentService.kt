package com.vardan.dive

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

class Shot(val b64: String, val scale: Float, val w: Int, val h: Int)

/** The phone's hands and eyes: reads the screen, taps, types, swipes. Hosts the overlay, voice and agent. */
class AgentService : AccessibilityService() {

    companion object {
        @Volatile var instance: AgentService? = null
    }

    lateinit var overlay: Overlay
    lateinit var voice: Voice
    lateinit var agent: Agent

    @Volatile var lastEventAt = 0L
    @Volatile var lastShotScale = 1f

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Prefs.init(this)
        overlay = Overlay(this)
        voice = Voice(this)
        agent = Agent(this)
        overlay.show()
        try {
            accessibilityButtonController.registerAccessibilityButtonCallback(
                object : AccessibilityButtonController.AccessibilityButtonCallback() {
                    override fun onClicked(controller: AccessibilityButtonController) {
                        overlay.show(); toggleListen()
                    }
                })
        } catch (_: Exception) {}
        if (Prefs.autoListen) voice.start()
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.packageName?.toString() == packageName) return
        lastEventAt = SystemClock.uptimeMillis()
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val p = e.packageName?.toString() ?: return
            if (::agent.isInitialized) agent.onForeground(p)
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        if (::agent.isInitialized) agent.cancel(silent = true)
        if (::voice.isInitialized) voice.shutdown()
        if (::overlay.isInitialized) overlay.hide()
        super.onDestroy()
    }

    fun toggleListen() { if (voice.listening) voice.stop() else voice.start() }

    fun submit(text: String) = agent.handleUser(text)

    // ---------- waiting ----------

    /** Returns once the UI stops changing (or after maxMs). Faster than fixed sleeps. */
    suspend fun waitIdle(quietMs: Long = 250, maxMs: Long = 2500) {
        val start = SystemClock.uptimeMillis()
        delay(120)
        while (SystemClock.uptimeMillis() - start < maxMs) {
            if (SystemClock.uptimeMillis() - lastEventAt >= quietMs) return
            delay(40)
        }
    }

    // ---------- actions ----------

    suspend fun click(n: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = n
        var hops = 0
        while (cur != null && hops < 6) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent; hops++
        }
        val r = Rect(); n.getBoundsInScreen(r)
        return tapAt(r.exactCenterX(), r.exactCenterY())
    }

    suspend fun longPress(n: AccessibilityNodeInfo): Boolean {
        if (n.isLongClickable && n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return true
        val r = Rect(); n.getBoundsInScreen(r)
        return gesture(Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }, 700)
    }

    fun setText(n: AccessibilityNodeInfo, text: String): Boolean {
        var target = n
        if (!target.isEditable) findEditable(n)?.let { target = it }
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findEditable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (n.isEditable) return n
        for (i in 0 until n.childCount) n.getChild(i)?.let { c -> findEditable(c)?.let { return it } }
        return null
    }

    /** Presses the keyboard's action key (search / go / send) on the focused field. */
    fun imeEnter(n: AccessibilityNodeInfo? = null): Boolean {
        val target = n ?: findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        return target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    suspend fun tapAt(x: Float, y: Float) = gesture(Path().apply { moveTo(x, y) }, 60)

    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long = 300) =
        gesture(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, ms)

    suspend fun scrollScreen(dir: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat(); val h = dm.heightPixels.toFloat()
        val cx = w / 2; val cy = h / 2
        return when (dir) {
            "down" -> swipe(cx, h * 0.72f, cx, h * 0.28f)
            "up" -> swipe(cx, h * 0.28f, cx, h * 0.72f)
            "left" -> swipe(w * 0.2f, cy, w * 0.8f, cy)
            else -> swipe(w * 0.8f, cy, w * 0.2f, cy)
        }
    }

    private suspend fun gesture(path: Path, ms: Long): Boolean {
        withContext(Dispatchers.Main) { overlay.passThrough(true) } // let the gesture reach the app under the overlay
        try {
            return suspendCancellableCoroutine { cont ->
                val g = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0, ms))
                    .build()
                val ok = dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(d: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                    override fun onCancelled(d: GestureDescription?) { if (cont.isActive) cont.resume(false) }
                }, null)
                if (!ok && cont.isActive) cont.resume(false)
            }
        } finally {
            withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) { overlay.passThrough(false) }
        }
    }

    /** Screenshot scaled to ≤720px wide, JPEG. Used only when the tree can't describe the screen (maps, games, images). */
    suspend fun screenshot(): Shot? {
        withContext(Dispatchers.Main) { overlay.setHidden(true) }
        val shot = try {
        delay(80)
        suspendCancellableCoroutine<Shot?> { cont ->
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(r: AccessibilityService.ScreenshotResult) {
                    try {
                        val hb = r.hardwareBuffer
                        val hw = Bitmap.wrapHardwareBuffer(hb, r.colorSpace)
                        val bmp = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hb.close()
                        if (bmp == null) { if (cont.isActive) cont.resume(null); return }
                        val scale = minOf(1f, 720f / bmp.width)
                        val s = Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
                        val bos = ByteArrayOutputStream()
                        s.compress(Bitmap.CompressFormat.JPEG, 70, bos)
                        if (cont.isActive) cont.resume(Shot(Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP), scale, s.width, s.height))
                    } catch (_: Exception) { if (cont.isActive) cont.resume(null) }
                }
                override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null) }
            })
        }
        } finally {
            withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) { overlay.setHidden(false) }
        }
        shot?.let { lastShotScale = it.scale }
        return shot
    }
}
