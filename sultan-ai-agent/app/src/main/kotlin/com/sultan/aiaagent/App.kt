package com.sultan.aiaagent

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentCallbacks2
import android.content.Context
import androidx.work.Configuration
import com.sultan.aiaagent.agent.AgentManager
import com.sultan.aiaagent.ai.LlamaEngine
import com.sultan.aiaagent.ai.ModelStore
import com.sultan.aiaagent.ai.ProviderManager
import com.sultan.aiaagent.automation.ScreenController
import com.sultan.aiaagent.background.Reminders
import com.sultan.aiaagent.background.Workflows
import com.sultan.aiaagent.core.llm.defaultHttpClient
import com.sultan.aiaagent.data.AppDatabase
import com.sultan.aiaagent.data.Backup
import com.sultan.aiaagent.data.SecretStore
import com.sultan.aiaagent.data.SettingsStore
import com.sultan.aiaagent.data.tr
import com.sultan.aiaagent.device.AppRegistry
import com.sultan.aiaagent.device.CrashLog
import com.sultan.aiaagent.device.ShizukuBridge
import com.sultan.aiaagent.tools.buildTools
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object Channels {
    const val AGENT = "agent"
    const val APPROVALS = "approvals"
    const val REMINDERS = "reminders"
    const val DOWNLOADS = "downloads"

    fun create(context: Context) {
        fun channel(id: String, name: String, importance: Int) = NotificationChannel(id, name, importance)
        context.getSystemService(NotificationManager::class.java).createNotificationChannels(
            listOf(
                channel(AGENT, tr("Agent activity", "এজেন্টের কাজ"), NotificationManager.IMPORTANCE_LOW),
                channel(APPROVALS, tr("Approvals and results", "অনুমোদন ও ফলাফল"), NotificationManager.IMPORTANCE_HIGH),
                channel(REMINDERS, tr("Reminders", "রিমাইন্ডার"), NotificationManager.IMPORTANCE_HIGH),
                channel(DOWNLOADS, tr("Downloads", "ডাউনলোড"), NotificationManager.IMPORTANCE_LOW),
            ),
        )
    }
}

/** Application-wide objects, created on first use. */
class Container(private val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = SettingsStore(app)
    val secrets = SecretStore(app)
    val db by lazy { AppDatabase.open(app) }
    val backup by lazy { Backup(app, db) }
    val models by lazy { ModelStore(app) }
    val llama by lazy { LlamaEngine(app, models, settings, scope) }
    val providers by lazy { ProviderManager(settings, secrets, defaultHttpClient(), llama) }
    val apps by lazy { AppRegistry(app, db.automation(), scope) }
    val screen by lazy { ScreenController(app, apps) }
    val shizuku by lazy { ShizukuBridge(app) }
    val reminders by lazy { Reminders(app, db.automation()) }
    val workflows by lazy { Workflows(app, db.automation()) }
    val agent by lazy { AgentManager(app, this, buildTools(app, this)) }
}

class App : Application(), Configuration.Provider {
    override val workManagerConfiguration get() = Configuration.Builder().build()
    val container by lazy { Container(this) }

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        Channels.create(this)
        container.scope.launch {
            container.db.tasks().closeInterrupted(System.currentTimeMillis())
            container.reminders.scheduleAll()
            container.workflows.scheduleAll()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) container.llama.unloadIfIdle()
    }
}

val Context.container: Container get() = (applicationContext as App).container
