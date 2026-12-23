package com.zuby.app.agent

/**
 * Reads a short spoken or typed answer to "Should I?": yes, no, or neither. Anything longer
 * than a few words is a new instruction, not an answer.
 */
object Consent {
    enum class Answer { YES, NO }

    private const val MAX_WORDS = 5

    private val fillers = setOf("please", "hey", "um", "uh", "zuby", "bro", "ra", "andi", "just")

    private val yes = phrases(
        "yes", "yeah", "yep", "yup", "ya", "yea", "sure", "ok", "okay", "confirm", "confirmed", "correct",
        "do it", "go ahead", "go for it", "yes do it", "send it", "yes send", "yes send it", "ok send it",
        "okay send it", "call them", "yes call", "yes call them", "post it", "yes post", "yes post it",
        "delete it", "yes delete", "yes delete it", "remember it", "yes remember", "of course", "alright", "all right",
        // Telugu, written loosely in Latin letters.
        "avunu", "sare", "ha", "haa", "haan", "ok cheyi", "cheyi", "chey", "pampu", "pampinchu", "pampey",
        "avunu pampu", "sare pampu", "call cheyi", "avunu cheyi", "sare cheyi", "gurtu pettuko",
    )

    private val no = phrases(
        "no", "nope", "nah", "no no", "don't", "dont", "do not", "don't send", "dont send", "don't do it",
        "dont do it", "not now", "no thanks", "no thank you", "cancel", "cancel it", "stop", "never mind",
        "nevermind", "wait no", "not that", "don't call", "dont call", "don't post", "dont post", "forget it",
        // Telugu.
        "vadu", "vaddu", "kadu", "ledu", "apu", "agu", "vadu vadu", "pampaku", "pampakandi", "cheyaku",
    )

    /** Words that answer yes even with a few more words after them. "Ok" alone is too loose for that. */
    private val leadingYes = phrases("yes", "yeah", "yep", "yup", "sure", "avunu", "sare", "haan")

    private fun phrases(vararg all: String): Set<String> = all.map { p -> Telugu.words(p).joinToString(" ") }.toSet()

    fun parse(text: String): Answer? {
        val words = Telugu.words(text).filter { it !in fillers }
        if (words.isEmpty() || words.size > MAX_WORDS) return null
        val said = words.joinToString(" ")
        if (said in no) return Answer.NO
        if (said in yes) return Answer.YES
        // "No, wait" or "yes, send it to her" still lead with the answer.
        val first = words.first()
        if (first in no && words.size <= 3) return Answer.NO
        if (first in leadingYes && words.size <= 4 && words.none { it in no }) return Answer.YES
        return null
    }
}
