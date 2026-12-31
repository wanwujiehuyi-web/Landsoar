package com.skydive.mobile.brain

import com.skydive.mobile.core.BrainProfile
import com.skydive.mobile.core.PlanResult
import com.skydive.mobile.core.ScreenSnapshot
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Native Anthropic Claude Messages API (`/v1/messages`) provider with optional base64 vision
 * image blocks and `anthropic-version: 2023-06-01`.
 */
class AnthropicProvider(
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

        val userMessage = JSONObject().put("role", "user")
        if (attachImage) {
            val contentBlocks = JSONArray().apply {
                put(
                    JSONObject()
                        .put("type", "image")
                        .put(
                            "source",
                            JSONObject()
                                .put("type", "base64")
                                .put("media_type", "image/jpeg")
                                .put("data", snapshot.screenshotBase64)
                        )
                )
                put(
                    JSONObject()
                        .put("type", "text")
                        .put("text", userPrompt)
                )
            }
            userMessage.put("content", contentBlocks)
        } else {
            userMessage.put("content", userPrompt)
        }

        val payload = JSONObject().apply {
            put("model", profile.modelId)
            put("max_tokens", 560)
            put("temperature", 0.1)
            put("system", systemPrompt)
            put("messages", JSONArray().put(userMessage))
        }

        val callRes = runCatching {
            val request = Request.Builder()
                .url(buildMessagesEndpoint())
                .post(payload.toString().toRequestBody(BrainHttpClient.JSON_MEDIA_TYPE))
                .header("x-api-key", profile.apiKey)
                .header("anthropic-version", ANTHROPIC_VERSION)
                .header("Accept", "application/json")
                .build()
            BrainHttpClient.execute(request, BrainHttpClient.client)
        }.getOrElse { return Result.failure(it) }

        if (callRes.code !in 200..299) {
            return Result.failure(
                IllegalStateException(BrainHttpClient.extractErrorMessage(callRes.code, callRes.body))
            )
        }

        val text = extractAnthropicText(callRes.body)
            ?: return Result.failure(IllegalStateException("Empty response from Claude (${profile.modelId})"))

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
            put("model", profile.modelId)
            put("max_tokens", 12)
            put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", "Reply OK.")
                )
            )
        }

        val callRes = runCatching {
            val request = Request.Builder()
                .url(buildMessagesEndpoint())
                .post(payload.toString().toRequestBody(BrainHttpClient.JSON_MEDIA_TYPE))
                .header("x-api-key", profile.apiKey)
                .header("anthropic-version", ANTHROPIC_VERSION)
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

    private fun buildMessagesEndpoint(): String {
        val base = profile.baseUrl.trim().trimEnd('/')
        return when {
            base.endsWith("/messages") -> base
            base.endsWith("/v1") -> "$base/messages"
            else -> "$base/v1/messages"
        }
    }

    private fun extractAnthropicText(rawBody: String): String? {
        return runCatching {
            val root = JSONObject(rawBody)
            val content = root.optJSONArray("content") ?: return null
            buildString {
                for (i in 0 until content.length()) {
                    val block = content.optJSONObject(i) ?: continue
                    if (block.optString("type") == "text") {
                        val t = block.optString("text")
                        if (t.isNotBlank()) append(t)
                    }
                }
            }.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun validateConfig(userCommand: String): IllegalStateException? {
        val zh = PromptBuilder.isMostlyChinese(userCommand)
        if (profile.apiKey.isBlank()) {
            val msg = if (zh) {
                "Anthropic Claude 未配置 API Key，请前往「大脑」页面填写"
            } else {
                "Anthropic Claude API key is missing. Configure it in the Brains tab."
            }
            return IllegalStateException(msg)
        }
        if (profile.modelId.isBlank()) {
            return IllegalStateException("Anthropic model ID is empty")
        }
        BrainRegistry.validateKeyForProvider(profile.type, profile.apiKey)?.let { mismatch ->
            return IllegalStateException(mismatch)
        }
        return null
    }

    companion object {
        private const val ANTHROPIC_VERSION = "2023-06-01"
    }
}
