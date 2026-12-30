package com.sultan.aiaagent.device

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.sultan.aiaagent.core.offline.Bangla
import com.sultan.aiaagent.data.AppProfile
import com.sultan.aiaagent.data.AutomationDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

data class InstalledApp(val label: String, val packageName: String)

/** Launchable apps, as Android's package visibility rules allow, plus the user's aliases and rules. */
class AppRegistry(private val context: Context, dao: AutomationDao, scope: CoroutineScope) {
    private val pm: PackageManager = context.packageManager
    val profiles: StateFlow<List<AppProfile>> = dao.profiles().stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun installed(): List<InstalledApp> =
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { InstalledApp(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .filter { it.packageName != context.packageName }.distinctBy { it.packageName }.sortedBy { it.label.lowercase() }

    fun label(pkg: String): String = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    fun profile(pkg: String): AppProfile? = profiles.value.firstOrNull { it.packageName == pkg }
    fun automationAllowed(pkg: String) = profile(pkg)?.automationAllowed != false

    fun aliases(): Map<String, String> = profiles.value.filter { it.alias.isNotBlank() }.associate { it.alias to label(it.packageName) }

    /** Best matches first: alias, exact name, Bangla name, prefix, then substring. */
    fun find(query: String, apps: List<InstalledApp> = installed()): List<InstalledApp> {
        val q = key(query)
        if (q.isEmpty()) return emptyList()
        profiles.value.firstOrNull { key(it.alias) == q }?.let { p -> apps.firstOrNull { it.packageName == p.packageName }?.let { return listOf(it) } }
        val known = BANGLA_NAMES[q]
        fun score(a: InstalledApp): Int {
            val label = key(a.label)
            return when {
                a.packageName.equals(query.trim(), true) || label == q -> 0
                known != null && known.any { a.packageName == it || label == it } -> 1
                label.startsWith(q) -> 2
                q.length >= 3 && label.contains(q) -> 3
                label.length >= 4 && q.startsWith(label) -> 4
                else -> 9
            }
        }
        val ranked = apps.map { it to score(it) }.filter { it.second < 9 }.sortedBy { it.second }
        val best = ranked.firstOrNull()?.second ?: return emptyList()
        return if (best <= 1) listOf(ranked.first().first) else ranked.map { it.first }
    }

    fun launchIntent(pkg: String): Intent? = pm.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    companion object {
        private fun key(s: String) = Bangla.normalize(s.lowercase()).filter { it.isLetterOrDigit() || Character.getType(it) in MARKS }
        private val MARKS = setOf(Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt())

        /** Common Bangla names → package or plain label. */
        private val BANGLA_NAMES: Map<String, List<String>> = mapOf(
            "হোয়াটসঅ্যাপ" to listOf("com.whatsapp"), "হোয়াটসএপ" to listOf("com.whatsapp"),
            "ফেসবুক" to listOf("com.facebook.katana", "com.facebook.lite"), "মেসেঞ্জার" to listOf("com.facebook.orca"),
            "ইউটিউব" to listOf("com.google.android.youtube"), "ক্রোম" to listOf("com.android.chrome"), "জিমেইল" to listOf("com.google.android.gm"),
            "টেলিগ্রাম" to listOf("org.telegram.messenger"), "ক্যামেরা" to listOf("com.android.camera", "camera"),
            "গ্যালারি" to listOf("com.miui.gallery", "gallery"), "সেটিংস" to listOf("com.android.settings"), "ক্যালেন্ডার" to listOf("calendar"),
            "ক্যালকুলেটর" to listOf("calculator"), "ঘড়ি" to listOf("clock"), "ফোন" to listOf("phone", "com.google.android.dialer"),
            "মেসেজ" to listOf("messages", "messaging", "com.google.android.apps.messaging"), "ম্যাপ" to listOf("com.google.android.apps.maps"),
            "প্লেস্টোর" to listOf("com.android.vending"), "কন্টাক্ট" to listOf("contacts"),
        ).mapKeys { key(it.key) }
    }
}
