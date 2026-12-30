package com.sultan.aiaagent.automation

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.sultan.aiaagent.agent.AgentManager
import com.sultan.aiaagent.agent.AgentState
import com.sultan.aiaagent.agent.phaseLabel
import com.sultan.aiaagent.data.tr

/** Status, Stop and approval buttons on top of whichever app is being operated. */
class TaskOverlay(private val service: AccessibilityService, private val agent: AgentManager) {
    private val windows = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private var view: LinearLayout? = null
    private lateinit var status: TextView
    private lateinit var question: TextView
    private lateinit var questionBox: View
    private lateinit var buttons: View
    private var shownApproval = -1L

    private fun dp(v: Int) = (v * density).toInt()

    fun render(state: AgentState) {
        // Inside the app itself the same information is part of the screen.
        if (!state.running || state.appVisible) return hide()
        if (view == null) create()
        val approval = state.approval
        status.text = "● Sultan AI · " + phaseLabel(state.phase)
        questionBox.visibility = if (approval == null) View.GONE else View.VISIBLE
        buttons.visibility = questionBox.visibility
        if (approval != null && approval.id != shownApproval) {
            shownApproval = approval.id
            question.text = tr("Allow this step?", "এই ধাপটি করতে দেবেন?") + "\n\n" + approval.description
        }
    }

    fun hide() {
        view?.let { runCatching { windows.removeView(it) } }
        view = null
        shownApproval = -1
    }

    private fun create() {
        val c = service
        status = TextView(c).apply { setTextColor(0xFFFFFFFF.toInt()); textSize = 14f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val stop = Button(c).apply { text = tr("Stop", "থামান"); isAllCaps = false; setOnClickListener { agent.stop() } }
        val top = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(status, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(stop, LinearLayout.LayoutParams(WRAP_CONTENT, dp(48)))
        }
        question = TextView(c).apply { setTextColor(0xFFFFFFFF.toInt()); textSize = 16f; setPadding(0, dp(8), 0, dp(8)) }
        questionBox = object : ScrollView(c) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(dp(260), View.MeasureSpec.AT_MOST))
        }.apply { addView(question) }
        fun decide(yes: Boolean) { agent.state.value.approval?.takeIf { it.id == shownApproval }?.let { agent.decide(it.id, yes) } }
        // A tap that passed through another app's overlay must not count as consent.
        fun secure(b: Button) = b.apply { isAllCaps = false; filterTouchesWhenObscured = true }
        buttons = LinearLayout(c).apply {
            addView(secure(Button(c)).apply { text = tr("Don't allow", "না"); setOnClickListener { decide(false) } }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(secure(Button(c)).apply { text = tr("Allow", "হ্যাঁ, করুন"); setOnClickListener { decide(true) } }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply { setColor(0xF2101828.toInt()); cornerRadius = dp(20).toFloat() }
            addView(top); addView(questionBox); addView(buttons)
        }
        val params = WindowManager.LayoutParams(
            MATCH_PARENT, WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP; horizontalMargin = 0.02f; title = "Sultan AI Agent" }
        runCatching { windows.addView(root, params) }.onSuccess { view = root }
    }
}
