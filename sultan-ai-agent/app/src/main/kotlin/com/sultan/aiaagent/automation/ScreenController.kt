package com.sultan.aiaagent.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.sultan.aiaagent.core.agent.MissingRequirement
import com.sultan.aiaagent.core.agent.ToolOutcome
import com.sultan.aiaagent.core.safety.ActionPolicy
import com.sultan.aiaagent.core.safety.Risk
import com.sultan.aiaagent.core.safety.RiskDecision
import com.sultan.aiaagent.core.safety.SensitiveText
import com.sultan.aiaagent.data.tr
import com.sultan.aiaagent.device.Access
import com.sultan.aiaagent.device.AppRegistry
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

/** One numbered element of the last screen the model saw. */
class Element(val id: Int, val node: AccessibilityNodeInfo, val label: String, val kind: String)

/** Turns the accessibility tree into text for the model and performs actions on it. */
class ScreenController(private val context: Context, private val apps: AppRegistry) {
    private var elements: Map<Int, Element> = emptyMap()
    private var elementsPackage = ""

    private val service get() = AgentAccessibilityService.instance
    val connected get() = service != null

    fun missing(): MissingRequirement? = if (connected) null else MissingRequirement(
        Access.ACCESSIBILITY.name,
        "The Accessibility permission is off, so the screen cannot be read or operated. The user can enable it in the app's Permission Center.",
    )

    /** The app window being used; the agent's own overlay and the keyboard are other window types. */
    private fun root(): AccessibilityNodeInfo? {
        val s = service ?: return null
        val windows = runCatching { s.windows }.getOrDefault(emptyList())
        val usable = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM && it.isFocused }
        val window = usable.firstOrNull { it.isFocused } ?: usable.firstOrNull { it.isActive } ?: usable.firstOrNull()
        return window?.root ?: s.rootInActiveWindow
    }

    fun currentPackage(): String = root()?.packageName?.toString().orEmpty()

    /** While one app replaces another there is briefly no window to identify; that is not a reason to refuse. */
    private suspend fun settledPackage(): String {
        val end = SystemClock.uptimeMillis() + 5_000
        while (true) {
            val pkg = currentPackage()
            if (pkg.isNotEmpty() || !connected || SystemClock.uptimeMillis() > end) return pkg
            delay(200)
        }
    }

    private suspend fun policy(check: (String) -> RiskDecision): RiskDecision {
        val pkg = settledPackage()
        if (pkg.isNotEmpty() && !apps.automationAllowed(pkg)) return RiskDecision.blocked("The user switched automation off for ${apps.label(pkg)}")
        return check(pkg)
    }

    suspend fun canRead() = policy(ActionPolicy::canRead)
    suspend fun canGesture() = policy(ActionPolicy::gesture)
    suspend fun canTapAt() = policy(ActionPolicy::tapCoordinates)
    suspend fun canSubmit() = policy(ActionPolicy::submit)

    private fun current(id: Int): Element? = elements[id]?.takeIf { it.node.refresh() && it.node.isVisibleToUser && currentPackage() == elementsPackage }

    suspend fun canTap(id: Int) = policy { pkg ->
        val e = current(id) ?: return@policy RiskDecision.SAFE // execution reports the stale id
        ActionPolicy.click(pkg, label(e.node), e.node.isPassword)
    }

    suspend fun canType(id: Int, text: String) = policy { pkg ->
        val e = current(id) ?: return@policy RiskDecision.SAFE
        val hint = listOf(e.label, e.node.viewIdResourceName?.substringAfterLast('/')?.replace('_', ' ')).joinToString(" ")
        ActionPolicy.typeText(pkg, hint, e.node.isPassword, text)
    }

    /** Names the button, app, screen title and text typed so far, so that the user sees what "Send" would send. */
    fun describeTap(id: Int, verb: String): String {
        val e = current(id) ?: return tr("Tap an element that is no longer on screen", "এমন কিছুতে চাপ দেওয়া যা আর স্ক্রিনে নেই")
        return "$verb “${label(e.node).ifBlank { tr("unnamed button", "নামহীন বাটন") }}” — ${place()}"
    }

    fun place(): String = buildString {
        append(apps.label(elementsPackage.ifEmpty { currentPackage() }))
        val shown = elements.values.toList()
        shown.firstOrNull { it.kind != "field" && it.label.isNotBlank() }?.let { append(" · ").append(it.label.take(80)) }
        shown.filter { it.kind == "field" && it.node.refresh() && !it.node.isPassword && !it.node.isShowingHintText }
            .mapNotNull { it.node.text?.toString()?.takeIf(String::isNotBlank) }
            .forEach { append("\n").append(tr("Typed text", "লেখা আছে")).append(": “").append(it.take(2000)).append("”") }
    }

    /** Text shown to the model. Secrets are removed and password fields are never read. */
    suspend fun read(): ToolOutcome {
        canRead().let { if (it.risk == Risk.BLOCKED) return ToolOutcome.fail("This screen cannot be read: ${it.reason}.") }
        val root = root() ?: return ToolOutcome.fail("The screen cannot be read right now.", retryable = true)
        val found = LinkedHashMap<Int, Element>()
        val lines = StringBuilder()
        val screen = Rect().also { root.getBoundsInScreen(it) }
        var nodes = 0

        fun visit(node: AccessibilityNodeInfo, depth: Int, covered: Boolean) {
            if (++nodes > MAX_NODES || depth > MAX_DEPTH || found.size >= MAX_ELEMENTS || !node.isVisibleToUser) return
            if (node.isEditable) node.refresh() // Android's cached copy can still hold the text from before typing
            val actionable = node.isClickable || node.isLongClickable || node.isEditable || node.isCheckable
            val own = ownText(node)
            val text = if (actionable) label(node) else own
            if ((actionable || node.isScrollable || !covered && text.isNotBlank())) {
                val kind = when {
                    node.isPassword -> "password field"
                    node.isEditable -> "field"
                    node.isCheckable -> if (node.isChecked) "switch ON" else "switch OFF"
                    node.isClickable -> "button"
                    node.isScrollable -> "scroll area"
                    else -> "text"
                }
                val id = found.size + 1
                found[id] = Element(id, node, text, if (kind == "password field") "field" else kind)
                lines.append('[').append(id).append("] ").append(kind)
                if (text.isNotBlank()) lines.append(" \"").append(SensitiveText.redact(text).replace('\n', ' ').take(400)).append('"')
                if (node.isEditable && !node.isPassword && !node.isShowingHintText && !node.text.isNullOrBlank() && node.text.toString() != text) {
                    lines.append(" value=\"").append(SensitiveText.redact(node.text.toString()).take(400)).append('"')
                }
                if (!node.isEnabled) lines.append(" (disabled)")
                if (node.isSelected) lines.append(" (selected)")
                lines.append('\n')
            }
            // A row's texts are already in its label; its inner buttons are still listed separately.
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, depth + 1, covered || actionable && text.isNotBlank()) }
        }
        visit(root, 0, false)
        elements = found
        elementsPackage = root.packageName?.toString().orEmpty()
        if (found.isEmpty()) return ToolOutcome.fail("This screen exposes no readable content (${apps.label(elementsPackage)}).", retryable = true)
        val more = if (nodes > MAX_NODES || found.size >= MAX_ELEMENTS) "(more elements were left out; scroll to see others)\n" else ""
        return ToolOutcome.ok("App: ${apps.label(elementsPackage)} ($elementsPackage), screen ${screen.width()}x${screen.height()}\n$lines$more")
    }

    /** Waits until the UI has been quiet for a moment, then reads it. */
    suspend fun readSettled(): ToolOutcome {
        val end = SystemClock.uptimeMillis() + 4_000
        delay(400)
        while (SystemClock.uptimeMillis() < end && SystemClock.uptimeMillis() - AgentAccessibilityService.lastChange < 350) delay(100)
        // A window that has just opened can be empty for a moment.
        while (true) {
            val r = read()
            if (r.ok || !r.retryable || SystemClock.uptimeMillis() > end) return r
            delay(250)
        }
    }

    suspend fun waitForApp(pkg: String, timeoutMs: Long = 6_000): Boolean {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) { if (currentPackage() == pkg) return true; delay(150) }
        return false
    }

    private fun signature() = elements.values.joinToString("|") { it.kind + it.label } + elementsPackage

    private suspend fun act(done: String, action: suspend () -> Boolean): ToolOutcome {
        val before = signature()
        if (!action()) return ToolOutcome.fail("The app did not accept the action. Read the screen and try another element.")
        val after = readSettled()
        val changed = after.ok && signature() != before
        return ToolOutcome.ok("$done\n${if (after.ok) "The screen now:\n" + after.content else after.content}", verified = changed)
    }

    private val stale = ToolOutcome.fail("That element is no longer on screen. Read the screen again and use a new id.")

    suspend fun tap(id: Int, long: Boolean): ToolOutcome {
        val e = current(id) ?: return stale
        if (!e.node.isEnabled) return ToolOutcome.fail("That element is disabled.")
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        return act("Done.") {
            var n: AccessibilityNodeInfo? = e.node
            while (n != null && !(if (long) n.isLongClickable else n.isClickable)) n = n.parent
            if (n?.performAction(action) == true) true
            else Rect().let { e.node.getBoundsInScreen(it); gesture(it.exactCenterX(), it.exactCenterY(), it.exactCenterX(), it.exactCenterY(), if (long) 700 else 60) }
        }
    }

    suspend fun type(id: Int, text: String, append: Boolean): ToolOutcome {
        val e = current(id) ?: return stale
        val field = if (e.node.isEditable) e.node else e.node.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return ToolOutcome.fail("That element is not a text field.")
        if (field.isPassword) return ToolOutcome.fail("Password fields cannot be filled.")
        val old = field.text?.toString().orEmpty().takeUnless { field.isShowingHintText }.orEmpty()
        val full = if (append) old + text else text
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, full) })) {
            return ToolOutcome.fail("The field did not accept the text.")
        }
        val end = SystemClock.uptimeMillis() + 3_000
        var typed = false
        while (!typed && SystemClock.uptimeMillis() < end) {
            delay(100)
            typed = runCatching { field.refresh() && field.text?.toString() == full }.getOrDefault(false)
        }
        val after = readSettled()
        return ToolOutcome.ok("Text entered; nothing was submitted.\nThe screen now:\n${after.content}", verified = typed)
    }

    suspend fun submit(id: Int): ToolOutcome {
        val e = current(id) ?: return stale
        if (Build.VERSION.SDK_INT < 30) return ToolOutcome.fail("This Android version cannot press Enter for you. Look for a send or search button.")
        return act("Enter pressed.") { e.node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) }
    }

    suspend fun scroll(direction: String): ToolOutcome {
        val root = root() ?: return ToolOutcome.fail("The screen cannot be read right now.", retryable = true)
        val b = Rect().also { root.getBoundsInScreen(it) }
        val x = b.exactCenterX(); val y = b.exactCenterY()
        val dx = b.width() * 0.35f; val dy = b.height() * 0.25f
        return act("Scrolled $direction.") {
            when (direction) {
                "down" -> gesture(x, y + dy, x, y - dy, 350)
                "up" -> gesture(x, y - dy, x, y + dy, 350)
                "right" -> gesture(x + dx, y, x - dx, y, 300)
                else -> gesture(x - dx, y, x + dx, y, 300)
            }
        }
    }

    suspend fun tapAt(x: Int, y: Int): ToolOutcome {
        val b = Rect().also { (root() ?: return ToolOutcome.fail("The screen cannot be read right now.")).getBoundsInScreen(it) }
        if (!b.contains(x, y)) return ToolOutcome.fail("The position is outside the app window (${b.width()}x${b.height()}).")
        return act("Tapped.") { gesture(x.toFloat(), y.toFloat(), x.toFloat(), y.toFloat(), 60) }
    }

    suspend fun navigate(action: String): ToolOutcome {
        val s = service ?: return ToolOutcome.fail(missing()!!.message)
        val code = when (action) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            else -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
        }
        return act("Done.") { s.performGlobalAction(code) }
    }

    private suspend fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
        val s = service ?: return false
        val path = Path().apply { moveTo(x1.coerceAtLeast(0f), y1.coerceAtLeast(0f)); if (x1 != x2 || y1 != y2) lineTo(x2.coerceAtLeast(0f), y2.coerceAtLeast(0f)) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
        return suspendCancellableCoroutine { c ->
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { if (c.isActive) c.resume(true) }
                override fun onCancelled(d: GestureDescription?) { if (c.isActive) c.resume(false) }
            }
            if (!s.dispatchGesture(g, callback, null) && c.isActive) c.resume(false)
        }
    }

    private fun ownText(n: AccessibilityNodeInfo): String = when {
        n.isPassword -> ""
        !n.contentDescription.isNullOrBlank() -> n.contentDescription.toString()
        // A field keeps its name after something was typed; what was typed is its value.
        n.isEditable && !n.hintText.isNullOrBlank() -> n.hintText.toString()
        !n.text.isNullOrBlank() -> n.text.toString()
        else -> ""
    }.trim()

    /** The element's own name, or the texts inside it for rows and icon buttons. */
    private fun label(n: AccessibilityNodeInfo): String {
        ownText(n).let { if (it.isNotEmpty() || n.isPassword) return it }
        val parts = mutableListOf<String>()
        fun collect(c: AccessibilityNodeInfo, depth: Int) {
            if (parts.size >= 8 || depth > 6) return
            for (i in 0 until c.childCount) c.getChild(i)?.let { k -> ownText(k).let { if (it.isNotEmpty()) parts += it else collect(k, depth + 1) } }
        }
        collect(n, 0)
        return parts.joinToString(" · ")
    }

    companion object {
        private const val MAX_NODES = 1500
        private const val MAX_ELEMENTS = 160
        private const val MAX_DEPTH = 60
    }
}
