package com.sultan.aiaagent.device

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.sultan.aiaagent.automation.AgentAccessibilityService
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.Date
import kotlin.system.exitProcess

object DeviceInfo {
    private fun property(name: String): String = runCatching {
        ProcessBuilder("getprop", name).start().run { inputStream.bufferedReader().readText().trim().also { waitFor() } }
    }.getOrDefault("")

    val isXiaomi get() = listOf(Build.MANUFACTURER, Build.BRAND).any { it.lowercase() in setOf("xiaomi", "redmi", "poco") }

    /** "HyperOS OS2.0…", "MIUI V14…" or an empty string. */
    val skin: String by lazy {
        property("ro.mi.os.version.name").takeIf { it.isNotEmpty() }?.let { "HyperOS $it" }
            ?: property("ro.miui.ui.version.name").takeIf { it.isNotEmpty() }?.let { "MIUI $it" } ?: ""
    }

    val summary: String get() = buildString {
        append("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
        if (skin.isNotEmpty()) append(", $skin")
    }
}

/** Keeps the last crash on the phone for Diagnostics; nothing is uploaded. */
object CrashLog {
    private fun file(c: Context) = File(c.filesDir, "last-crash.txt")

    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val trace = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
                file(app).writeText("${Date()}\n${trace.take(12_000)}")
            }
            previous?.uncaughtException(t, e) ?: exitProcess(2)
        }
    }

    fun read(c: Context): String? = file(c).takeIf { it.exists() }?.readText()
    fun clear(c: Context) { file(c).delete() }
}

enum class Access { MICROPHONE, NOTIFICATIONS, ACCESSIBILITY, OVERLAY, CONTACTS, CALENDAR, EXACT_ALARM, BATTERY }

object Permissions {
    /** The runtime permission behind an entry, or null when it is granted on a settings screen. */
    fun runtime(a: Access): String? = when (a) {
        Access.MICROPHONE -> Manifest.permission.RECORD_AUDIO
        Access.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null
        Access.CONTACTS -> Manifest.permission.READ_CONTACTS
        Access.CALENDAR -> Manifest.permission.READ_CALENDAR
        else -> null
    }

    fun granted(c: Context, a: Access): Boolean = when (a) {
        Access.NOTIFICATIONS -> NotificationManagerCompat.from(c).areNotificationsEnabled()
        Access.ACCESSIBILITY -> isAccessibilityEnabled(c)
        Access.OVERLAY -> Settings.canDrawOverlays(c)
        Access.EXACT_ALARM -> Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        Access.BATTERY -> c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)
        else -> ContextCompat.checkSelfPermission(c, runtime(a)!!) == PackageManager.PERMISSION_GRANTED
    }

    private fun isAccessibilityEnabled(c: Context): Boolean {
        val own = ComponentName(c, AgentAccessibilityService::class.java)
        return Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            .split(':').any { ComponentName.unflattenFromString(it) == own }
    }

    fun settingsIntent(c: Context, a: Access): Intent {
        val pkg = Uri.parse("package:${c.packageName}")
        return when (a) {
            Access.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            Access.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg)
            Access.EXACT_ALARM -> if (Build.VERSION.SDK_INT >= 31) Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg) else appDetails(c)
            Access.BATTERY -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            Access.NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
            else -> appDetails(c)
        }
    }

    fun appDetails(c: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${c.packageName}"))

    /** Xiaomi's own switches that decide whether background work and pop-ups are allowed. */
    fun xiaomiAutostart() = Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
    fun xiaomiOther(c: Context) = Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", c.packageName)
}
