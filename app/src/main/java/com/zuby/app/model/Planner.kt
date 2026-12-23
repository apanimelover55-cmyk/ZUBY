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
}

class OpenRouterPlanner(private val modelId: String, private val apiKey: String) : Planner {
    override val name: String = modelId.substringAfter('/')

    private var sendsImages = true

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
            .put("provider", JSONObject().put("sort", "latency"))
            .put("reasoning", JSONObject().put("effort", "low").put("exclude", true))
            .put(
                "messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", Brief.system))
                    .put(JSONObject().put("role", "user").put("content", content))
            )

        val call = http.newCall(
            Request.Builder()
                .url("https://openrouter.ai/api/v1/chat/completions")
                .header("Authorization", "Bearer $apiKey")
                .header("Accept", "text/event-stream")
                .header("HTTP-Referer", "https://github.com/apanimelover55-cmyk/ZUBY")
                .header("X-Title", "ZUBY")
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
        )
        val cancelHook = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
        val stream = MoveStream()
        try {
            withContext(Dispatchers.IO) {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        val why = reason(response.body?.string())
                        val code = response.code
                        if (sendsImages && (code == 400 || code == 404) && why.contains("image", ignoreCase = true)) {
                            sendsImages = false
                            throw Retryable("$name: doesn't accept screenshots, retrying with text only")
                        }
                        if (code == 402) throw PlannerException(creditProblem(name, why))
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
                http.newCall(Request.Builder().url("https://openrouter.ai/api/v1/models").head().build()).execute().close()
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
