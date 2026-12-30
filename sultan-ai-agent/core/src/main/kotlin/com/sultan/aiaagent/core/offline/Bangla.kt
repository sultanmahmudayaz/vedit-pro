package com.sultan.aiaagent.core.offline

/** The letters য় ড় ঢ় can each be typed as one or two code points; matching needs a single form. */
object Bangla {
    fun normalize(s: String): String =
        s.replace("\u09af\u09bc", "\u09df").replace("\u09a1\u09bc", "\u09dc").replace("\u09a2\u09bc", "\u09dd")

    /** A regular expression source that matches either form. */
    fun eitherForm(pattern: String): String = normalize(pattern)
        .replace("\u09df", "(?:\u09df|\u09af\u09bc)").replace("\u09dc", "(?:\u09dc|\u09a1\u09bc)").replace("\u09dd", "(?:\u09dd|\u09a2\u09bc)")
}
