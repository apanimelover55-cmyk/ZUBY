package com.zuby.app.agent

/**
 * Matches a spoken wake word/phrase ("zuby", "hey zuby", or a user-customized phrase) and
 * extracts any command spoken immediately after it in the same utterance.
 */
object WakeWord {
    private val defaultPhrases = listOf(
        "hey zuby", "hi zuby", "ok zuby", "okay zuby", "zuby",
        // Common on-device recognizer phonetic spellings.
        "hey zooby", "hey zubi", "zooby", "zubi",
        "hey subi", "hey ruby", "hey juvy", "hey zubie", "zubie",
    )

    private val leadingFillers = setOf("hey", "hi", "ok", "okay", "yo", "please")

    fun normalizedPhrases(customPhrase: String): List<List<String>> {
        val list = mutableListOf<List<String>>()
        val custom = Words.of(customPhrase)
        if (custom.isNotEmpty()) {
            list.add(custom)
            if (custom.size > 1 && custom.first() in leadingFillers) {
                val bare = custom.drop(1)
                if (bare.isNotEmpty()) list.add(bare)
            }
        }
        for (p in defaultPhrases) {
            list.add(Words.of(p))
        }
        return list.distinct().sortedByDescending { it.size }
    }

    /** True when [text] contains the configured wake phrase or a default "zuby" phrase. */
    fun matches(text: String, customPhrase: String = "hey zuby"): Boolean {
        val words = Words.of(text)
        if (words.isEmpty()) return false
        return normalizedPhrases(customPhrase).any { Words.containsPhrase(words, it) }
    }

    /**
     * Strips everything up to and including the matched wake phrase from [text].
     * Returns empty string when the user only said the wake phrase with no command yet.
     */
    fun stripCommand(text: String, customPhrase: String = "hey zuby"): String {
        val rawTokens = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val wordTokens = rawTokens.map { Words.of(it).firstOrNull().orEmpty() }
        if (wordTokens.isEmpty()) return ""
        for (phrase in normalizedPhrases(customPhrase)) {
            if (phrase.size > wordTokens.size) continue
            for (i in 0..wordTokens.size - phrase.size) {
                if (wordTokens.subList(i, i + phrase.size) == phrase) {
                    val rest = rawTokens.drop(i + phrase.size).joinToString(" ").trim()
                    return rest.trimStart(',', '.', '!', '?', ':', ';', '-', ' ')
                }
            }
        }
        return ""
    }
}
