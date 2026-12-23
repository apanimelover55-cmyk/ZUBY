package com.zuby.app.stt.core

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Lets Google's Gemini hear a spoken command, with the user's own free Google AI Studio key.
 *
 * The on-device model is quick but gets an Indian accent and words like "biryani" wrong. Gemini
 * hears the same short recording, gets the on-device guess and the names of the apps on the
 * phone, and writes down what was said. It also says whether the words were meant for the
 * assistant at all, so talk in the room doesn't start a task.
 *
 * Blocking: call it off the main thread.
 */
class GeminiEar(
    private val apiKey: String,
    private val model: String = DEFAULT_MODEL,
    private val url: String = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
    timeoutMs: Long = TIMEOUT_MS,
) {
    /** Why a hearing failed: only a used-up allowance or no internet is a reason to stop asking for a while. */
    enum class Trouble { QUOTA, NETWORK, SLOW, OTHER }

    sealed interface Result {
        data class Heard(val said: String, val forMe: Boolean, val ms: Long) : Result
        data class Failed(val why: String, val kind: Trouble = Trouble.OTHER) : Result
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .build()
    private val baseTimeoutMs = timeoutMs

    fun hear(audio: FloatArray, guess: String, apps: List<String>, englishOnly: Boolean): Result {
        if (apiKey.isBlank()) return Result.Failed("no Google key")
        val started = System.nanoTime()
        val body = JSONObject()
            .put(
                "contents", JSONArray().put(
                    JSONObject().put(
                        "parts", JSONArray()
                            .put(JSONObject().put("text", prompt(guess, apps, englishOnly)))
                            .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/wav").put("data", Base64.getEncoder().encodeToString(wav(audio)))))
                    )
                )
            )
            .put("generationConfig", JSONObject().put("temperature", 0).put("maxOutputTokens", 200).put("responseMimeType", "application/json"))
        // Longer sentences take longer to send and hear: half a second more per second of speech.
        val limit = (baseTimeoutMs + audio.size / 16_000.0 * 500).toLong().coerceAtMost(MAX_TIMEOUT_MS)
        val request = Request.Builder().url(url)
            .header("x-goog-api-key", apiKey)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return try {
            val call = http.newCall(request)
            call.timeout().timeout(limit, TimeUnit.MILLISECONDS)
            call.execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val why = runCatching { JSONObject(text).optJSONObject("error")?.optString("message") }.getOrNull()
                    val kind = if (response.code == 429 || why?.contains("quota", true) == true || why?.contains("exhausted", true) == true) Trouble.QUOTA else Trouble.OTHER
                    return Result.Failed("HTTP ${response.code}${why?.takeIf { it.isNotBlank() }?.let { ": ${it.take(80)}" } ?: ""}", kind)
                }
                parse(text, (System.nanoTime() - started) / 1_000_000)
            }
        } catch (e: java.net.UnknownHostException) {
            Result.Failed("no internet", Trouble.NETWORK)
        } catch (e: java.io.InterruptedIOException) {
            Result.Failed("no answer within ${limit / 1000.0} s", Trouble.SLOW)
        } catch (e: java.net.ConnectException) {
            Result.Failed("couldn't connect", Trouble.NETWORK)
        } catch (e: Exception) {
            Result.Failed(e.message?.take(80) ?: e.javaClass.simpleName)
        }
    }

    companion object {
        /**
         * Whether to stop asking Gemini for a while after a failure. A used-up allowance rests at once;
         * no internet rests after [NETWORK_FAILS_TO_REST] in a row; a slow or odd answer never does,
         * so one slow answer can't leave the user with the on-device model's guesses for minutes.
         */
        fun rests(kind: Trouble, networkFailsInARow: Int): Boolean = when (kind) {
            Trouble.QUOTA -> true
            Trouble.NETWORK -> networkFailsInARow >= NETWORK_FAILS_TO_REST
            Trouble.SLOW, Trouble.OTHER -> false
        }
        const val NETWORK_FAILS_TO_REST = 3
        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
        const val TIMEOUT_MS = 3500L
        const val MAX_TIMEOUT_MS = 6000L
        private const val MAX_APPS = 80

        fun prompt(guess: String, apps: List<String>, englishOnly: Boolean): String = buildString {
            append("The recording is a short voice command spoken to ZUBY, an assistant that works the user's Android phone. ")
            append("The speaker has an Indian accent")
            append(if (englishOnly) " and speaks English. " else " and speaks English, Telugu or a mix of both. ")
            append("A weak on-device recognizer guessed: \"").append(guess.replace("\"", "'")).append("\". It is often wrong; trust what you hear. ")
            if (apps.isNotEmpty()) append("Apps on the phone: ").append(apps.take(MAX_APPS).joinToString(", ")).append(". ")
            append("Write exactly what was said. English words in English letters, Telugu words in Telugu script, app names as listed. ")
            append("Don't answer or carry out the command, only write it down. ")
            append("Set for_me to false when it's talk in the room, a TV, or words not meant for the assistant. ")
            append("Reply with JSON only: {\"said\":\"...\",\"for_me\":true}")
        }

        fun parse(body: String, ms: Long): Result = try {
            val text = JSONObject(body).getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
            val json = JSONObject(text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim())
            Result.Heard(json.optString("said").trim(), json.optBoolean("for_me", true), ms)
        } catch (e: Exception) {
            Result.Failed("couldn't read Gemini's answer")
        }

        /** 16 kHz mono floats to a WAV file (16-bit), the smallest form Gemini takes as is. */
        fun wav(audio: FloatArray): ByteArray {
            val data = ByteBuffer.allocate(audio.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (v in audio) data.putShort((v.coerceIn(-1f, 1f) * 32767).toInt().toShort())
            val pcm = data.array()
            val out = ByteArrayOutputStream(44 + pcm.size)
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
            h.put("data".toByteArray()).putInt(pcm.size)
            out.write(h.array())
            out.write(pcm)
            return out.toByteArray()
        }
    }
}
