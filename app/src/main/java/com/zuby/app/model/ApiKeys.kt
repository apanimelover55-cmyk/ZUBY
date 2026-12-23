package com.zuby.app.model

/**
 * Tidies a pasted API key and tells which service it belongs to. A key copied from a web page
 * often carries spaces, a line break, quotes or a "Bearer " in front, and any of those makes
 * the service reject it as missing.
 */
object ApiKeys {
    enum class Kind(val label: String) {
        OPENROUTER("OpenRouter"),
        GOOGLE("Google AI Studio"),
        GROQ("Groq"),
        OPENAI("OpenAI"),
        UNKNOWN("unknown"),
    }

    private val invisible = Regex("[\\s\\u200B-\\u200D\\uFEFF\\u00A0]")

    fun clean(raw: String): String {
        var key = raw.replace(invisible, "")
        key = key.trim('"', '\'', '`', '<', '>')
        if (key.startsWith("Bearer", ignoreCase = true)) key = key.substring("Bearer".length)
        return key.trim('"', '\'', ':', '=')
    }

    /** Google AI Studio keys started with "AIza"; new ones start with "AQ.". */
    fun kind(key: String): Kind = when {
        key.startsWith("sk-or-") -> Kind.OPENROUTER
        key.startsWith("AIza") || key.startsWith("AQ.") -> Kind.GOOGLE
        key.startsWith("gsk_") -> Kind.GROQ
        key.startsWith("sk-") -> Kind.OPENAI
        else -> Kind.UNKNOWN
    }

    private val openRouterShape = Regex("^sk-or-v1-[0-9a-f]{64}$")

    /** An OpenRouter key of the usual length and letters. False suggests it was copied only in part. */
    fun looksWhole(key: String): Boolean = kind(key) != Kind.OPENROUTER || openRouterShape.matches(key)

    /**
     * Safe to show and to log: whether a key is saved and which service it looks like, never any
     * of its characters.
     */
    fun describe(key: String, expected: Kind): String {
        if (key.isEmpty()) return "none saved"
        val kind = kind(key)
        return when {
            kind == expected && (expected != Kind.OPENROUTER || looksWhole(key)) -> "saved"
            kind == expected -> "saved, but shorter or longer than usual"
            kind == Kind.UNKNOWN -> "saved, but it doesn't look like a ${expected.label} key"
            else -> "saved, but it looks like a ${kind.label} key, not ${expected.label}"
        }
    }

    /** True when the saved key is plainly for another service. */
    fun wrongService(key: String, expected: Kind): Boolean = key.isNotEmpty() && kind(key) != expected
}
