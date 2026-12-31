package com.skydive.mobile.brain

import com.skydive.mobile.core.BrainProfile
import com.skydive.mobile.core.PlanResult
import com.skydive.mobile.core.ScreenSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Contract for any hot-swappable reasoning brain (local fast heuristic, Gemini, OpenAI,
 * Anthropic, DeepSeek, Qwen, Zhipu GLM, Doubao/UI-TARS, OpenRouter, or custom/Ollama).
 */
interface BrainProvider {
    val profile: BrainProfile

    suspend fun planNextStep(
        userCommand: String,
        snapshot: ScreenSnapshot,
        history: List<String>,
        ecosystemHints: String
    ): Result<PlanResult>

    /**
     * Performs a lightweight connectivity & credential probe.
     * @return round-trip latency in milliseconds on success.
     */
    suspend fun testConnection(): Result<Long>
}

internal data class HttpCallResult(
    val code: Int,
    val body: String,
    val elapsedMs: Long
)

internal object BrainHttpClient {
    val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    val testClient: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Executes an OkHttp request with true coroutine cancellation support so emergency-stop
     * aborts in-flight LLM requests immediately.
     */
    suspend fun execute(
        request: Request,
        httpClient: OkHttpClient = client
    ): HttpCallResult = withContext(Dispatchers.IO) {
        val startNs = System.nanoTime()
        val call = httpClient.newCall(request)
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation {
                call.cancel()
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        val bodyText = try {
                            res.body?.string().orEmpty()
                        } catch (e: IOException) {
                            ""
                        }
                        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                        if (continuation.isActive) {
                            continuation.resume(HttpCallResult(res.code, bodyText, elapsedMs))
                        }
                    }
                }
            })
        }
    }

    fun extractErrorMessage(code: Int, rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.startsWith("{")) {
            runCatching {
                val obj = JSONObject(trimmed)
                val errObj = obj.optJSONObject("error")
                if (errObj != null) {
                    val msg = errObj.optString("message").ifBlank { errObj.optString("type") }
                    if (msg.isNotBlank()) return "HTTP $code: $msg"
                }
                val directMsg = obj.optString("message").ifBlank { obj.optString("detail") }
                if (directMsg.isNotBlank()) return "HTTP $code: $directMsg"
            }
        }
        val snippet = trimmed.take(180)
        return if (snippet.isNotBlank()) "HTTP $code: $snippet" else "HTTP $code"
    }

    fun isLocalEndpoint(baseUrl: String): Boolean {
        val lower = baseUrl.lowercase()
        return lower.contains("://127.0.0.1") ||
            lower.contains("://localhost") ||
            lower.contains("://10.") ||
            lower.contains("://192.168.") ||
            lower.contains("://172.16.") ||
            lower.contains("://[::1]")
    }
}
