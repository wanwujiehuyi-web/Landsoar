package com.skydive.mobile.brain

import com.skydive.mobile.core.BrainProfile
import com.skydive.mobile.core.BrainProviderType
import com.skydive.mobile.core.PlanResult
import com.skydive.mobile.core.ScreenSnapshot
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * OpenAI-compatible Chat Completions provider covering OpenAI, DeepSeek, Alibaba Qwen,
 * Zhipu GLM / AutoGLM, Doubao / UI-TARS, OpenRouter, and Custom / Local Ollama gateways.
 */
class OpenAiCompatProvider(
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

        val useJsonMode = supportsResponseFormatJsonObject()
        val firstAttempt = sendChatRequest(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            screenshotBase64 = if (attachImage) snapshot.screenshotBase64 else null,
            useJsonMode = useJsonMode,
            maxTokens = 560,
            isTest = false
        )

        val finalCall = if (firstAttempt.isSuccess) {
            val res = firstAttempt.getOrThrow()
            if (res.code == 400 && useJsonMode && res.body.contains("response_format", ignoreCase = true)) {
                // Retry once without response_format for gateways/models that reject it
                sendChatRequest(
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    screenshotBase64 = if (attachImage) snapshot.screenshotBase64 else null,
                    useJsonMode = false,
                    maxTokens = 560,
                    isTest = false
                )
            } else {
                firstAttempt
            }
        } else {
            firstAttempt
        }

        val httpRes = finalCall.getOrElse { return Result.failure(it) }
        if (httpRes.code !in 200..299) {
            return Result.failure(
                IllegalStateException(BrainHttpClient.extractErrorMessage(httpRes.code, httpRes.body))
            )
        }

        val content = extractAssistantContent(httpRes.body)
            ?: return Result.failure(
                IllegalStateException("Empty assistant message from ${profile.displayName}")
            )

        return ActionJsonParser.parse(
            rawOutput = content,
            snapshot = snapshot,
            routeSource = profile.type.name,
            latencyMs = httpRes.elapsedMs
        )
    }

    override suspend fun testConnection(): Result<Long> {
        validateConfig("test")?.let { return Result.failure(it) }

        val callResult = sendChatRequest(
            systemPrompt = "Reply with OK.",
            userPrompt = "Ping",
            screenshotBase64 = null,
            useJsonMode = false,
            maxTokens = 16,
            isTest = true
        )

        val httpRes = callResult.getOrElse { return Result.failure(it) }
        if (httpRes.code !in 200..299) {
            return Result.failure(
                IllegalStateException(BrainHttpClient.extractErrorMessage(httpRes.code, httpRes.body))
            )
        }
        return Result.success(httpRes.elapsedMs)
    }

    private suspend fun sendChatRequest(
        systemPrompt: String,
        userPrompt: String,
        screenshotBase64: String?,
        useJsonMode: Boolean,
        maxTokens: Int,
        isTest: Boolean
    ): Result<HttpCallResult> {
        return runCatching {
            val endpoint = buildChatEndpoint(profile.baseUrl)
            val messages = JSONArray().apply {
                put(
                    JSONObject()
                        .put("role", "system")
                        .put("content", systemPrompt)
                )
                val userMsg = JSONObject().put("role", "user")
                if (!screenshotBase64.isNullOrBlank()) {
                    val contentParts = JSONArray().apply {
                        put(
                            JSONObject()
                                .put("type", "text")
                                .put("text", userPrompt)
                        )
                        val imageUrlObj = JSONObject()
                            .put("url", "data:image/jpeg;base64,$screenshotBase64")
                        if (profile.type == BrainProviderType.OPENAI) {
                            imageUrlObj.put("detail", "low")
                        }
                        put(
                            JSONObject()
                                .put("type", "image_url")
                                .put("image_url", imageUrlObj)
                        )
                    }
                    userMsg.put("content", contentParts)
                } else {
                    userMsg.put("content", userPrompt)
                }
                put(userMsg)
            }

            val isReasonerModel = profile.modelId.contains("reasoner", ignoreCase = true)
            val payload = JSONObject().apply {
                put("model", profile.modelId)
                put("messages", messages)
                if (!isReasonerModel) {
                    put("temperature", 0.1)
                }
                put("max_tokens", maxTokens)
                if (useJsonMode && !isReasonerModel) {
                    put("response_format", JSONObject().put("type", "json_object"))
                }
            }

            val reqBuilder = Request.Builder()
                .url(endpoint)
                .post(payload.toString().toRequestBody(BrainHttpClient.JSON_MEDIA_TYPE))
                .header("Accept", "application/json")

            if (profile.apiKey.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${profile.apiKey}")
            }
            if (profile.type == BrainProviderType.OPENROUTER) {
                reqBuilder.header("HTTP-Referer", "https://landsoar.mobile")
                reqBuilder.header("X-Title", "Landsoar")
            }

            val httpClient = if (isTest) BrainHttpClient.testClient else BrainHttpClient.client
            BrainHttpClient.execute(reqBuilder.build(), httpClient)
        }
    }

    private fun extractAssistantContent(rawBody: String): String? {
        return runCatching {
            val root = JSONObject(rawBody)
            val choices = root.optJSONArray("choices") ?: return null
            if (choices.length() == 0) return null
            val message = choices.optJSONObject(0)?.optJSONObject("message") ?: return null
            val contentAny = message.opt("content") ?: return null
            when (contentAny) {
                is String -> contentAny.takeIf { it.isNotBlank() }
                is JSONArray -> buildString {
                    for (i in 0 until contentAny.length()) {
                        val part = contentAny.optJSONObject(i) ?: continue
                        val text = part.optString("text")
                        if (text.isNotBlank()) append(text)
                    }
                }.takeIf { it.isNotBlank() }
                else -> contentAny.toString().takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    private fun supportsResponseFormatJsonObject(): Boolean = when (profile.type) {
        BrainProviderType.OPENAI,
        BrainProviderType.QWEN,
        BrainProviderType.ZHIPU_GLM -> true
        BrainProviderType.DEEPSEEK -> !profile.modelId.contains("reasoner", ignoreCase = true)
        else -> false
    }

    private fun buildChatEndpoint(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return if (trimmed.endsWith("/chat/completions")) {
            trimmed
        } else {
            "$trimmed/chat/completions"
        }
    }

    private fun validateConfig(userCommand: String): IllegalStateException? {
        val zh = PromptBuilder.isMostlyChinese(userCommand)
        if (profile.baseUrl.isBlank()) {
            val msg = if (zh) "${profile.displayNameZh} 未配置 Base URL" else "${profile.displayName} Base URL is empty"
            return IllegalStateException(msg)
        }
        if (profile.modelId.isBlank()) {
            val msg = if (zh) "${profile.displayNameZh} 未配置 Model ID" else "${profile.displayName} Model ID is empty"
            return IllegalStateException(msg)
        }
        val keyOptional = profile.type == BrainProviderType.CUSTOM_OPENAI || BrainHttpClient.isLocalEndpoint(profile.baseUrl)
        if (!keyOptional && profile.apiKey.isBlank()) {
            val msg = if (zh) {
                "${profile.displayNameZh} 未配置 API Key，请前往「大脑」页面填写"
            } else {
                "${profile.displayName} API key is missing. Configure it in the Brains tab."
            }
            return IllegalStateException(msg)
        }
        BrainRegistry.validateKeyForProvider(profile.type, profile.apiKey)?.let { mismatch ->
            return IllegalStateException(mismatch)
        }
        return null
    }
}
