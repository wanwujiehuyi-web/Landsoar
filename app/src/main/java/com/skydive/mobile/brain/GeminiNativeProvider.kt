package com.skydive.mobile.brain

import com.skydive.mobile.core.BrainProfile
import com.skydive.mobile.core.PlanResult
import com.skydive.mobile.core.ScreenSnapshot
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Native Google Gemini REST (`models/{model}:generateContent`) provider with native multimodal
 * `inlineData` JPEG screenshots and `responseMimeType: "application/json"` structured output.
 */
class GeminiNativeProvider(
    override val profile: BrainProfile
) : BrainProvider {

    override suspend fun planNextStep(
        userCommand: String,
        snapshot: ScreenSnapshot,
        history: List<String>,
        ecosystemHints: String
    ): Result<PlanResult> {
        validateConfig(userCommand)?.let { return Result.failure(it) }

        val attachImage = profile.supportsVision && !snapshot.screenshotBase64.isNullOrBlank()
        val systemPrompt = PromptBuilder.buildSystemPrompt(supportsVision = attachImage)
        val userPrompt = PromptBuilder.buildUserPrompt(
            userCommand = userCommand,
            snapshot = snapshot,
            history = history,
            ecosystemHints = ecosystemHints,
            screenshotAttached = attachImage
        )

        val parts = JSONArray().apply {
            put(JSONObject().put("text", userPrompt))
            if (attachImage) {
                put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject()
                            .put("mimeType", "image/jpeg")
                            .put("data", snapshot.screenshotBase64)
                    )
                )
            }
        }

        val payload = JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", systemPrompt))
                )
            )
            put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", parts)
                )
            )
            put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.1)
                    .put("maxOutputTokens", 640)
                    .put("responseMimeType", "application/json")
            )
        }

        val callRes = runCatching {
            val request = Request.Builder()
                .url(buildGenerateEndpoint())
                .post(payload.toString().toRequestBody(BrainHttpClient.JSON_MEDIA_TYPE))
                .header("x-goog-api-key", profile.apiKey)
                .header("Accept", "application/json")
                .build()
            BrainHttpClient.execute(request, BrainHttpClient.client)
        }.getOrElse { return Result.failure(it) }

        if (callRes.code !in 200..299) {
            return Result.failure(
                IllegalStateException(BrainHttpClient.extractErrorMessage(callRes.code, callRes.body))
            )
        }

        val text = extractGeminiText(callRes.body)
            ?: return Result.failure(IllegalStateException("Empty response from Gemini (${profile.modelId})"))

        return ActionJsonParser.parse(
            rawOutput = text,
            snapshot = snapshot,
            routeSource = profile.type.name,
            latencyMs = callRes.elapsedMs
        )
    }

    override suspend fun testConnection(): Result<Long> {
        validateConfig("test")?.let { return Result.failure(it) }

        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", "Reply OK.")))
                )
            )
            put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.0)
                    .put("maxOutputTokens", 12)
            )
        }

        val callRes = runCatching {
            val request = Request.Builder()
                .url(buildGenerateEndpoint())
                .post(payload.toString().toRequestBody(BrainHttpClient.JSON_MEDIA_TYPE))
                .header("x-goog-api-key", profile.apiKey)
                .header("Accept", "application/json")
                .build()
            BrainHttpClient.execute(request, BrainHttpClient.testClient)
        }.getOrElse { return Result.failure(it) }

        if (callRes.code !in 200..299) {
            return Result.failure(
                IllegalStateException(BrainHttpClient.extractErrorMessage(callRes.code, callRes.body))
            )
        }
        return Result.success(callRes.elapsedMs)
    }

    private fun buildGenerateEndpoint(): String {
        val base = profile.baseUrl.trim().trimEnd('/')
        val model = profile.modelId.trim().removePrefix("models/")
        return "$base/models/$model:generateContent"
    }

    private fun extractGeminiText(rawBody: String): String? {
        return runCatching {
            val root = JSONObject(rawBody)
            val candidates = root.optJSONArray("candidates") ?: return null
            if (candidates.length() == 0) return null
            val parts = candidates.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?: return null
            buildString {
                for (i in 0 until parts.length()) {
                    val text = parts.optJSONObject(i)?.optString("text").orEmpty()
                    if (text.isNotBlank()) append(text)
                }
            }.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun validateConfig(userCommand: String): IllegalStateException? {
        val zh = PromptBuilder.isMostlyChinese(userCommand)
        if (profile.apiKey.isBlank()) {
            val msg = if (zh) {
                "Google Gemini 未配置 API Key，请前往「大脑」页面填写"
            } else {
                "Google Gemini API key is missing. Configure it in the Brains tab."
            }
            return IllegalStateException(msg)
        }
        if (profile.modelId.isBlank()) {
            return IllegalStateException("Gemini model ID is empty")
        }
        BrainRegistry.validateKeyForProvider(profile.type, profile.apiKey)?.let { mismatch ->
            return IllegalStateException(mismatch)
        }
        return null
    }
}
