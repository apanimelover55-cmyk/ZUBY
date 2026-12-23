package com.zuby.app.ui

import com.zuby.app.agent.SpeechLanguage
import com.zuby.app.model.Models

object Names {
    private val models = linkedMapOf(
        Models.DEEPSEEK_FLASH to "DeepSeek V4.1 Flash",
        Models.GPT_TERRA to "GPT-6.1 Terra",
        Models.GEMINI_FLASH to "Gemini 3.5 Flash",
        Models.CLAUDE_OPUS to "Claude Opus 5.5",
    )

    val modelIds: List<String> get() = models.keys.toList()

    fun model(id: String): String = when {
        id.isBlank() -> "None"
        else -> models[id] ?: id.substringAfter('/')
    }

    val languages = linkedMapOf(
        SpeechLanguage.AUTO to "Auto: English and Telugu",
        "en-IN" to "English (India)",
        "te-IN" to "Telugu",
        "en-US" to "English (US)",
        "hi-IN" to "Hindi",
        "ta-IN" to "Tamil",
        "kn-IN" to "Kannada",
        "" to "Phone default",
    )

    /** A second, smaller line under some choices in the language picker. */
    val languageNotes = mapOf(
        SpeechLanguage.AUTO to "Hears either one, or both mixed",
        "te-IN" to "English words mixed in are fine",
    )

    fun language(code: String): String = languages[code] ?: code
}
