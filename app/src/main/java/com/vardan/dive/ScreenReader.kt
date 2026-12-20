package com.vardan.dive

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

class Snapshot(
    val text: String,
    val nodes: Map<Int, AccessibilityNodeInfo>,
    val pkg: String,
    val textCount: Int,
)

/**
 * Turns the accessibility tree into a short numbered list the model can act on.
 * This is the speed trick: text instead of screenshots for almost every step.
 */
object ScreenReader {
    const val MARKER = "=== SCREEN"
    private const val MAX_NODES = 220

    fun capture(svc: AccessibilityService): Snapshot {
        val own = svc.packageName
        val roots = mutableListOf<AccessibilityNodeInfo>()
        var pkg = ""

        // Interactive windows, top layer first; skip our own overlay and the keyboard.
        val wins = try { svc.windows.sortedByDescending { it.layer } } catch (_: Exception) { emptyList() }
        for (w in wins) {
            if (w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
                w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD ||
                w.type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER
            ) continue
            val r = w.root ?: continue
            val p = r.packageName?.toString() ?: ""
            if (p == own) continue
            if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION && pkg.isEmpty()) pkg = p
            roots += r
        }
        if (roots.isEmpty()) svc.rootInActiveWindow?.let {
            if (it.packageName?.toString() != own) { roots += it; pkg = it.packageName?.toString() ?: "" }
        }

        val sb = StringBuilder()
        val map = HashMap<Int, AccessibilityNodeInfo>()
        var id = 0
        var texts = 0
        val rect = Rect()

        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (id >= MAX_NODES || depth > 40) return
            if (!n.isVisibleToUser) return
            val txt = n.text?.toString()?.trim().orEmpty()
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            val hint = n.hintText?.toString()?.trim().orEmpty()
            val interesting = txt.isNotEmpty() || desc.isNotEmpty() || n.isClickable || n.isEditable ||
                n.isScrollable || n.isCheckable || n.isLongClickable
            if (interesting) {
                id++
                map[id] = n
                n.getBoundsInScreen(rect)
                val cls = n.className?.toString()?.substringAfterLast('.') ?: "View"
                val flags = buildString {
                    if (n.isClickable) append('c')
                    if (n.isLongClickable) append('l')
                    if (n.isEditable) append('e')
                    if (n.isScrollable) append('s')
                    if (n.isCheckable) append(if (n.isChecked) "☑" else "☐")
                    if (n.isSelected) append('*')
                    if (!n.isEnabled) append('-')
                }
                sb.append(id).append(": ").append(cls)
                if (txt.isNotEmpty()) { sb.append(" \"").append(txt.take(90)).append('"'); texts++ }
                if (desc.isNotEmpty() && desc != txt) { sb.append(" (").append(desc.take(70)).append(')'); texts++ }
                if (n.isEditable && hint.isNotEmpty() && hint != txt) sb.append(" hint:\"").append(hint.take(40)).append('"')
                n.viewIdResourceName?.substringAfterLast('/')?.let { if (txt.isEmpty() && desc.isEmpty()) sb.append(" #").append(it) }
                if (flags.isNotEmpty()) sb.append(" [").append(flags).append(']')
                sb.append(" @").append(rect.centerX()).append(',').append(rect.centerY()).append('\n')
            }
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                walk(c, depth + 1)
            }
        }
        roots.forEach { walk(it, 0) }

        val header = "$MARKER app=$pkg (flags: c=click l=longpress e=edit s=scroll ☑/☐=check *=selected -=disabled; @x,y=center px)\n"
        val body = if (sb.isEmpty()) "(no readable elements — call get_screen with screenshot=true)\n" else sb.toString()
        return Snapshot(header + body, map, pkg, texts)
    }

    /** Human label for a node: its text, description, or its children's text. */
    fun label(n: AccessibilityNodeInfo): String {
        val own = listOfNotNull(n.text, n.contentDescription).joinToString(" ").trim()
        if (own.isNotEmpty()) return own
        val sb = StringBuilder()
        fun kids(x: AccessibilityNodeInfo, d: Int) {
            if (d > 2 || sb.length > 80) return
            for (i in 0 until x.childCount) {
                val c = x.getChild(i) ?: continue
                listOfNotNull(c.text, c.contentDescription).forEach { sb.append(it).append(' ') }
                kids(c, d + 1)
            }
        }
        kids(n, 0)
        return sb.toString().trim()
    }
}
