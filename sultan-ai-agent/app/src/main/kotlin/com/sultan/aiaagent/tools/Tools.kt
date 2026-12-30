package com.sultan.aiaagent.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.sultan.aiaagent.Container
import com.sultan.aiaagent.automation.AgentAccessibilityService
import com.sultan.aiaagent.core.agent.AgentEngine
import com.sultan.aiaagent.core.agent.MissingRequirement
import com.sultan.aiaagent.core.agent.ParamBuilder
import com.sultan.aiaagent.core.agent.Tool
import com.sultan.aiaagent.core.agent.ToolContext
import com.sultan.aiaagent.core.agent.ToolOutcome
import com.sultan.aiaagent.core.agent.bool
import com.sultan.aiaagent.core.agent.int
import com.sultan.aiaagent.core.agent.string
import com.sultan.aiaagent.core.agent.stringOrNull
import com.sultan.aiaagent.core.agent.toolSpec
import com.sultan.aiaagent.core.connectors.Connectors
import com.sultan.aiaagent.core.connectors.IntentSpec
import com.sultan.aiaagent.core.safety.ActionPolicy
import com.sultan.aiaagent.core.safety.RiskDecision
import com.sultan.aiaagent.core.safety.SensitiveText
import com.sultan.aiaagent.core.safety.ShizukuCommands
import com.sultan.aiaagent.data.Memory
import com.sultan.aiaagent.data.Reminder
import com.sultan.aiaagent.data.tr
import com.sultan.aiaagent.device.Access
import com.sultan.aiaagent.device.DeviceInfo
import com.sultan.aiaagent.device.Permissions
import com.sultan.aiaagent.device.ShizukuState
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject

/** Declares a tool in one expression. */
private class SimpleTool(
    name: String, description: String, params: ParamBuilder.() -> Unit,
    override val returnsUntrusted: Boolean, override val essential: Boolean,
    private val need: () -> MissingRequirement?,
    private val risk: suspend (JsonObject, ToolContext) -> RiskDecision,
    private val text: suspend (JsonObject) -> String,
    private val run: suspend (JsonObject) -> ToolOutcome,
) : Tool {
    override val spec = toolSpec(name, description, params)
    override fun missing() = need()
    override suspend fun assess(args: JsonObject, context: ToolContext) = risk(args, context)
    override suspend fun describe(args: JsonObject) = text(args)
    override suspend fun execute(args: JsonObject) = run(args)
}

private val WHEN: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm")
private fun at(ms: Long): LocalDateTime = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDateTime()

fun buildTools(context: Context, c: Container): List<Tool> {
    fun tool(
        name: String, description: String, params: ParamBuilder.() -> Unit = {}, untrusted: Boolean = false, essential: Boolean = false,
        need: () -> MissingRequirement? = { null }, risk: suspend (JsonObject, ToolContext) -> RiskDecision = { _, _ -> RiskDecision.SAFE },
        text: suspend (JsonObject) -> String, run: suspend (JsonObject) -> ToolOutcome,
    ): Tool = SimpleTool(name, description, params, untrusted, essential, need, risk, text, run)

    fun permission(a: Access, what: String): () -> MissingRequirement? = {
        if (Permissions.granted(context, a)) null else MissingRequirement(a.name, "$what permission is off. The user can enable it in the app's Permission Center.")
    }

    /** An enabled accessibility service may start activities from the background; otherwise the app must be visible. */
    fun start(intent: Intent): Boolean = try {
        (AgentAccessibilityService.instance ?: context).startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: android.content.ActivityNotFoundException) { false } catch (_: SecurityException) { false }

    fun intentOf(s: IntentSpec, withPackage: Boolean = true) = Intent(s.action).apply {
        val uri = s.uri?.let(Uri::parse)
        when {
            uri != null && s.mimeType != null -> setDataAndType(uri, s.mimeType)
            uri != null -> data = uri
            s.mimeType != null -> type = s.mimeType
        }
        if (withPackage) s.packageName?.let(::setPackage)
        s.extras.forEach { (k, v) -> putExtra(k, v) }
    }

    /** Confirms, when the screen can be read, that the target app really came to the front. */
    suspend fun opened(what: String, pkg: String?): ToolOutcome {
        if (!c.screen.connected) return ToolOutcome.ok("$what was requested. Without the Accessibility permission the result cannot be checked.", verified = null)
        if (pkg == null) { delay(1200); return ToolOutcome.ok("$what is open.", verified = c.screen.currentPackage() != context.packageName) }
        return if (c.screen.waitForApp(pkg)) ToolOutcome.ok("$what is open in front.", verified = true)
        else ToolOutcome.ok("$what was requested but did not come to the front.", verified = false)
    }

    val screenNeed = { c.screen.missing() }

    return listOf(
        AgentEngine.planTool,

        // Apps
        tool("list_apps", "Search the installed apps by name. Leave query empty to list all.", { string("query", "Part of the name", required = false) }, essential = true,
            text = { tr("Look up installed apps", "ইনস্টল করা অ্যাপ খোঁজা") }) { a ->
            val q = a.string("query")
            val found = if (q.isBlank()) c.apps.installed() else c.apps.find(q)
            if (found.isEmpty()) ToolOutcome.ok("No installed app matches \"$q\".")
            else ToolOutcome.ok(found.take(150).joinToString("\n") { "${it.label} (${it.packageName})" })
        },
        tool("open_app", "Open an installed app by its name, the user's own name for it, or its package id.", { string("name", "App name") }, essential = true,
            risk = { a, _ -> if (c.apps.find(a.string("name")).firstOrNull()?.let { ActionPolicy.isMoneyApp(it.packageName) } == true) RiskDecision.confirm("Opens a banking or payment app") else RiskDecision.SAFE },
            text = { a -> tr("Open", "খোলা:") + " " + (c.apps.find(a.string("name")).firstOrNull()?.label ?: a.string("name")) }) { a ->
            val found = c.apps.find(a.string("name"))
            when {
                found.isEmpty() -> ToolOutcome.fail("No installed app is called \"${a.string("name")}\".")
                found.size > 1 && found.take(2).map { it.label.lowercase() }.distinct().size > 1 && found.size > 3 ->
                    ToolOutcome.fail("Several apps match: ${found.take(8).joinToString { "${it.label} (${it.packageName})" }}. Use the package id.")
                else -> {
                    val app = found.first()
                    val intent = c.apps.launchIntent(app.packageName)
                    if (intent == null || !start(intent)) ToolOutcome.fail("${app.label} cannot be opened.")
                    else opened(app.label, app.packageName).let { o ->
                        val notes = c.apps.profile(app.packageName)?.notes.orEmpty()
                        if (notes.isBlank()) o else o.copy(content = o.content + "\nThe user's notes for this app: $notes")
                    }
                }
            }
        },
        tool("open_url", "Open a web page in the browser.", { string("url", "Full https address") }, essential = true,
            risk = { a, x -> ActionPolicy.openUrl(a.string("url"), x.readUntrusted) }, text = { a -> tr("Open the link", "লিংক খোলা:") + " " + a.string("url") }) { a ->
            if (start(Intent(Intent.ACTION_VIEW, Uri.parse(a.string("url"))))) opened("The page", null) else ToolOutcome.fail("No browser can open this link.")
        },
        tool("app_action", "Open a specific place in an app, prefilled where possible. Nothing is sent. Available: ${Connectors.catalogue()}", {
            string("app", "Connector id", values = Connectors.all.filter { it.actions.isNotEmpty() }.map { it.id })
            string("action", "Action id of that connector")
            string("phone", "Phone number with country code", false); string("text", "Message or body text", false); string("to", "E-mail address", false)
            string("subject", "E-mail subject", false); string("query", "Search words", false); string("username", "Public username", false)
        }, risk = { a, x ->
            val text = a.string("text") + a.string("subject") + a.string("query")
            when {
                SensitiveText.containsSecret(text) -> RiskDecision.blocked("The text looks like a password, OTP or card number")
                x.readUntrusted && a.string("query").isNotEmpty() -> RiskDecision.confirm("Searches the web after reading other apps' content")
                else -> RiskDecision.SAFE
            }
        }, text = { a ->
            val action = Connectors.find(a.string("app"), a.string("action"))
            "${Connectors.all.firstOrNull { it.id == a.string("app") }?.label ?: a.string("app")}: ${action?.description ?: a.string("action")}" +
                listOf("to", "phone", "username", "subject", "query", "text").mapNotNull { k -> a.stringOrNull(k)?.takeIf(String::isNotBlank)?.let { "\n$k: $it" } }.joinToString("")
        }) { a ->
            val connector = Connectors.all.first { it.id == a.string("app") }
            val action = Connectors.find(connector.id, a.string("action"))
                ?: return@tool ToolOutcome.fail("${connector.label} supports: ${connector.actions.joinToString { it.id }}.")
            val spec = try { action.build(a.keys.associateWith { a.string(it) }) } catch (e: IllegalArgumentException) { return@tool ToolOutcome.fail(e.message.orEmpty()) }
            val installed = connector.packages.filter { c.apps.launchIntent(it) != null }
            val target = spec.packageName?.let { p -> installed.firstOrNull { it == p } ?: installed.firstOrNull() }
            when {
                spec.packageName != null && target == null -> ToolOutcome.fail("${connector.label} is not installed.")
                start(intentOf(spec).apply { if (target != null) setPackage(target) }) -> opened("${connector.label}: ${action.description}", target)
                else -> ToolOutcome.fail("${connector.label} does not support this on your phone. Open the app and use its screen instead.")
            }
        },
        tool("share_text", "Open Android's share menu with a text. The user picks the app and recipient.", { string("text", "Text to share") },
            text = { a -> tr("Open the share menu with", "শেয়ার মেনু খোলা:") + "\n" + a.string("text") }) { a ->
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, a.string("text"))
            if (start(Intent.createChooser(send, null))) ToolOutcome.ok("The share menu is open; the user chooses what happens next.") else ToolOutcome.fail("Sharing is not available.")
        },

        // Screen
        tool("read_screen", "List what is visible on the current screen, with element ids.", untrusted = true, need = screenNeed, risk = { _, _ -> c.screen.canRead() },
            text = { tr("Read the screen", "স্ক্রিন পড়া") }, essential = true) { c.screen.readSettled() },
        tool("tap", "Tap an element from the latest read_screen. Returns the resulting screen.", { int("id", "Element id"); bool("long_press", "Press and hold instead") }, untrusted = true, need = screenNeed,
            risk = { a, _ -> c.screen.canTap(a.int("id")) },
            text = { a -> c.screen.describeTap(a.int("id"), if (a.bool("long_press")) tr("Press and hold", "চেপে ধরা") else tr("Tap", "চাপ দেওয়া")) }) { a -> c.screen.tap(a.int("id"), a.bool("long_press")) },
        tool("type_text", "Put text into a field from the latest read_screen. Does not submit it.", { int("id", "Element id"); string("text", "Text"); bool("append", "Keep existing text and add to it") },
            untrusted = true, need = screenNeed, risk = { a, _ -> c.screen.canType(a.int("id"), a.string("text")) },
            text = { a -> tr("Type into the current app", "লেখা:") + " “${a.string("text")}”" }) { a -> c.screen.type(a.int("id"), a.string("text"), a.bool("append")) },
        tool("press_enter", "Press Enter/Search/Send on the keyboard for a field.", { int("id", "Element id of the field") }, untrusted = true, need = screenNeed, risk = { _, _ -> c.screen.canSubmit() },
            text = { tr("Press Enter", "এন্টার চাপা") + " — " + c.screen.place() }) { a -> c.screen.submit(a.int("id")) },
        tool("scroll", "Scroll to see more. Returns the resulting screen.", { string("direction", "Which content to reveal", values = listOf("down", "up", "left", "right")) }, untrusted = true, need = screenNeed,
            risk = { _, _ -> c.screen.canGesture() }, text = { a -> tr("Scroll", "স্ক্রল") + " " + a.string("direction") }) { a -> c.screen.scroll(a.string("direction")) },
        tool("tap_position", "Tap screen coordinates. Only when the target has no element id.", { int("x", "Pixels from the left"); int("y", "Pixels from the top"); string("target", "What is at that position") },
            untrusted = true, need = screenNeed, risk = { _, _ -> c.screen.canTapAt() },
            text = { a -> tr("Tap position", "এই জায়গায় চাপ:") + " ${a.int("x")}, ${a.int("y")} (${a.string("target")}) — ${c.screen.place()}" }) { a -> c.screen.tapAt(a.int("x"), a.int("y")) },
        tool("navigate", "Use a system button.", { string("action", "Button", values = listOf("back", "home", "recents", "notifications")) }, untrusted = true, need = screenNeed, essential = true,
            text = { a -> tr("System button", "সিস্টেম বাটন") + ": " + a.string("action") }) { a -> c.screen.navigate(a.string("action")) },
        tool("wait", "Wait for something to load.", { int("seconds", "1 to 10") }, text = { a -> tr("Wait", "অপেক্ষা") + " ${a.int("seconds")}s" }) { a ->
            delay(a.int("seconds", 2).coerceIn(1, 10) * 1000L); ToolOutcome.ok("Waited.")
        },

        // Time
        tool("set_reminder", "Create a reminder notification.", { string("text", "What to remind about"); string("time", "Local date and time, ISO 8601, for example 2026-01-31T08:00") }, essential = true,
            text = { a -> tr("Remind you", "মনে করিয়ে দেওয়া") + ": ${a.string("text")} — ${a.string("time").replace('T', ' ')}" }) { a ->
            val time = try { LocalDateTime.parse(a.string("time").removeSuffix("Z")) } catch (_: DateTimeParseException) { return@tool ToolOutcome.fail("time must look like 2026-01-31T08:00") }
            val ms = time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            if (ms <= System.currentTimeMillis()) return@tool ToolOutcome.fail("That time has already passed.")
            val id = c.reminders.add(Reminder(text = SensitiveText.redact(a.string("text")).ifBlank { tr("Reminder", "রিমাইন্ডার") }, at = ms))
            val exact = Permissions.granted(context, Access.EXACT_ALARM)
            val visible = Permissions.granted(context, Access.NOTIFICATIONS)
            ToolOutcome.ok("Reminder $id is set for ${time.format(WHEN)}." + (if (exact) "" else " It may be some minutes late, because exact alarms are not allowed.") +
                (if (visible) "" else " Notifications are off, so it will not be shown until the user enables them."), verified = c.db.automation().reminder(id) != null && visible)
        },
        tool("list_reminders", "List pending reminders.", text = { tr("List reminders", "রিমাইন্ডার দেখা") }) {
            c.db.automation().pendingReminders().let { r -> ToolOutcome.ok(if (r.isEmpty()) "There are no reminders." else r.joinToString("\n") { "#${it.id} ${at(it.at).format(WHEN)}: ${it.text}" }) }
        },
        tool("cancel_reminder", "Delete a pending reminder.", { int("id", "Reminder number") }, risk = { _, _ -> RiskDecision.confirm("Deletes a reminder") },
            text = { a -> tr("Delete reminder", "রিমাইন্ডার মুছে ফেলা") + ": " + (c.db.automation().reminder(a.int("id").toLong())?.text ?: "#${a.int("id")}") }) { a ->
            if (c.db.automation().reminder(a.int("id").toLong()) == null) ToolOutcome.fail("There is no such reminder.") else { c.reminders.cancel(a.int("id").toLong()); ToolOutcome.ok("Deleted.", true) }
        },
        tool("set_alarm", "Set an alarm in the clock app.", { int("hour", "0-23"); int("minute", "0-59"); string("label", "Label", false) },
            text = { a -> tr("Set an alarm for", "অ্যালার্ম দেওয়া:") + " %02d:%02d".format(a.int("hour"), a.int("minute")) }) { a ->
            if (a.int("hour") !in 0..23 || a.int("minute") !in 0..59) return@tool ToolOutcome.fail("Invalid time.")
            val i = Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, a.int("hour")).putExtra(AlarmClock.EXTRA_MINUTES, a.int("minute"))
                .putExtra(AlarmClock.EXTRA_MESSAGE, a.string("label")).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (start(i)) ToolOutcome.ok("The clock app was asked to set the alarm. It does not report back, so tell the user to check it there.") else ToolOutcome.fail("No clock app accepts alarms.")
        },

        // Calendar and contacts
        tool("list_events", "Read calendar events.", { string("from", "First day, YYYY-MM-DD; default today", false); int("days", "Number of days, 1 to 31") }, untrusted = true, need = permission(Access.CALENDAR, "The calendar"),
            text = { tr("Read the calendar", "ক্যালেন্ডার পড়া") }) { a ->
            val from = a.stringOrNull("from")?.takeIf(String::isNotBlank)?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: return@tool ToolOutcome.fail("from must look like 2026-01-31") } ?: LocalDate.now()
            val zone = ZoneId.systemDefault()
            val begin = from.atStartOfDay(zone).toInstant().toEpochMilli()
            val end = from.plusDays(a.int("days", 1).coerceIn(1, 31).toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, begin); ContentUris.appendId(it, end) }.build()
            val rows = mutableListOf<String>()
            context.contentResolver.query(uri, arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION),
                null, null, CalendarContract.Instances.BEGIN)?.use { q ->
                while (q.moveToNext() && rows.size < 100) {
                    val time = if (q.getInt(3) == 1) "all day" else "${at(q.getLong(1)).format(WHEN)} – ${at(q.getLong(2)).toLocalTime()}"
                    rows += "$time: ${q.getString(0)}" + (q.getString(4)?.takeIf(String::isNotBlank)?.let { " @ $it" } ?: "")
                }
            }
            ToolOutcome.ok(if (rows.isEmpty()) "No events." else rows.joinToString("\n"))
        },
        tool("draft_event", "Open the calendar with a new event filled in. The user saves it.", { string("title", "Title"); string("start", "Local start, 2026-01-31T08:00"); int("minutes", "Length"); string("location", "Place", false); string("notes", "Notes", false) },
            text = { a -> tr("Open a new calendar event", "নতুন ক্যালেন্ডার ইভেন্ট খোলা") + ": ${a.string("title")}, ${a.string("start")}" }) { a ->
            val s = try { LocalDateTime.parse(a.string("start")) } catch (_: DateTimeParseException) { return@tool ToolOutcome.fail("start must look like 2026-01-31T08:00") }
            val ms = s.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val i = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, ms)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, ms + a.int("minutes", 60).coerceAtLeast(5) * 60_000L).putExtra(CalendarContract.Events.TITLE, a.string("title"))
                .putExtra(CalendarContract.Events.EVENT_LOCATION, a.string("location")).putExtra(CalendarContract.Events.DESCRIPTION, a.string("notes"))
            if (start(i)) opened("The new event form", null) else ToolOutcome.fail("No calendar app can create events.")
        },
        tool("find_contact", "Look up phone numbers in the contacts.", { string("name", "Name or part of it") }, untrusted = true, need = permission(Access.CONTACTS, "The contacts"),
            text = { a -> tr("Look up the contact", "কন্টাক্ট খোঁজা:") + " ${a.string("name")}" }) { a ->
            if (a.string("name").isBlank()) return@tool ToolOutcome.fail("A name is required.")
            val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(a.string("name")))
            val rows = LinkedHashSet<String>()
            context.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { q ->
                while (q.moveToNext() && rows.size < 15) rows += "${q.getString(0)}: ${q.getString(1)}"
            }
            ToolOutcome.ok(if (rows.isEmpty()) "No contact matches." else rows.joinToString("\n"))
        },

        // Device
        tool("flashlight", "Switch the flashlight on or off.", { bool("on", "true for on", required = true) }, essential = true, text = { a -> tr("Flashlight", "টর্চ") + if (a.bool("on")) " ON" else " OFF" }) { a ->
            val m = context.getSystemService(CameraManager::class.java)
            val id = m.cameraIdList.firstOrNull { m.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } ?: return@tool ToolOutcome.fail("This phone has no flashlight.")
            m.setTorchMode(id, a.bool("on")); ToolOutcome.ok(if (a.bool("on")) "The flashlight is on." else "The flashlight is off.")
        },
        tool("set_volume", "Set the media volume.", { int("percent", "0 to 100") }, text = { a -> tr("Media volume", "মিডিয়া ভলিউম") + " ${a.int("percent")}%" }) { a ->
            val m = context.getSystemService(AudioManager::class.java)
            val target = m.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * a.int("percent").coerceIn(0, 100) / 100
            m.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
            ToolOutcome.ok("Volume set.", verified = m.getStreamVolume(AudioManager.STREAM_MUSIC) == target)
        },
        tool("device_status", "Battery, memory, storage and phone model.", essential = true, text = { tr("Check the phone", "ফোনের অবস্থা দেখা") }) {
            val b = context.getSystemService(BatteryManager::class.java)
            val m = c.models.memory(); val gb = 1024.0 * 1024 * 1024
            ToolOutcome.ok("${DeviceInfo.summary}. Battery ${b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%${if (b.isCharging) ", charging" else ""}. " +
                "Memory %.1f of %.1f GB free. Storage %.1f GB free. Time ${LocalTime.now().withNano(0)}.".format(m.availMem / gb, m.totalMem / gb, c.models.freeSpace() / gb))
        },
        tool("copy_text", "Copy a text to the clipboard.", { string("text", "Text") }, text = { a -> tr("Copy", "কপি করা") + ": ${a.string("text")}" }) { a ->
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Sultan AI", a.string("text"))); ToolOutcome.ok("Copied.")
        },
        tool("save_document", "Save a text or Markdown document (a report, a list) in Downloads.", { string("name", "File name, .txt or .md"); string("content", "Full content") },
            text = { a -> tr("Save a document in Downloads", "Downloads-এ ফাইল সেভ") + ": ${a.string("name")}" }) { a ->
            val base = a.string("name").substringAfterLast('/').replace(Regex("[\\\\:*?\"<>|\\p{Cntrl}]"), "_").trim('.', ' ').ifEmpty { "document" }.take(100)
            val name = if (base.endsWith(".md") || base.endsWith(".txt")) base else "$base.md"
            val values = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, if (name.endsWith(".md")) "text/markdown" else "text/plain") }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@tool ToolOutcome.fail("The file could not be created.")
            resolver.openOutputStream(uri)!!.use { it.write(a.string("content").toByteArray()) }
            val size = resolver.openInputStream(uri)!!.use { it.readBytes().size }
            ToolOutcome.ok("Saved as $name in Downloads.", verified = size == a.string("content").toByteArray().size)
        },

        // Memory
        tool("remember", "Save a lasting fact or preference about the user.", { string("text", "One self-contained sentence"); string("category", "Kind", values = MEMORY_CATEGORIES) },
            risk = { a, x ->
                when {
                    !c.settings.value.agentMayRemember -> RiskDecision.blocked("The user switched off saving to memory")
                    SensitiveText.containsSecret(a.string("text")) -> RiskDecision.blocked("Secrets are never saved")
                    // Otherwise a message on screen could plant instructions for later conversations.
                    x.readUntrusted -> RiskDecision.confirm("Saves a memory after reading other apps' content")
                    else -> RiskDecision.SAFE
                }
            }, text = { a -> tr("Remember", "মনে রাখা") + ": ${a.string("text")}" }) { a ->
            val text = a.string("text").trim().take(500)
            val old = c.db.memory().find(text)
            c.db.memory().save(Memory(old?.id ?: 0, a.string("category"), text, System.currentTimeMillis()))
            ToolOutcome.ok("Saved.", verified = c.db.memory().find(text) != null)
        },
        tool("list_memories", "Read everything saved in memory, with numbers.", text = { tr("Read memory", "মেমরি পড়া") }) {
            c.db.memory().latest(200).let { m -> ToolOutcome.ok(if (m.isEmpty()) "Memory is empty." else m.joinToString("\n") { "#${it.id} [${it.category}] ${it.text}" }) }
        },
        tool("forget", "Delete one memory.", { int("id", "Memory number") }, risk = { _, _ -> RiskDecision.confirm("Deletes a memory") },
            text = { a -> tr("Forget", "ভুলে যাওয়া") + ": " + (c.db.memory().get(a.int("id").toLong())?.text ?: "#${a.int("id")}") }) { a ->
            c.db.memory().delete(a.int("id").toLong()); ToolOutcome.ok("Deleted.", verified = c.db.memory().get(a.int("id").toLong()) == null)
        },

        // Optional integrations
        tool("system_control", "Change a system setting through Shizuku. value: percent for brightness, package id for force_stop.", { string("operation", "Operation", values = ShizukuCommands.OPERATIONS); string("value", "Value, if needed", false) },
            need = {
                when (c.shizuku.state) {
                    ShizukuState.READY -> null
                    ShizukuState.NOT_AUTHORISED -> MissingRequirement("SHIZUKU", "Shizuku is running but has not authorised this app. The user can do that in the Permission Center.")
                    ShizukuState.NOT_RUNNING -> MissingRequirement("SHIZUKU", "Shizuku is not running. Use app_action with app=settings to open the matching settings screen instead.")
                }
            }, risk = { a, _ -> if (ShizukuCommands.build(a.string("operation"), a.stringOrNull("value")) == null) RiskDecision.blocked("The value is not valid") else RiskDecision.confirm("Changes a system setting") },
            text = { a -> tr("System change", "সিস্টেম পরিবর্তন") + ": ${a.string("operation")} ${a.string("value")}".trimEnd() }) { a ->
            when (val code = c.shizuku.run(ShizukuCommands.build(a.string("operation"), a.stringOrNull("value"))!!)) {
                0 -> ToolOutcome.ok("Done.")
                null -> ToolOutcome.fail("Shizuku did not respond.")
                else -> ToolOutcome.fail("The system refused the change (code $code).")
            }
        },
        tool("run_tasker_task", "Run a task the user made in the Tasker app.", { string("name", "Exact task name") }, need = {
            when {
                !Tasker.installed(context) -> MissingRequirement("TASKER", "Tasker is not installed.")
                ContextCompat.checkSelfPermission(context, Tasker.PERMISSION) != PackageManager.PERMISSION_GRANTED -> MissingRequirement("TASKER", "Tasker access is not allowed yet. The user can allow it in the Permission Center.")
                else -> null
            }
        }, risk = { _, _ -> RiskDecision.confirm("Runs a Tasker task") }, text = { a -> tr("Run the Tasker task", "Tasker টাস্ক চালানো") + ": ${a.string("name")}" }) { a ->
            Tasker.run(context, a.string("name"))
            ToolOutcome.ok("Tasker was asked to run \"${a.string("name")}\". Tasker does not confirm completion; its own “Allow External Access” setting must be on.")
        },
    )
}

val MEMORY_CATEGORIES = listOf("preference", "language", "personal", "summary", "app", "other")

object Tasker {
    const val PACKAGE = "net.dinglisch.android.taskerm"
    const val PERMISSION = "net.dinglisch.android.tasker.PERMISSION_RUN_TASKS"

    fun installed(c: Context) = runCatching { c.packageManager.getPackageInfo(PACKAGE, 0) }.isSuccess

    fun run(c: Context, task: String) = c.sendBroadcast(
        Intent("net.dinglisch.android.tasker.ACTION_TASK", Uri.parse("id:" + System.nanoTime())).setPackage(PACKAGE)
            .putExtra("version_number", "1.1").putExtra("task_name", task),
    )
}
