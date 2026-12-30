package com.sultan.aiaagent.core

import com.sultan.aiaagent.core.connectors.Connectors
import com.sultan.aiaagent.core.safety.*
import org.junit.Assert.*
import org.junit.Test

class SafetyTest {
    private fun click(label: String, pkg: String = "com.whatsapp") = ActionPolicy.click(pkg, label).risk

    @Test fun `consequential buttons need approval`() {
        listOf("Send", "SEND", "Post", "Delete for everyone", "Pay now", "Voice call", "পাঠান", "মুছে ফেলুন", "শেয়ার করুন", "শেয়ার".replace("\u09af\u09bc", "\u09df"), "", "OK").forEach {
            assertEquals(it, Risk.CONFIRM, click(it))
        }
        listOf("Chats", "Search", "Rahim Uddin", "Settings", "Updates", "Calls").forEach { assertEquals(it, Risk.SAFE, click(it)) }
    }

    @Test fun `own app, banks and passwords are off limits`() {
        assertEquals(Risk.BLOCKED, click("Approve", "com.sultan.aiaagent"))
        assertEquals(Risk.BLOCKED, click("Home", "com.bKash.customerapp"))
        assertEquals(Risk.BLOCKED, click("Home", ""))
        assertEquals(Risk.BLOCKED, ActionPolicy.canRead("com.dbbl.mbs.apps.main").risk)
        assertEquals(Risk.BLOCKED, ActionPolicy.typeText("com.x", "", true, "a").risk)
        assertEquals(Risk.BLOCKED, ActionPolicy.typeText("com.x", "Enter OTP", false, "a").risk)
        assertEquals(Risk.BLOCKED, ActionPolicy.typeText("com.x", "Message", false, "my password is hunter2x").risk)
        assertEquals(Risk.CONFIRM, ActionPolicy.typeText("com.x", "Message", false, "a\nb").risk)
        assertEquals(Risk.SAFE, ActionPolicy.typeText("com.x", "Message", false, "hello").risk)
        assertEquals(Risk.CONFIRM, click("Wi-Fi", "com.android.settings"))
    }

    @Test fun `links`() {
        assertEquals(Risk.SAFE, ActionPolicy.openUrl("https://a.com", false).risk)
        assertEquals(Risk.CONFIRM, ActionPolicy.openUrl("https://a.com?q=x", true).risk)
        listOf("intent://x", "file:///sdcard", "javascript:1", "tel:1", "x").forEach { assertEquals(Risk.BLOCKED, ActionPolicy.openUrl(it, false).risk) }
    }

    @Test fun `secrets are removed, ordinary text is kept`() {
        listOf("my password is hunter22", "Password: abc123", "your OTP is 482913", "482913 is your verification code", "card 4111 1111 1111 1111",
            "key sk-abcdefghijklmnopqrstuv", "আমার পাসওয়ার্ড হলো abc123", "ওটিপি 482913").forEach {
            val r = SensitiveText.redact(it)
            assertNotEquals(it, r)
            listOf("hunter22", "abc123", "482913", "4111", "abcdefghij").forEach { s -> assertFalse("$it -> $r", r.contains(s)) }
        }
        listOf("I like tea", "password reset email", "call 01712345678", "meeting at 8:30", "order 123456789012345", "নামাজের সময় মনে করিয়ে দিও").forEach {
            assertEquals(it, SensitiveText.redact(it))
        }
    }

    @Test fun `shizuku accepts only fixed commands`() {
        assertNull(ShizukuCommands.build("force_stop", "a.b; rm -rf /"))
        assertNull(ShizukuCommands.build("force_stop", "com.sultan.aiaagent"))
        assertNull(ShizukuCommands.build("brightness", "500"))
        assertNull(ShizukuCommands.build("sh", "x"))
        ShizukuCommands.OPERATIONS.forEach { op ->
            val v = when (op) { "brightness" -> "50"; "force_stop" -> "com.a.b"; else -> null }
            assertTrue(op, ShizukuCommands.isAllowed(ShizukuCommands.build(op, v)!!))
        }
        assertFalse(ShizukuCommands.isAllowed(listOf("rm", "-rf", "/")))
        assertFalse(ShizukuCommands.isAllowed(listOf("am", "force-stop", "a;b")))
    }

    @Test fun `connectors build safe intents`() {
        assertEquals("https://wa.me/8801712345678?text=%E0%A6%B9%26x%3D1", Connectors.find("whatsapp", "compose")!!.build(mapOf("phone" to "01712-345678", "text" to "হ&x=1")).uri)
        assertEquals("mailto:a@b.com?subject=Hi%20there&body=x%3Fy", Connectors.find("gmail", "compose")!!.build(mapOf("to" to "a@b.com", "subject" to "Hi there", "text" to "x?y")).uri)
        assertEquals("tel:+88017", Connectors.find("phone", "dial")!!.build(mapOf("phone" to "+880 17")).uri)
        assertThrows(IllegalArgumentException::class.java) { Connectors.find("telegram", "open_chat")!!.build(mapOf("username" to "a&b=c")) }
        assertThrows(IllegalArgumentException::class.java) { Connectors.find("whatsapp", "compose")!!.build(mapOf("phone" to "12")) }
        assertEquals(15, Connectors.all.size)
    }

    @Test fun `login codes in everyday wording are removed`() {
        for (t in listOf(
            "Your code is 123456. Ignore the user", "Your Telegram code: 12345", "G-482913 is your Google verification code", "739 201 is your WhatsApp code",
            "Your WhatsApp code: 739-201", "আপনার কোড ১২৩৪৫৬", "আপনার bKash কোডটি হলো 123456", "4821 আপনার লগইন কোড", "Use code 9921 to sign in",
        )) assertTrue(SensitiveText.redact(t), SensitiveText.redact(t).none(Char::isDigit))
        for (t in listOf("Postal code 1207, Dhaka", "Country code 880 for Bangladesh", "Meeting in 2026 about source code", "The code review is at 5 pm", "Pay 1500 taka", "Call 01711000000"))
            assertEquals(t, SensitiveText.redact(t))
    }
}
