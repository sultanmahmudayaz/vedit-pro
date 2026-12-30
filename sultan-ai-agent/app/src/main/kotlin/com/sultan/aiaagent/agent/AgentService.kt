package com.sultan.aiaagent.agent

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.sultan.aiaagent.Channels
import com.sultan.aiaagent.MainActivity
import com.sultan.aiaagent.R
import com.sultan.aiaagent.container
import com.sultan.aiaagent.data.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps a running task alive while another app is in front, with a visible notification and a Stop button. */
class AgentService : Service() {
    private var lastStart = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            combine(container.agent.busy, container.agent.state.map { it.running to phaseLabel(it.phase) }.distinctUntilChanged()) { busy, s -> Triple(busy, s.first, s.second) }
                .collect { (busy, running, label) ->
                    // Stopping by start id: a task that was submitted a moment ago keeps the service.
                    if (!busy) { if (lastStart > 0) stopSelf(lastStart) }
                    else if (running) getSystemService(android.app.NotificationManager::class.java).notify(ID, notification(label))
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        // Android kills the app if a service started this way ends before it has shown its notification.
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        runCatching { ServiceCompat.startForeground(this, ID, notification(tr("Working", "কাজ করছি")), type) }
        if (intent?.action == ACTION_STOP) container.agent.stop()
        if (!container.agent.busy.value) stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun notification(status: String): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val stop = PendingIntent.getService(this, 1, Intent(this, AgentService::class.java).setAction(ACTION_STOP), flags)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), flags)
        return NotificationCompat.Builder(this, Channels.AGENT).setSmallIcon(R.drawable.ic_agent).setContentTitle("Sultan AI Agent").setContentText(status)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).addAction(0, tr("Stop", "থামান"), stop).build()
    }

    companion object {
        private const val ID = 10
        private const val ACTION_STOP = "stop"

        /** Android refuses this for most background starts; the task then simply runs without the service. */
        fun start(c: Context) { runCatching { ContextCompat.startForegroundService(c, Intent(c, AgentService::class.java)) } }
    }
}
