package com.zuby.app.model

import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class PlannerException(message: String) : Exception(message)

interface Planner {
    val name: String
    suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit)

    /** Opens the connection ahead of the first request, so that request doesn't wait for it. */
    suspend fun warm() {}
}

object Models {
    const val GEMINI_FLASH = "google/gemini-3.5-flash"
    const val GPT_TERRA = "openai/gpt-6.1-terra"
    const val DEEPSEEK_FLASH = "deepseek/deepseek-v4.1-flash-1214"
    const val CLAUDE_OPUS = "anthropic/claude-opus-5.5"

    const val DEFAULT_MAIN = DEEPSEEK_FLASH
    const val DEFAULT_BACKUP = GPT_TERRA

    val choices = listOf(DEEPSEEK_FLASH, GPT_TERRA, GEMINI_FLASH, CLAUDE_OPUS)

    /** The free brain's default: Google's Flash-Lite, the free tier with the most requests a day. */
    const val FREE_GEMINI = "gemini-3.5-flash-lite"
}

/** Where a planner's requests go. Both speak the same OpenAI-style chat API. */
enum class Provider(val label: String, val url: String, val warmUrl: String) {
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1/chat/completions", "https://openrouter.ai/api/v1/models"),
    /** Google AI Studio's free tier, with the user's own free key. */
    GEMINI(
        "Google AI Studio",
        "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
        "https://generativelanguage.googleapis.com/v1beta/openai/models",
    ),
}

class OpenRouterPlanner(
    private val modelId: String,
    apiKey: String,
    private val provider: Provider = Provider.OPENROUTER,
    /** Only for tests: send requests here instead of the provider's address. */
    private val urlOverride: String? = null,
) : Planner {
    private val apiKey = ApiKeys.clean(apiKey)
    override val name: String = modelId.substringAfter('/')

    private var sendsImages = true

    /** Google's own key header, used when its Bearer form of the key is turned down. */
    private var googleHeader = false

    private class Retryable(message: String) : Exception(message)

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    override suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit) {
        var produced = false
        val counting: suspend (Move) -> Unit = { produced = true; onMove(it) }
        for (n in 1..3) {
            try {
                attempt(request, counting)
                return
            } catch (e: Retryable) {
                if (produced || n == 3) throw PlannerException(e.message ?: "$name failed")
                delay(400L * n)
            }
        }
    }

    private suspend fun attempt(request: PlanRequest, onMove: suspend (Move) -> Unit) {
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", Brief.user(request)))
        request.screen.jpeg?.takeIf { sendsImages }?.let {
            val url = "data:image/jpeg;base64," + Base64.encodeToString(it, Base64.NO_WRAP)
            content.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", url)))
        }
        val body = JSONObject()
            .put("model", modelId)
            .put("stream", true)
            .put("max_tokens", 400)
            .put("temperature", 0)
            .put(
                "messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", Brief.system))
                    .put(JSONObject().put("role", "user").put("content", content))
            )
        when (provider) {
            Provider.OPENROUTER -> body
                .put("provider", JSONObject().put("sort", "latency"))
                .put("reasoning", JSONObject().put("effort", "low").put("exclude", true))
            // As little thinking as the model allows: phone steps need speed, not long reasoning.
            Provider.GEMINI -> body.put("reasoning_effort", "minimal")
        }

        val builder = Request.Builder()
            .url(urlOverride ?: provider.url)
            .header("Accept", "text/event-stream")
        if (googleHeader) builder.header("x-goog-api-key", apiKey) else builder.header("Authorization", "Bearer $apiKey")
        if (provider == Provider.OPENROUTER) {
            builder.header("HTTP-Referer", "https://github.com/apanimelover55-cmyk/ZUBY")
                .header("X-Title", "ZUBY")
        }
        val call = http.newCall(
            builder.post(body.toString().toRequestBody("application/json".toMediaType())).build()
        )
        val cancelHook = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
        val stream = MoveStream()
        try {
            withContext(Dispatchers.IO) {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        val why = reason(response.body?.string())
                        val code = response.code
                        if (sendsImages && code == 413) {
                            sendsImages = false
                            throw Retryable("$name: request too large, retrying without the screenshot")
                        }
                        if (code == 429 && provider != Provider.OPENROUTER) {
                            // A free tier's per-minute or daily limit: waiting a second won't help.
                            val wait = response.header("Retry-After")?.toLongOrNull()
                            throw PlannerException(freeLimit(provider, name, wait))
                        }
                        if (sendsImages && (code == 400 || code == 404) && why.contains("image", ignoreCase = true)) {
                            sendsImages = false
                            throw Retryable("$name: doesn't accept screenshots, retrying with text only")
                        }
                        if (provider == Provider.GEMINI && !googleHeader && code in listOf(400, 401, 403) &&
                            !why.contains("image", ignoreCase = true)
                        ) {
                            googleHeader = true
                            throw Retryable("$name: trying Google's own key header")
                        }
                        if (code == 402) throw PlannerException(creditProblem(name, why))
                        if (code == 401 || code == 403) throw PlannerException(keyProblem(provider, name, code, why))
                        if (code == 408 || code == 429 || code >= 500) throw Retryable("$name: HTTP $code $why".trim())
                        throw PlannerException("$name: HTTP $code $why".trim())
                    }
                    val source = response.body?.source() ?: throw PlannerException("$name: empty response")
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.substring(5).trim()
                        if (data == "[DONE]") break
                        val event = try {
                            JSONObject(data)
                        } catch (e: Exception) {
                            null
                        } ?: continue
                        event.optJSONObject("error")?.let { throw PlannerException("$name: ${it.optString("message")}") }
                        val delta = event.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: continue
                        if (delta.isNull("content")) continue
                        val moves = stream.push(delta.optString("content"))
                        if (moves.isNotEmpty()) withContext(Dispatchers.Main) { moves.forEach { onMove(it) } }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PlannerException) {
            throw e
        } catch (e: Retryable) {
            throw e
        } catch (e: IOException) {
            throw Retryable("$name: ${e.message ?: "network error"}")
        } finally {
            cancelHook?.dispose()
        }
    }

    override suspend fun warm() {
        try {
            withContext(Dispatchers.IO) {
                http.newCall(Request.Builder().url(if (urlOverride != null) urlOverride else provider.warmUrl).head().build()).execute().close()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Only a head start: the first real request connects anyway.
        }
    }

    private fun reason(body: String?): String {
        if (body.isNullOrBlank()) return ""
        return try {
            JSONObject(body).optJSONObject("error")?.optString("message") ?: body.take(120)
        } catch (e: Exception) {
            body.take(120)
        }
    }
}

/** The service turned the key down. Said plainly, with where to fix it. */
fun keyProblem(provider: Provider, model: String, code: Int, why: String): String =
    "$model: ${provider.label} didn't accept the key (HTTP $code${if (why.isNotEmpty()) ", $why" else ""}). " +
        "Paste the key again in ZUBY Settings."

/** A free provider said no because its per-minute or daily allowance is used up. */
fun freeLimit(provider: Provider, model: String, retryAfterSeconds: Long?): String =
    "$model: the free ${provider.label} limit is used up for now" +
        (retryAfterSeconds?.let { " (try again in about $it s)" } ?: " (per minute or per day)")

/** OpenRouter's 402: the account's credits can't cover the request. Both models share one account. */
fun creditProblem(model: String, why: String): String {
    val waitAndRetry = why.contains("in-flight", ignoreCase = true)
    return "$model: OpenRouter credits are too low" +
        (if (waitAndRetry) " for this many requests at once" else "") +
        ". Add credits on openrouter.ai (Settings, Credits). Both models use the same OpenRouter account."
}

/** Uses [main]; if it fails before producing any move, asks [backup] instead. */
class BackedUpPlanner(
    private val main: Planner,
    private val backup: Planner?,
    private val note: (String) -> Unit = {},
) : Planner {
    override val name: String get() = main.name

    override suspend fun warm() = main.warm()

    override suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit) {
        var produced = false
        try {
            main.plan(request) { produced = true; onMove(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (produced || backup == null) throw e
            // The backup uses the same OpenRouter account, so it can't help when credits ran out.
            if (e.message?.contains("credits are too low") == true) throw e
            note("Main model ${main.name} failed (${e.message?.substringAfter(": ")?.take(80)}), asking the backup ${backup.name}")
            backup.plan(request, onMove)
        }
    }
}
