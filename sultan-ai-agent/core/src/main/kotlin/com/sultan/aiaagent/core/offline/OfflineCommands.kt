package com.sultan.aiaagent.core.offline

import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** A simple command understood without any AI model. */
sealed interface OfflineCommand {
    data class OpenApp(val name: String) : OfflineCommand
    data class OpenUrl(val url: String) : OfflineCommand
    data class Reminder(val text: String, val at: LocalDateTime) : OfflineCommand
    data class Flashlight(val on: Boolean) : OfflineCommand
    data class Navigate(val action: String) : OfflineCommand
    data object ReadScreen : OfflineCommand
}

/** Rule-based parser for Bangla, English and Banglish. Returns null when it is not certain. */
object OfflineCommands {
    private val OPEN_AFTER = Regex(Bangla.normalize("^(.+?)(?:\\s*(?:টা|টি|ta|ti))?\\s+(?:খোলো|খোল|খুলো|খুলুন|খুলে দাও|চালু করো|ওপেন করো|kholo|khulo|khulun|khule dao|open koro|chalu koro|open)$"))
    private val OPEN_BEFORE = Regex("^(?:please\\s+)?(?:open|launch|start|run)\\s+(?:the\\s+)?(.+?)(?:\\s+app)?$")
    private val URL = Regex("^(?:https?://)?(?:[a-z0-9-]+\\.)+[a-z]{2,}(?:/\\S*)?$")
    private val MULTI = Regex(Bangla.normalize("[,;।]|\\b(?:and|then|ar|ebong|tarpor|and then)\\b|(?:^|\\s)(?:এবং|আর|তারপর|ও)(?:\\s|$)"))
    private val REMIND = Regex(Bangla.normalize("remind me|reminder|মনে করিয়ে|মনে করিয়ে|রিমাইন্ডার|mone kori[ey]e?"))
    private val READ = listOf("read screen", "read the screen", "read what is on my screen", "স্ক্রিন পড়ো", "স্ক্রিনে কী আছে পড়ো", "স্ক্রিনে কি আছে পড়ো", "screen poro", "screen e ki ache poro").map(Bangla::normalize)
    private val NAV = mapOf(
        "back" to "back", "go back" to "back", "পেছনে যাও" to "back", "পিছনে যাও" to "back", "ব্যাক" to "back", "pichone jao" to "back",
        "home" to "home", "go home" to "home", "হোমে যাও" to "home", "home e jao" to "home", "হোম স্ক্রিন" to "home",
        "recent apps" to "recents", "recents" to "recents", "show notifications" to "notifications",
        "notifications" to "notifications", "নোটিফিকেশন দেখাও" to "notifications", "notification dekhao" to "notifications",
    )

    fun parse(input: String, now: LocalDateTime): OfflineCommand? {
        val text = normalize(input)
        if (text.isEmpty() || text.length > 200) return null
        reminder(text, now)?.let { return it }
        NAV[text]?.let { return OfflineCommand.Navigate(it) }
        flashlight(text)?.let { return it }
        if (text in READ) return OfflineCommand.ReadScreen
        // Compound requests need a planner.
        val target = (OPEN_BEFORE.find(text) ?: OPEN_AFTER.find(text))?.groupValues?.get(1)?.trim() ?: return null
        if (URL.matches(target)) return OfflineCommand.OpenUrl(if (target.startsWith("http")) target else "https://$target")
        if (MULTI.containsMatchIn(target) || target.split(' ').size > 4) return null
        return OfflineCommand.OpenApp(target)
    }

    private fun flashlight(t: String): OfflineCommand? {
        if (listOf("flashlight", "torch", "টর্চ", "ফ্ল্যাশলাইট").none { t.contains(it) } || t.split(' ').size > 6) return null
        val off = listOf(" off", "বন্ধ", "bondho", "nibhao", "নেভাও").any { t.contains(it) }
        val on = listOf(" on", "চালু", "জ্বালাও", "chalu", "jalao").any { t.contains(it) }
        return if (off != on) OfflineCommand.Flashlight(on) else null
    }

    private fun reminder(t: String, now: LocalDateTime): OfflineCommand? {
        if (!REMIND.containsMatchIn(t)) return null
        val at = TimeParser.parse(t, now) ?: return null
        val body = TimeParser.strip(t).replace(REMIND, " ")
            .replace(Regex(Bangla.normalize("(?:^|\\s)(?:আমাকে|আমায়|দিও|দাও|দিবে|দিয়ো|দিয়ো|দেবেন|amake|dio|dibe|diyo|dao|please|set a|set|a|to|that|me|যে|je|সেট করো)(?=\\s|$)")), " ")
            .replace(Regex("\\s+"), " ").trim()
        return OfflineCommand.Reminder(body, at)
    }

    /** Lower case, ASCII digits, and "Chrome-এ" style case endings and final punctuation removed. */
    fun normalize(s: String): String = s.trim().lowercase()
        .map { if (it in '০'..'৯') '0' + (it - '০') else it }.joinToString("")
        .let(Bangla::normalize)
        .trimEnd('।', '.', '!', '?', ' ').replace(Regex("\\s+"), " ")
}

object TimeParser {
    private const val PART = "(?:in the )?(morning|afternoon|evening|night|noon|ভোর|সকাল|দুপুর|বিকাল|বিকেল|সন্ধ্যা|রাত|bhor|shokal|sokal|dupur|bikal|bikel|sondha|shondha|raat|rat)(?:ে|e)?"
    private val RELATIVE = Regex(Bangla.normalize("(?:in |after )?(\\d{1,4})\\s*(minutes?|mins?|hours?|hrs?|days?|মিনিট|ঘণ্টা|ঘন্টা|দিন|ghonta|ghanta|din)\\s*(?:পরে|পর|later|por(?:e)?|from now)?"))
    private val CLOCK = Regex(Bangla.normalize("(?:$PART\\s*)?(?:at\\s*)?(\\d{1,2})(?:[:.](\\d{2}))?\\s*(am\\b|pm\\b|a\\.m|p\\.m|o'clock|টায়|টার|টা|tay|tai|ta\\b)?(?:\\s*$PART)?"))
    private val DAY = Regex(Bangla.normalize("(?:^|\\s)(day after tomorrow|tomorrow|today|tonight|আগামীকাল|আগামিকাল|কালকে|কাল|আজকে|আজ|পরশু|agamikal|kalke|kal|ajke|aj|porshu)(?=\\s|$)"))
    private val WEEKDAYS = mapOf(
        "monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY, "wednesday" to DayOfWeek.WEDNESDAY, "thursday" to DayOfWeek.THURSDAY,
        "friday" to DayOfWeek.FRIDAY, "saturday" to DayOfWeek.SATURDAY, "sunday" to DayOfWeek.SUNDAY,
        "সোমবার" to DayOfWeek.MONDAY, "মঙ্গলবার" to DayOfWeek.TUESDAY, "বুধবার" to DayOfWeek.WEDNESDAY, "বৃহস্পতিবার" to DayOfWeek.THURSDAY,
        "শুক্রবার" to DayOfWeek.FRIDAY, "শনিবার" to DayOfWeek.SATURDAY, "রবিবার" to DayOfWeek.SUNDAY,
    )

    /** [t] must be normalised. Null when no unambiguous future time is present. */
    fun parse(t: String, now: LocalDateTime): LocalDateTime? {
        relative(t)?.let { m ->
            val n = m.groupValues[1].toLong()
            val unit = m.groupValues[2]
            val d = when {
                unit.startsWith("m") || unit == "মিনিট" -> Duration.ofMinutes(n)
                unit.startsWith("d") || unit == "দিন" -> Duration.ofDays(n)
                else -> Duration.ofHours(n)
            }
            return if (n > 0) now.plus(d) else null
        }
        val clock = clock(t) ?: return null
        var hour = clock.groupValues[2].toInt()
        val minute = clock.groupValues[3].ifEmpty { "0" }.toInt()
        val suffix = clock.groupValues[4]
        val part = clock.groupValues[1].ifEmpty { clock.groupValues[5] }
        if (hour > 23 || minute > 59) return null
        var fixed = hour > 12 || hour == 0
        if (hour <= 12) when {
            suffix.startsWith("a") -> { hour %= 12; fixed = true }
            suffix.startsWith("p") -> { hour = hour % 12 + 12; fixed = true }
            part.isNotEmpty() -> { hour = resolve(hour, part); fixed = true }
        }
        val dayWord = DAY.find(t)?.groupValues?.get(1)
        if (!fixed && dayWord == "tonight" && hour < 12) { hour += 12; fixed = true }
        val weekday = WEEKDAYS.entries.firstOrNull { t.contains(it.key) }?.value
        val date: LocalDate? = when (dayWord) {
            "tomorrow", "আগামীকাল", "আগামিকাল", "কালকে", "কাল", "agamikal", "kalke", "kal" -> now.toLocalDate().plusDays(1)
            "day after tomorrow", "পরশু", "porshu" -> now.toLocalDate().plusDays(2)
            "today", "tonight", "আজ", "আজকে", "aj", "ajke" -> now.toLocalDate()
            else -> weekday?.let { w ->
                val ahead = (w.value - now.dayOfWeek.value + 7) % 7
                now.toLocalDate().plusDays(if (ahead == 0) 7 else ahead.toLong())
            }
        }
        val time = LocalTime.of(hour, minute)
        if (date != null) {
            var at = date.atTime(time)
            // "today at 5" said at 14:00 means 17:00.
            if (!at.isAfter(now) && !fixed && hour < 12) at = at.plusHours(12)
            return at.takeIf { it.isAfter(now) }
        }
        var at = now.toLocalDate().atTime(time)
        if (!at.isAfter(now) && !fixed && hour < 12 && at.plusHours(12).isAfter(now)) at = at.plusHours(12)
        return if (at.isAfter(now)) at else now.toLocalDate().plusDays(1).atTime(time)
    }

    fun strip(t: String): String {
        var s = t
        relative(s)?.let { s = s.replaceRange(it.range, " ") } ?: clock(s)?.let { s = s.replaceRange(it.range, " ") }
        s = DAY.replace(s, " ")
        WEEKDAYS.keys.forEach { s = s.replace(Regex("(?:on )?$it"), " ") }
        return s
    }

    private fun relative(t: String) = RELATIVE.findAll(t).firstOrNull { m ->
        m.value.startsWith("in ") || m.value.startsWith("after ") || Regex("(?:পরে|পর|later|pore?|from now)$").containsMatchIn(m.value)
    }

    /** A bare number is not a time ("buy 3 eggs"); it needs a marker. */
    private fun clock(t: String) = CLOCK.findAll(t).firstOrNull { m ->
        m.groupValues[1].isNotEmpty() || m.groupValues[3].isNotEmpty() || m.groupValues[4].isNotEmpty() ||
            m.groupValues[5].isNotEmpty() || Regex("\\bat\\s*\\d").containsMatchIn(m.value)
    }

    private fun resolve(h: Int, part: String): Int = when (part) {
        "morning", "ভোর", "সকাল", "bhor", "shokal", "sokal" -> h % 12
        "noon", "দুপুর", "dupur" -> if (h in 10..12) h else h + 12
        "night", "রাত", "raat", "rat" -> if (h == 12) 0 else if (h < 5) h else h + 12
        else -> if (h == 12) 12 else h + 12
    }
}
