package com.sultan.aiaagent.core.connectors

import java.net.URLEncoder

/** Platform-independent description of an Android intent. */
data class IntentSpec(
    val action: String,
    val uri: String? = null,
    val packageName: String? = null,
    val mimeType: String? = null,
    val extras: Map<String, String> = emptyMap(),
)

/** [prefillsOnly]: opens a screen with content filled in; the user or a later approved step completes it. */
class ConnectorAction(
    val id: String,
    val description: String,
    val params: List<String>,
    val prefillsOnly: Boolean = true,
    val build: (Map<String, String>) -> IntentSpec,
)

class Connector(val id: String, val label: String, val packages: List<String>, val actions: List<ConnectorAction>, val limits: String)

object Connectors {
    private const val VIEW = "android.intent.action.VIEW"
    private const val SEND = "android.intent.action.SEND"
    private const val SENDTO = "android.intent.action.SENDTO"
    private const val TEXT = "android.intent.extra.TEXT"
    private const val SCREEN_ONLY = "No public API for personal chats; only what is visible on screen can be read, through Accessibility."

    private fun enc(s: String?) = URLEncoder.encode(s.orEmpty(), "UTF-8").replace("+", "%20")
    private fun Map<String, String>.need(k: String) = this[k]?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("\"$k\" is required")

    /** Digits with country code. Local Bangladeshi numbers (01XXXXXXXXX) get 880. */
    fun phone(raw: String): String {
        val d = raw.filter { it.isDigit() }.removePrefix("00")
        val full = if (d.length == 11 && d.startsWith("01")) "88$d" else d
        require(full.length in 8..15) { "\"$raw\" is not a complete phone number" }
        return full
    }

    private fun share(pkg: String?) = ConnectorAction("share_text", "Open the app's share screen with text; the user picks the recipient", listOf("text")) {
        IntentSpec(SEND, packageName = pkg, mimeType = "text/plain", extras = mapOf(TEXT to it.need("text")))
    }

    private fun settings(id: String, action: String, what: String) =
        ConnectorAction(id, "Open $what settings", emptyList()) { IntentSpec(action) }

    val all: List<Connector> = listOf(
        Connector("whatsapp", "WhatsApp", listOf("com.whatsapp", "com.whatsapp.w4b"), listOf(
            ConnectorAction("compose", "Open a chat by phone number with a message typed in, not sent", listOf("phone", "text")) {
                IntentSpec(VIEW, "https://wa.me/${phone(it.need("phone"))}?text=${enc(it["text"])}", "com.whatsapp")
            }, share("com.whatsapp"),
        ), SCREEN_ONLY),
        Connector("gmail", "Gmail", listOf("com.google.android.gm"), listOf(
            ConnectorAction("compose", "Open a new e-mail draft, not sent", listOf("to", "subject", "text")) {
                IntentSpec(SENDTO, "mailto:${enc(it["to"]).replace("%40", "@").replace("%2C", ",")}?subject=${enc(it["subject"])}&body=${enc(it["text"])}", "com.google.android.gm")
            },
        ), "The inbox is read from the screen; the Gmail API would need a separate Google sign-in."),
        Connector("chrome", "Google Chrome", listOf("com.android.chrome"), listOf(
            ConnectorAction("search", "Search Google", listOf("query"), false) { IntentSpec(VIEW, "https://www.google.com/search?q=${enc(it.need("query"))}", "com.android.chrome") },
        ), "Page content is read from the screen."),
        Connector("facebook", "Facebook", listOf("com.facebook.katana", "com.facebook.lite"), listOf(share("com.facebook.katana")),
            "Facebook removes prefilled text from shares, and personal profiles have no posting API."),
        Connector("messenger", "Messenger", listOf("com.facebook.orca", "com.facebook.mlite"), listOf(share("com.facebook.orca")), SCREEN_ONLY),
        Connector("telegram", "Telegram", listOf("org.telegram.messenger", "org.telegram.messenger.web"), listOf(
            ConnectorAction("open_chat", "Open a public username's chat", listOf("username"), false) {
                val u = it.need("username").removePrefix("@")
                require(Regex("[A-Za-z0-9_]{4,32}").matches(u)) { "Invalid Telegram username" }
                IntentSpec(VIEW, "tg://resolve?domain=$u")
            },
            ConnectorAction("share_text", "Choose a chat for a message, not sent", listOf("text")) { IntentSpec(VIEW, "tg://msg?text=${enc(it.need("text"))}") },
        ), SCREEN_ONLY),
        Connector("calendar", "Google Calendar", listOf("com.google.android.calendar", "com.xiaomi.calendar"), emptyList(),
            "Use the calendar tools to list events and open a prefilled event."),
        Connector("drive", "Google Drive", listOf("com.google.android.apps.docs"), listOf(
            ConnectorAction("open", "Open Google Drive", emptyList(), false) { IntentSpec(VIEW, "https://drive.google.com/drive/my-drive", "com.google.android.apps.docs") },
        ), "Files are found through the app's own search on screen."),
        Connector("photos", "Google Photos", listOf("com.google.android.apps.photos"), listOf(
            ConnectorAction("open", "Open Google Photos", emptyList(), false) { IntentSpec(VIEW, "https://photos.google.com/", "com.google.android.apps.photos") },
        ), "Pictures themselves are not read automatically; attach one in chat to discuss it."),
        Connector("youtube", "YouTube", listOf("com.google.android.youtube"), listOf(
            ConnectorAction("search", "Search YouTube", listOf("query"), false) { IntentSpec(VIEW, "https://www.youtube.com/results?search_query=${enc(it.need("query"))}", "com.google.android.youtube") },
        ), "Playback is controlled on screen."),
        Connector("settings", "Android Settings", listOf("com.android.settings"), listOf(
            settings("main", "android.settings.SETTINGS", "Android"),
            settings("wifi", "android.settings.WIFI_SETTINGS", "Wi-Fi"),
            settings("bluetooth", "android.settings.BLUETOOTH_SETTINGS", "Bluetooth"),
            settings("display", "android.settings.DISPLAY_SETTINGS", "display"),
            settings("sound", "android.settings.SOUND_SETTINGS", "sound"),
            settings("battery", "android.settings.BATTERY_SAVER_SETTINGS", "battery saver"),
            settings("location", "android.settings.LOCATION_SOURCE_SETTINGS", "location"),
            settings("apps", "android.settings.APPLICATION_SETTINGS", "application"),
            settings("storage", "android.settings.INTERNAL_STORAGE_SETTINGS", "storage"),
        ), "Every change on a settings screen needs your approval."),
        Connector("camera", "Camera", emptyList(), listOf(
            ConnectorAction("photo", "Open the camera", emptyList(), false) { IntentSpec("android.media.action.STILL_IMAGE_CAMERA") },
            ConnectorAction("video", "Open the video camera", emptyList(), false) { IntentSpec("android.media.action.VIDEO_CAMERA") },
        ), "You press the shutter."),
        Connector("gallery", "Gallery", listOf("com.miui.gallery"), listOf(
            ConnectorAction("open", "Open the gallery", emptyList(), false) { IntentSpec(VIEW, mimeType = "image/*") },
        ), "Pictures themselves are not read automatically."),
        Connector("files", "File Manager", listOf("com.mi.android.globalFileexplorer", "com.google.android.documentsui", "com.google.android.apps.nbu.files"), listOf(
            ConnectorAction("downloads", "Open the downloads list", emptyList(), false) { IntentSpec("android.intent.action.VIEW_DOWNLOADS") },
        ), "The agent has no direct file access; deleting on screen needs your approval."),
        Connector("phone", "Phone and Contacts", listOf("com.google.android.dialer", "com.google.android.contacts", "com.android.contacts"), listOf(
            ConnectorAction("dial", "Open the dialler with a number; the user presses call", listOf("phone")) {
                val n = it.need("phone").filter { c -> c.isDigit() || c == '+' }
                require(n.length in 3..16) { "Invalid phone number" }
                IntentSpec("android.intent.action.DIAL", "tel:$n")
            },
            ConnectorAction("sms", "Open an SMS draft, not sent", listOf("phone", "text")) {
                val n = it.need("phone").filter { c -> c.isDigit() || c == '+' }
                require(n.length in 3..16) { "Invalid phone number" }
                IntentSpec(SENDTO, "smsto:$n", extras = mapOf("sms_body" to it["text"].orEmpty()))
            },
        ), "Calls and SMS are never started without you pressing the button."),
    )

    fun find(connector: String, action: String): ConnectorAction? =
        all.firstOrNull { it.id == connector }?.actions?.firstOrNull { it.id == action }

    fun catalogue(): String = all.filter { it.actions.isNotEmpty() }.joinToString("; ") { c ->
        "${c.id}: " + c.actions.joinToString(", ") { a -> a.id + if (a.params.isEmpty()) "" else a.params.joinToString(",", "(", ")") }
    }
}
