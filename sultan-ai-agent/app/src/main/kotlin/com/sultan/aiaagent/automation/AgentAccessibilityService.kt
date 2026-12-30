package com.sultan.aiaagent.automation

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import com.sultan.aiaagent.container
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Enabled by the user in Android settings. It keeps no record of events: the screen is read only when a running task
 * asks for it, and the status bar overlay is visible for as long as a task runs.
 */
class AgentAccessibilityService : AccessibilityService() {
    private var scope: CoroutineScope? = null
    private var overlay: TaskOverlay? = null

    override fun onServiceConnected() {
        instance = this
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope = it }
        val view = TaskOverlay(this, container.agent).also { overlay = it }
        s.launch { container.agent.state.collect(view::render) }
    }

    /** Only the time of the last UI change is noted, to know when a screen has settled. */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) { lastChange = android.os.SystemClock.uptimeMillis() }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean { shutdown(); return super.onUnbind(intent) }
    override fun onDestroy() { shutdown(); super.onDestroy() }

    private fun shutdown() {
        overlay?.hide()
        overlay = null
        scope?.cancel()
        scope = null
        if (instance === this) instance = null
    }

    companion object {
        @Volatile var instance: AgentAccessibilityService? = null
            private set
        @Volatile var lastChange = 0L
            private set
    }
}
