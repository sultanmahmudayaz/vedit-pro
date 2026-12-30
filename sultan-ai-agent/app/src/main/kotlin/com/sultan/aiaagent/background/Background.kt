package com.sultan.aiaagent.background

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.sultan.aiaagent.Channels
import com.sultan.aiaagent.MainActivity
import com.sultan.aiaagent.R
import com.sultan.aiaagent.container
import com.sultan.aiaagent.core.agent.Phase
import com.sultan.aiaagent.data.AutomationDao
import com.sultan.aiaagent.data.Reminder
import com.sultan.aiaagent.data.SecretStore
import com.sultan.aiaagent.data.Trigger
import com.sultan.aiaagent.data.Workflow
import com.sultan.aiaagent.data.tr
import com.sultan.aiaagent.device.Access
import com.sultan.aiaagent.device.Permissions
import com.sultan.aiaagent.tools.Tasker
import java.security.MessageDigest
import java.time.Duration
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class Reminders(private val context: Context, private val dao: AutomationDao) {
    private val alarms = context.getSystemService(AlarmManager::class.java)

    suspend fun add(r: Reminder): Long = dao.insert(r).also { schedule(r.copy(id = it)) }
    suspend fun cancel(id: Long) { alarms.cancel(intent(id)); dao.deleteReminder(id) }

    /** After a reboot or update. Reminders missed while the phone was off are shown right away. */
    suspend fun scheduleAll() = dao.pendingReminders().forEach(::schedule)

    private fun schedule(r: Reminder) {
        val at = maxOf(r.at, System.currentTimeMillis() + 1000)
        if (Permissions.granted(context, Access.EXACT_ALARM)) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(r.id))
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(r.id))
    }

    private fun intent(id: Long) = PendingIntent.getBroadcast(
        context, id.toInt(), Intent(context, ReminderReceiver::class.java).putExtra("id", id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

private fun BroadcastReceiver.async(context: Context, block: suspend () -> Unit) {
    val result = goAsync()
    context.container.scope.launch { try { block() } finally { result.finish() } }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = async(context) {
        val dao = context.container.db.automation()
        val r = dao.reminder(intent.getLongExtra("id", 0))?.takeIf { !it.done } ?: return@async
        val open = PendingIntent.getActivity(context, r.id.toInt(), Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, Channels.REMINDERS).setSmallIcon(R.drawable.ic_agent).setContentTitle(tr("Reminder", "রিমাইন্ডার"))
            .setContentText(r.text).setStyle(NotificationCompat.BigTextStyle().bigText(r.text)).setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER).setContentIntent(open).setAutoCancel(true).build()
        context.getSystemService(NotificationManager::class.java).notify("reminder", r.id.toInt(), n)
        dao.finishReminder(r.id)
    }
}

/** Alarms do not survive a restart or an app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) async(context) { context.container.reminders.scheduleAll() }
    }
}

class Workflows(private val context: Context, private val dao: AutomationDao) {
    private val work get() = WorkManager.getInstance(context)

    suspend fun save(w: Workflow) { val id = dao.save(w); schedule(w.copy(id = if (w.id == 0L) id else w.id), replace = true) }
    suspend fun delete(id: Long) { work.cancelUniqueWork(name(id)); dao.deleteWorkflow(id) }
    suspend fun scheduleAll() = dao.allWorkflows().forEach { schedule(it, replace = false) }

    fun schedule(w: Workflow, replace: Boolean) {
        val data = workDataOf("id" to w.id)
        val trigger = Trigger.valueOf(w.trigger)
        if (!w.enabled || trigger == Trigger.MANUAL) { work.cancelUniqueWork(name(w.id)); return }
        val policy = if (replace) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.KEEP
        when (trigger) {
            // One run at a time, so that the clock time stays right across daylight-saving changes.
            Trigger.DAILY -> work.enqueueUniqueWork(
                name(w.id), if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<WorkflowWorker>().setInputData(data).setInitialDelay(untilNext(w.value, LocalDateTime.now()).toMillis(), TimeUnit.MILLISECONDS).build(),
            )
            Trigger.HOURS -> work.enqueueUniquePeriodicWork(
                name(w.id), policy, PeriodicWorkRequestBuilder<WorkflowWorker>(w.value.coerceIn(1, 168).toLong(), TimeUnit.HOURS).setInputData(data)
                    .setInitialDelay(w.value.coerceIn(1, 168).toLong(), TimeUnit.HOURS).build(),
            )
            else -> work.enqueueUniquePeriodicWork(
                name(w.id), policy, PeriodicWorkRequestBuilder<WorkflowWorker>(1, TimeUnit.DAYS).setInputData(data)
                    .setConstraints(Constraints.Builder().setRequiresCharging(true).build()).build(),
            )
        }
    }

    companion object {
        private fun name(id: Long) = "workflow:$id"
        fun untilNext(minuteOfDay: Int, now: LocalDateTime): Duration {
            var next = now.toLocalDate().atStartOfDay().plusMinutes(minuteOfDay.coerceIn(0, 1439).toLong())
            if (!next.isAfter(now)) next = next.plusDays(1)
            return Duration.between(now, next)
        }
    }
}

class WorkflowWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        val w = c.db.automation().workflow(inputData.getLong("id", 0))?.takeIf { it.enabled } ?: return Result.success()
        try {
            c.agent.submit(w.command, source = "workflow").second.await()
        } catch (e: CancellationException) {
            if (isStopped) throw e // otherwise the user pressed Stop
        } finally {
            // Re-enqueued from its own scope, because replacing the unique work cancels this run.
            if (w.trigger == Trigger.DAILY.name && !isStopped) c.scope.launch { kotlinx.coroutines.delay(1500); c.workflows.schedule(w, replace = false) }
        }
        return Result.success()
    }
}

/**
 * Lets Tasker (or a similar app) start a command: action com.sultan.aiaagent.RUN_COMMAND with the extras "token" and
 * "command". Off by default; the token is shown in the Automation Center. Approvals still apply.
 */
class ExternalTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val c = context.container
        val expected = c.secrets.get(SecretStore.TRIGGER_TOKEN)
        val command = intent.getStringExtra("command")?.trim()?.take(2000)
        if (!c.settings.value.externalTrigger || !accepts(expected, intent.getStringExtra("token")) || command.isNullOrEmpty()) return
        async(context) {
            val done = c.agent.submit(command, source = "tasker").second
            c.scope.launch {
                val r = runCatching { done.await() }.getOrNull()
                context.sendBroadcast(
                    Intent("com.sultan.aiaagent.TASK_FINISHED").setPackage(Tasker.PACKAGE).putExtra("success", r?.phase == Phase.COMPLETED).putExtra("result", r?.text.orEmpty()),
                )
            }
        }
    }

    companion object {
        const val ACTION = "com.sultan.aiaagent.RUN_COMMAND"
        fun accepts(expected: String?, given: String?): Boolean =
            !expected.isNullOrEmpty() && given != null && MessageDigest.isEqual(expected.toByteArray(), given.toByteArray())
    }
}
