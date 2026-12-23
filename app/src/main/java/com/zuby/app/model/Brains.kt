package com.zuby.app.model

/**
 * Which models think, in which order. The user's own OpenRouter models come first: their main
 * model, then their backup. Google's free model thinks only when there is no OpenRouter key, or as
 * the backup when no OpenRouter backup is set. A saved Google key is also used for hearing.
 */
object Brains {
    data class Brain(val model: String, val provider: Provider)
    data class Pick(val main: Brain, val backup: Brain?, val race: Boolean)

    fun pick(openRouterKey: String, freeKey: String, primary: String, fallback: String, freeModel: String): Pick? {
        val free = if (freeKey.isBlank()) null else Brain(freeModel, Provider.GEMINI)
        if (openRouterKey.isBlank()) return free?.let { Pick(it, null, race = false) }
        val main = Brain(primary, Provider.OPENROUTER)
        val backup = if (fallback.isBlank() || fallback == primary) free else Brain(fallback, Provider.OPENROUTER)
        return Pick(main, backup, race = false)
    }
}
