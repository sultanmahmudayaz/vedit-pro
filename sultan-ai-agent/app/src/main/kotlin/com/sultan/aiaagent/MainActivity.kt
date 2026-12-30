package com.sultan.aiaagent

import android.content.Intent
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.app.KeyguardManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sultan.aiaagent.background.FloatingButtonService
import com.sultan.aiaagent.data.tr
import com.sultan.aiaagent.ui.AgentRoot
import com.sultan.aiaagent.ui.AgentTheme
import com.sultan.aiaagent.ui.LockScreen
import com.sultan.aiaagent.ui.isDark

/** Where an outside entry point (notification, floating button, shared text) wants to go. */
data class Entry(val route: String? = null, val conversation: Long = 0, val draft: String? = null)

class MainActivity : ComponentActivity() {
    private var entry by mutableStateOf<Entry?>(null)
    private var unlocked by mutableStateOf(false)
    private var asking = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) read(intent)
        setContent {
            val settings by container.settings.flow.collectAsStateWithLifecycle()
            val dark = isDark(settings.theme)
            LaunchedEffect(dark) {
                val transparent = android.graphics.Color.TRANSPARENT
                val style = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
                enableEdgeToEdge(style, style)
            }
            LaunchedEffect(settings.appLock) {
                if (settings.appLock) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            AgentTheme(dark) {
                if (settings.appLock && !unlocked) LockScreen(::askUnlock) else AgentRoot(container, entry) { entry = null }
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); read(intent) }

    private fun read(i: Intent) {
        entry = when {
            i.action == Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)?.let { Entry("chat", draft = it.take(20_000)) }
            i.hasExtra(EXTRA_ROUTE) -> Entry(i.getStringExtra(EXTRA_ROUTE))
            i.getLongExtra(EXTRA_CONVERSATION, 0) > 0 -> Entry("chat", i.getLongExtra(EXTRA_CONVERSATION, 0))
            else -> entry
        }
    }

    override fun onStart() {
        super.onStart()
        val s = container.settings.value
        FloatingButtonService.sync(this, s.floatingButton)
        if (s.appLock && !unlocked) askUnlock()
    }

    override fun onStop() {
        super.onStop()
        // Locked again as soon as the app is left. The credential screen itself also stops the activity on some phones.
        if (!asking && !isChangingConfigurations) unlocked = false
    }

    private fun askUnlock() {
        if (asking) return
        if (!getSystemService(KeyguardManager::class.java).isDeviceSecure) {
            // Without a screen lock on the phone nothing can be verified, so the option switches itself off.
            container.settings.update { it.copy(appLock = false) }
            return
        }
        asking = true
        val prompt = BiometricPrompt.Builder(this).setTitle("Sultan AI Agent").setSubtitle(tr("Unlock to continue", "চালিয়ে যেতে আনলক করুন")).apply {
            if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL)
            else @Suppress("DEPRECATION") setDeviceCredentialAllowed(true)
        }.build()
        prompt.authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) { asking = false; unlocked = true }
            override fun onAuthenticationError(code: Int, message: CharSequence?) { asking = false }
        })
    }

    companion object {
        const val EXTRA_CONVERSATION = "conversation"
        const val EXTRA_ROUTE = "route"
    }
}
