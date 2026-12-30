package com.sultan.aiaagent.core.safety

import com.sultan.aiaagent.core.offline.Bangla

enum class Risk { SAFE, CONFIRM, BLOCKED }

data class RiskDecision(val risk: Risk, val reason: String = "") {
    companion object {
        val SAFE = RiskDecision(Risk.SAFE)
        fun confirm(reason: String) = RiskDecision(Risk.CONFIRM, reason)
        fun blocked(reason: String) = RiskDecision(Risk.BLOCKED, reason)
    }
}

/** Decides, independently of the AI model, what an automation step may do. */
object ActionPolicy {
    const val OWN_PACKAGE = "com.sultan.aiaagent"

    private val MONEY_PACKAGES = listOf(
        "com.bkash", "bkash", "nagad", "com.dbbl", "rocket", "upay", "tapnpay", "paypal", "wallet", "payoneer", "wise",
        "bank", "banking", "paytm", "phonepe", "binance", "coinbase", "stripe", "venmo", "cashapp", "squareup.cash",
    )
    private val SYSTEM_PACKAGES = listOf(
        "com.android.settings", "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.packageinstaller", "com.google.android.packageinstaller", "com.miui.securitycenter",
        "com.miui.packageinstaller", "com.android.systemui", "com.android.vending", "com.xiaomi.mipicks",
        "moe.shizuku.privileged.api",
    )

    // Words that make a button consequential, matched as whole words (or anywhere, for Bangla).
    private val ACTION_WORDS = setOf(
        "send", "post", "publish", "share", "tweet", "reply", "comment", "submit", "delete", "remove", "erase", "trash",
        "discard", "uninstall", "pay", "buy", "purchase", "order", "checkout", "transfer", "withdraw", "donate", "subscribe",
        "confirm", "allow", "accept", "agree", "authorize", "grant", "install", "call", "dial", "forward", "block", "report",
        "unfriend", "unfollow", "follow", "like", "react", "logout", "log out", "sign out", "sign in", "log in", "login",
        "reset", "format", "archive", "leave", "exit group", "join", "upload", "save", "done", "ok", "yes", "video call", "voice call",
        "continue", "proceed", "apply", "clear", "turn off", "turn on", "enable", "disable", "book", "schedule",
    )
    private val ACTION_WORDS_BN = listOf(
        "পাঠান", "পাঠাও", "প্রেরণ", "পোস্ট", "শেয়ার", "প্রকাশ", "মুছ", "ডিলিট", "সরান", "পেমেন্ট", "কিনুন", "অর্ডার",
        "নিশ্চিত", "অনুমতি", "সম্মত", "কল", "মন্তব্য", "উত্তর", "ঠিক আছে", "হ্যাঁ", "সংরক্ষণ", "জমা", "আনইনস্টল", "লগ",
    ).map(Bangla::normalize)
    private val SECRET_FIELDS = Regex(
        Bangla.eitherForm("password|passwd|passcode|\\bpin\\b|\\botp\\b|\\bcvv\\b|\\bcvc\\b|card ?number|one[- ]time|verification code|security code|পাসওয়ার্ড|পিন|ওটিপি"),
        RegexOption.IGNORE_CASE,
    )

    fun isMoneyApp(pkg: String) = pkg.lowercase().let { p -> MONEY_PACKAGES.any { p.contains(it) } }

    /** Rules shared by every interaction with a foreign app. Null means no app-level objection. */
    private fun app(pkg: String): RiskDecision? = when {
        pkg.isBlank() -> RiskDecision.blocked("The app on screen could not be identified")
        // Prevents the agent from approving its own requests or changing its own safety settings.
        pkg.startsWith(OWN_PACKAGE) -> RiskDecision.blocked("The agent may not operate its own screens")
        isMoneyApp(pkg) -> RiskDecision.blocked("Banking and payment apps cannot be automated")
        else -> null
    }

    fun canRead(pkg: String): RiskDecision = app(pkg) ?: RiskDecision.SAFE

    fun click(pkg: String, label: String, isPassword: Boolean = false): RiskDecision {
        app(pkg)?.let { return it }
        if (isPassword) return RiskDecision.blocked("Password fields cannot be automated")
        if (SYSTEM_PACKAGES.any { pkg == it }) return RiskDecision.confirm("Changes a system screen")
        val text = Bangla.normalize(label.trim())
        if (text.isEmpty()) return RiskDecision.confirm("The button has no readable name")
        val words = " " + text.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim() + " "
        // Long text is content (a chat row, an e-mail), not a command button.
        if (words.length <= 42 && ACTION_WORDS.any { words.contains(" $it ") }) return RiskDecision.confirm("“$text” may have a lasting effect")
        if (words.length <= 42 && ACTION_WORDS_BN.any { text.contains(it) }) return RiskDecision.confirm("“$text” may have a lasting effect")
        return RiskDecision.SAFE
    }

    fun typeText(pkg: String, fieldLabel: String, isPassword: Boolean, text: String): RiskDecision {
        app(pkg)?.let { return it }
        if (isPassword || SECRET_FIELDS.containsMatchIn(fieldLabel)) return RiskDecision.blocked("Password, PIN and OTP fields cannot be filled")
        if (SensitiveText.containsSecret(text)) return RiskDecision.blocked("The text looks like a password, OTP or card number")
        // Some apps act on a line break as "send".
        if (text.contains('\n')) return RiskDecision.confirm("Text with line breaks can submit a form in some apps")
        return RiskDecision.SAFE
    }

    fun submit(pkg: String) = app(pkg) ?: RiskDecision.confirm("Submits what is typed in the current field")

    /** A blind tap cannot be judged by its label. */
    fun tapCoordinates(pkg: String) = app(pkg) ?: RiskDecision.confirm("Taps a screen position that has no readable button")

    fun gesture(pkg: String) = app(pkg) ?: RiskDecision.SAFE

    /** Once the agent has read content written by others, links may carry that data out, so they need a look. */
    fun openUrl(url: String, readUntrusted: Boolean): RiskDecision {
        val scheme = url.substringBefore(':', "").lowercase()
        return when {
            scheme !in setOf("http", "https") -> RiskDecision.blocked("Only web links can be opened")
            readUntrusted -> RiskDecision.confirm("Opens a link after reading other apps' content")
            else -> RiskDecision.SAFE
        }
    }
}

/** Keeps credentials, OTPs and card numbers out of memory, history and logs. */
object SensitiveText {
    private val LABELLED = Regex(
        Bangla.eitherForm("(password|passwd|passcode|পাসওয়ার্ড|\\bpin\\b|পিন|\\botp\\b|ওটিপি|one[- ]time (?:code|password)|verification code|security code|\\bcvv\\b|\\bcvc\\b)" +
            "(\\s*(?:is|হলো|হল|:|=|-|–)*\\s*)([^\\s,;।]{3,})"),
        RegexOption.IGNORE_CASE,
    )
    private val CODE_BEFORE = Regex("\\b\\d{4,8}\\b(?=[^\\n]{0,40}\\b(?:otp|verification code|one[- ]time|security code)\\b)", RegexOption.IGNORE_CASE)
    // "Your code is 123 456", "G-123456 is your WhatsApp code", "আপনার কোড ১২৩৪৫৬"; a postal or country code is not a secret.
    private const val OTHER_CODES = "(?<!postal )(?<!post )(?<!zip )(?<!area )(?<!country )(?<!branch )(?<!পোস্ট )(?<!পোস্টাল )"
    private const val DIGITS = "(?:[A-Z]-)?(?:\\p{Nd}{4,8}|\\p{Nd}{3}[ -]\\p{Nd}{3})(?!\\p{Nd})"
    private val CODE_AFTER = Regex("($OTHER_CODES(?:\\bcode|কোড)(?:টি|টা)?[^\\n\\p{Nd}.।]{0,25})$DIGITS", RegexOption.IGNORE_CASE)
    private val CODE_THEN_NAME = Regex("(?<!\\p{Nd})$DIGITS(?=\\s*(?:is|হলো|হল|:|-|–)?\\s*(?:your|the|আপনার|তোমার)\\s[^\\n.।]{0,40}(?:\\bcode\\b|কোড))", RegexOption.IGNORE_CASE)
    private val API_KEY = Regex("\\b(?:sk-[A-Za-z0-9_-]{16,}|AIza[0-9A-Za-z_-]{30,}|gh[pousr]_[A-Za-z0-9]{30,}|xox[abp]-[A-Za-z0-9-]{10,})")
    private val CARD = Regex("\\b\\d(?:[ -]?\\d){12,18}\\b")
    private val FILLER = setOf("is", "হলো", "হল", "the", "field", "for", "and", "reset", "manager", "change", "protected")

    fun containsSecret(text: String) = redact(text) != text

    fun redact(text: String): String = text
        .replace(API_KEY, "[key removed]")
        .replace(CARD) { m -> if (luhn(m.value.filter(Char::isDigit))) "[card number removed]" else m.value }
        .replace(CODE_BEFORE, "[code removed]")
        .replace(CODE_AFTER, "$1[code removed]")
        .replace(CODE_THEN_NAME, "[code removed]")
        .replace(LABELLED) { m ->
            val value = m.groupValues[3]
            // "password reset" is ordinary prose; "password: reset123" is not.
            val prose = value.lowercase().trimEnd('.', '?', '!') in FILLER ||
                (m.groupValues[2].isBlank() && value.all { it.isLetter() || !it.isLetterOrDigit() })
            if (prose) m.value else m.groupValues[1] + m.groupValues[2] + "[removed]"
        }

    private fun luhn(d: String): Boolean = d.length in 13..19 && d.reversed().mapIndexed { i, c ->
        val n = c - '0'
        if (i % 2 == 1) (n * 2).let { if (it > 9) it - 9 else it } else n
    }.sum() % 10 == 0
}

/** Optional Shizuku operations. Only these fixed commands exist; nothing from the model reaches a shell. */
object ShizukuCommands {
    private val PKG = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    val OPERATIONS = listOf("wifi_on", "wifi_off", "data_on", "data_off", "dark_mode_on", "dark_mode_off", "brightness", "force_stop")

    fun build(operation: String, value: String?): List<String>? = when (operation) {
        "wifi_on" -> listOf("svc", "wifi", "enable")
        "wifi_off" -> listOf("svc", "wifi", "disable")
        "data_on" -> listOf("svc", "data", "enable")
        "data_off" -> listOf("svc", "data", "disable")
        "dark_mode_on" -> listOf("cmd", "uimode", "night", "yes")
        "dark_mode_off" -> listOf("cmd", "uimode", "night", "no")
        "brightness" -> value?.trim()?.toIntOrNull()?.takeIf { it in 1..100 }
            ?.let { listOf("settings", "put", "system", "screen_brightness", (it * 255 / 100).coerceAtLeast(1).toString()) }
        "force_stop" -> value?.trim()?.takeIf { PKG.matches(it) && !it.startsWith(ActionPolicy.OWN_PACKAGE) }
            ?.let { listOf("am", "force-stop", it) }
        else -> null
    }

    /** Second check inside the privileged process: the exact argument list must be one this class can build. */
    fun isAllowed(cmd: List<String>): Boolean = when {
        cmd.size == 5 && cmd.take(4) == listOf("settings", "put", "system", "screen_brightness") -> cmd[4].toIntOrNull() in 1..255
        cmd.size == 3 && cmd.take(2) == listOf("am", "force-stop") -> build("force_stop", cmd[2]) == cmd
        else -> OPERATIONS.any { it != "brightness" && it != "force_stop" && build(it, null) == cmd }
    }
}
