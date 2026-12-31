package com.skydive.mobile.brain

import com.skydive.mobile.core.BrainProfile
import com.skydive.mobile.core.BrainProviderType
import com.skydive.mobile.core.SkydiveRuntime
import com.skydive.mobile.core.VoiceMode
import com.skydive.mobile.ecosystem.EcosystemRegistry
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages all hot-swappable LLM [BrainProvider] instances, runtime profile edits,
 * connectivity checks, and bidirectional synchronization with [SkydiveRuntime].
 */
class BrainRegistry(
    val configStore: BrainConfigStore,
    private val ecosystemRegistry: EcosystemRegistry? = null,
    private val syncToRuntime: Boolean = true
) {
    private val providerCache = ConcurrentHashMap<BrainProviderType, BrainProvider>()

    init {
        if (syncToRuntime) {
            instance = this
            syncRuntimeState()
            bindRuntimeHooks()
        }
    }

    fun activeProfile(): BrainProfile = configStore.getActiveProfile()

    fun allProfiles(): List<BrainProfile> = configStore.getAllProfiles()

    fun getProfile(type: BrainProviderType): BrainProfile = configStore.getProfile(type)

    fun activeProvider(): BrainProvider = providerFor(configStore.getActiveType())

    fun providerFor(type: BrainProviderType): BrainProvider {
        val currentProfile = configStore.getProfile(type)
        val cached = providerCache[type]
        if (cached != null && cached.profile == currentProfile) {
            return cached
        }
        val created = createProvider(currentProfile)
        providerCache[type] = created
        return created
    }

    /**
     * Hot-switches the active brain immediately with zero restart.
     */
    fun switchBrain(type: BrainProviderType, modelId: String? = null): BrainProfile {
        val updated = configStore.setActiveType(type, modelIdOverride = modelId)
        providerCache.remove(type)
        // Warm the provider instance right away
        providerFor(type)
        if (syncToRuntime) {
            syncRuntimeState()
        }
        return updated
    }

    /**
     * Resolves a human-spoken or ADB-provided provider name / Chinese alias (e.g., "DeepSeek",
     * "通义千问", "智谱", "本地", "Claude", "Gemini", "Ollama") and hot-switches to it.
     */
    fun switchBrainByName(nameOrAlias: String, modelId: String? = null): BrainProfile? {
        val resolved = resolveProviderType(nameOrAlias) ?: return null
        return switchBrain(resolved, modelId)
    }

    fun updateProfile(profile: BrainProfile): BrainProfile {
        val saved = configStore.updateProfile(profile)
        providerCache.remove(profile.type)
        if (syncToRuntime) {
            syncRuntimeState()
        }
        return saved
    }

    fun updateProfileFields(
        type: BrainProviderType,
        apiKey: String? = null,
        baseUrl: String? = null,
        modelId: String? = null,
        supportsVision: Boolean? = null
    ): BrainProfile {
        val saved = configStore.updateProfileFields(
            type = type,
            apiKey = apiKey,
            baseUrl = baseUrl,
            modelId = modelId,
            supportsVision = supportsVision
        )
        providerCache.remove(type)
        if (syncToRuntime) {
            syncRuntimeState()
        }
        return saved
    }

    /**
     * Zero-friction single-key setup: saves [apiKey] with optimal default model/baseUrl/vision
     * for [type] and (by default) hot-switches the active brain immediately with zero restart.
     */
    fun configureWithSingleKey(
        type: BrainProviderType,
        apiKey: String,
        autoSwitch: Boolean = true
    ): BrainProfile {
        val trimmedKey = apiKey.trim()
        val defaults = BrainConfigStore.defaultProfile(type)
        val existing = configStore.getProfile(type)
        val configured = existing.copy(
            apiKey = trimmedKey,
            baseUrl = existing.baseUrl.ifBlank { defaults.baseUrl },
            modelId = existing.modelId.ifBlank { defaults.modelId },
            supportsVision = defaults.supportsVision
        )
        val saved = updateProfile(configured)
        return if (autoSwitch) {
            switchBrain(type)
        } else {
            saved
        }
    }

    /**
     * Detects provider type automatically from distinctive API key prefixes so users can paste
     * a single key with zero manual configuration.
     */
    fun detectProviderFromKey(apiKey: String): BrainProviderType? =
        Companion.detectProviderFromKey(apiKey)

    /**
     * Clears only the stored API key for [type], preserving custom baseUrl/modelId settings,
     * evicting any cached provider, and syncing [SkydiveRuntime].
     */
    fun clearApiKey(type: BrainProviderType): BrainProfile {
        val cleared = configStore.updateProfileFields(type = type, apiKey = "")
        providerCache.remove(type)
        if (syncToRuntime) {
            syncRuntimeState()
        }
        return cleared
    }

    /**
     * Validates whether [apiKey] matches expected prefix/format conventions for [type].
     * Returns `null` when valid (or blank); returns a clear bilingual warning/error message when
     * the key clearly belongs to a different provider (e.g. `sk-` pasted into Google Gemini).
     */
    fun validateKeyForProvider(type: BrainProviderType, apiKey: String): String? =
        Companion.validateKeyForProvider(type, apiKey)

    /**
     * Returns true if at least one cloud/custom brain has a non-blank, format-valid API key configured.
     */
    fun hasAnyConfiguredCloudKey(): Boolean =
        allProfiles().any {
            !it.isLocalOnly &&
                it.apiKey.isNotBlank() &&
                validateKeyForProvider(it.type, it.apiKey) == null
        }

    /**
     * Finds the best configured audio-transcription-capable [BrainProfile] so bilingual voice
     * recognition automatically reuses the user's single Brain API key with zero extra STT setup.
     *
     * Priority:
     * 1. Active brain if it is audio-capable (GEMINI, OPENAI, QWEN, OPENROUTER) and has a key.
     * 2. Any other configured audio-capable profile in priority order (GEMINI -> OPENAI -> QWEN -> OPENROUTER).
     */
    fun findBestAudioTranscriptionProfile(): BrainProfile? =
        Companion.findBestAudioTranscriptionProfile(activeProfile(), allProfiles())

    fun resetProfile(type: BrainProviderType): BrainProfile {
        val restored = configStore.resetProfile(type)
        providerCache.remove(type)
        if (syncToRuntime) {
            syncRuntimeState()
        }
        return restored
    }

    fun setVoiceMode(mode: VoiceMode) {
        configStore.setVoiceMode(mode)
        if (syncToRuntime && SkydiveRuntime.voiceMode.value != mode) {
            SkydiveRuntime.updateVoiceMode(mode)
        }
    }

    suspend fun testActiveBrain(): Result<Long> = activeProvider().testConnection()

    suspend fun testBrain(type: BrainProviderType): Result<Long> = providerFor(type).testConnection()

    private fun createProvider(profile: BrainProfile): BrainProvider = when (profile.type) {
        BrainProviderType.LOCAL_FAST -> LocalFallbackProvider(profile, ecosystemRegistry)
        BrainProviderType.GEMINI -> GeminiNativeProvider(profile)
        BrainProviderType.ANTHROPIC -> AnthropicProvider(profile)
        BrainProviderType.OPENAI,
        BrainProviderType.DEEPSEEK,
        BrainProviderType.QWEN,
        BrainProviderType.ZHIPU_GLM,
        BrainProviderType.DOUBAO_UITARS,
        BrainProviderType.OPENROUTER,
        BrainProviderType.CUSTOM_OPENAI -> OpenAiCompatProvider(profile)
    }

    private fun syncRuntimeState() {
        SkydiveRuntime.updateAllBrains(configStore.getAllProfiles())
        SkydiveRuntime.updateActiveBrain(configStore.getActiveProfile())
        val savedVoiceMode = configStore.getVoiceMode()
        if (SkydiveRuntime.voiceMode.value != savedVoiceMode) {
            SkydiveRuntime.updateVoiceMode(savedVoiceMode)
        }
    }

    private fun bindRuntimeHooks() {
        SkydiveRuntime.onUpdateBrainProfile = { profile ->
            updateProfile(profile)
        }
        SkydiveRuntime.onTestBrain = { type ->
            testBrain(type)
        }
        val previousVoiceModeListener = SkydiveRuntime.onVoiceModeChanged
        SkydiveRuntime.onVoiceModeChanged = { mode ->
            if (configStore.getVoiceMode() != mode) {
                configStore.setVoiceMode(mode)
            }
            previousVoiceModeListener?.invoke(mode)
        }
    }

    companion object {
        private val AUDIO_CAPABLE_PRIORITY: List<BrainProviderType> = listOf(
            BrainProviderType.GEMINI,
            BrainProviderType.OPENAI,
            BrainProviderType.QWEN,
            BrainProviderType.ZHIPU_GLM,
            BrainProviderType.OPENROUTER
        )

        private val ZHIPU_KEY_REGEX = Regex("^[0-9a-fA-F]{32}\\.[A-Za-z0-9_-]{8,}$")

        @Volatile
        var instance: BrainRegistry? = null
            private set

        /**
         * Static convenience entrypoint for UI quick-setup cards: saves [apiKey] with optimal
         * defaults for [type] and hot-switches active brain immediately.
         */
        fun configureWithSingleKey(
            type: BrainProviderType,
            apiKey: String,
            autoSwitch: Boolean = true
        ): BrainProfile {
            instance?.let { return it.configureWithSingleKey(type, apiKey, autoSwitch) }
            val defaults = BrainConfigStore.defaultProfile(type)
            val configured = defaults.copy(apiKey = apiKey.trim())
            SkydiveRuntime.updateBrainProfile(configured)
            if (autoSwitch) {
                SkydiveRuntime.commandExecutor?.switchBrain(type, configured.modelId)
                SkydiveRuntime.updateActiveBrain(configured)
            }
            return configured
        }

        /**
         * Static convenience helper to clear the stored API key for [type].
         */
        fun clearApiKey(type: BrainProviderType): BrainProfile {
            instance?.let { return it.clearApiKey(type) }
            val existing = SkydiveRuntime.allBrains.value.firstOrNull { it.type == type }
                ?: BrainConfigStore.defaultProfile(type)
            val cleared = existing.copy(apiKey = "")
            SkydiveRuntime.updateBrainProfile(cleared)
            if (SkydiveRuntime.activeBrain.value.type == type) {
                SkydiveRuntime.updateActiveBrain(cleared)
            }
            return cleared
        }

        /**
         * Checks for obvious API key prefix mismatches so users never accidentally save a
         * DeepSeek/OpenAI `sk-` key under Google Gemini (`AIza...`) or a Gemini key under Claude.
         *
         * @return `null` if blank or valid, otherwise a clear bilingual diagnostic message.
         */
        fun validateKeyForProvider(type: BrainProviderType, apiKey: String): String? {
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty() || type == BrainProviderType.LOCAL_FAST) return null

            val defaults = BrainConfigStore.defaultProfile(type)
            return when (type) {
                BrainProviderType.LOCAL_FAST -> null

                BrainProviderType.GEMINI -> when {
                    trimmed.startsWith("sk-", ignoreCase = true) ->
                        "检测到 sk- 开头密钥（通常为 DeepSeek / OpenAI / 通义千问 / Claude），Google Gemini 密钥应以 AIza 开头 / Key starts with 'sk-' (DeepSeek/OpenAI/Qwen/Claude); Gemini keys start with 'AIza'."
                    !trimmed.startsWith("AIza") ->
                        "Google Gemini 密钥应以 AIza 开头，请确认是否选错了模型商 / Google Gemini API keys start with 'AIza'. Please check the selected provider."
                    else -> null
                }

                BrainProviderType.ANTHROPIC -> when {
                    trimmed.startsWith("AIza") ->
                        "检测到 AIza 开头密钥（Google Gemini），Anthropic Claude 密钥应以 sk-ant- 开头 / Detected a Gemini ('AIza') key; Claude keys start with 'sk-ant-'."
                    trimmed.startsWith("sk-or-", ignoreCase = true) ->
                        "检测到 sk-or- 开头密钥（OpenRouter），Anthropic Claude 密钥应以 sk-ant- 开头 / Detected an OpenRouter ('sk-or-') key; Claude keys start with 'sk-ant-'."
                    !trimmed.startsWith("sk-ant-", ignoreCase = true) ->
                        "Anthropic Claude 密钥应以 sk-ant- 开头，请确认是否选错了模型商 / Anthropic Claude API keys start with 'sk-ant-'."
                    else -> null
                }

                BrainProviderType.OPENROUTER -> when {
                    trimmed.startsWith("AIza") ->
                        "检测到 AIza 开头密钥（Google Gemini），OpenRouter 密钥应以 sk-or- 开头 / Detected a Gemini ('AIza') key; OpenRouter keys start with 'sk-or-'."
                    trimmed.startsWith("sk-ant-", ignoreCase = true) ->
                        "检测到 sk-ant- 开头密钥（Anthropic Claude），OpenRouter 密钥应以 sk-or- 开头 / Detected a Claude ('sk-ant-') key; OpenRouter keys start with 'sk-or-'."
                    else -> null
                }

                BrainProviderType.OPENAI -> when {
                    trimmed.startsWith("AIza") ->
                        "检测到 AIza 开头密钥（Google Gemini），与 OpenAI 不匹配 / Detected a Gemini ('AIza') key, which does not match OpenAI."
                    trimmed.startsWith("sk-ant-", ignoreCase = true) ->
                        "检测到 sk-ant- 开头密钥（Anthropic Claude），与 OpenAI 不匹配 / Detected a Claude ('sk-ant-') key, which does not match OpenAI."
                    trimmed.startsWith("sk-or-", ignoreCase = true) ->
                        "检测到 sk-or- 开头密钥（OpenRouter），与 OpenAI 不匹配 / Detected an OpenRouter ('sk-or-') key, which does not match OpenAI."
                    else -> null
                }

                BrainProviderType.DEEPSEEK,
                BrainProviderType.QWEN,
                BrainProviderType.ZHIPU_GLM,
                BrainProviderType.DOUBAO_UITARS,
                BrainProviderType.CUSTOM_OPENAI -> when {
                    trimmed.startsWith("AIza") ->
                        "检测到 AIza 开头密钥（Google Gemini），与当前选择的 ${defaults.displayNameZh} 不匹配 / Detected a Gemini ('AIza') key, which does not match ${defaults.displayName}."
                    trimmed.startsWith("sk-ant-", ignoreCase = true) ->
                        "检测到 sk-ant- 开头密钥（Anthropic Claude），与当前选择的 ${defaults.displayNameZh} 不匹配 / Detected a Claude ('sk-ant-') key, which does not match ${defaults.displayName}."
                    trimmed.startsWith("sk-or-", ignoreCase = true) ->
                        "检测到 sk-or- 开头密钥（OpenRouter），与当前选择的 ${defaults.displayNameZh} 不匹配 / Detected an OpenRouter ('sk-or-') key, which does not match ${defaults.displayName}."
                    type != BrainProviderType.CUSTOM_OPENAI && trimmed.startsWith("sk-proj-", ignoreCase = true) ->
                        "检测到 sk-proj- 开头密钥（OpenAI），与当前选择的 ${defaults.displayNameZh} 不匹配 / Detected an OpenAI ('sk-proj-') key, which does not match ${defaults.displayName}."
                    else -> null
                }
            }
        }

        /**
         * Auto-detects the LLM provider from well-known API key prefixes:
         * - `AIza...` -> [BrainProviderType.GEMINI]
         * - `sk-ant-...` -> [BrainProviderType.ANTHROPIC]
         * - `sk-or-...` -> [BrainProviderType.OPENROUTER]
         * - `sk-proj-...` -> [BrainProviderType.OPENAI]
         * - 32-hex + `.secret` -> [BrainProviderType.ZHIPU_GLM]
         */
        fun detectProviderFromKey(apiKey: String): BrainProviderType? {
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) return null
            return when {
                trimmed.startsWith("AIza") -> BrainProviderType.GEMINI
                trimmed.startsWith("sk-ant-", ignoreCase = true) -> BrainProviderType.ANTHROPIC
                trimmed.startsWith("sk-or-", ignoreCase = true) -> BrainProviderType.OPENROUTER
                trimmed.startsWith("sk-proj-", ignoreCase = true) -> BrainProviderType.OPENAI
                ZHIPU_KEY_REGEX.matches(trimmed) -> BrainProviderType.ZHIPU_GLM
                else -> null
            }
        }

        fun findBestAudioTranscriptionProfile(): BrainProfile? =
            instance?.findBestAudioTranscriptionProfile()
                ?: findBestAudioTranscriptionProfile(
                    active = SkydiveRuntime.activeBrain.value,
                    all = SkydiveRuntime.allBrains.value
                )

        fun findBestAudioTranscriptionProfile(
            active: BrainProfile,
            all: List<BrainProfile>
        ): BrainProfile? {
            if (isUsableAudioProfile(active)) {
                return active
            }
            for (type in AUDIO_CAPABLE_PRIORITY) {
                val match = all.firstOrNull { it.type == type && isUsableAudioProfile(it) }
                if (match != null) return match
            }
            return null
        }

        private fun isUsableAudioProfile(profile: BrainProfile): Boolean =
            profile.type in AUDIO_CAPABLE_PRIORITY &&
                profile.apiKey.isNotBlank() &&
                validateKeyForProvider(profile.type, profile.apiKey) == null

        fun resolveProviderType(raw: String): BrainProviderType? {
            val cleaned = raw.trim().lowercase()
                .replace(" ", "")
                .replace("-", "")
                .replace("_", "")
            if (cleaned.isEmpty()) return null

            // Exact enum name match first
            BrainProviderType.entries.firstOrNull {
                it.name.lowercase().replace("_", "") == cleaned
            }?.let { return it }

            return when {
                cleaned in setOf("local", "localfast", "l1", "offline", "本地", "离线", "本地引擎", "本地毫秒级", "极速") ||
                    cleaned.contains("本地") || cleaned.contains("离线") -> BrainProviderType.LOCAL_FAST

                cleaned.contains("gemini") || cleaned.contains("google") || cleaned.contains("双子") ->
                    BrainProviderType.GEMINI

                cleaned.contains("openai") || cleaned.contains("gpt") || cleaned.contains("chatgpt") ->
                    BrainProviderType.OPENAI

                cleaned.contains("anthropic") || cleaned.contains("claude") || cleaned.contains("克劳德") ->
                    BrainProviderType.ANTHROPIC

                cleaned.contains("deepseek") || cleaned.contains("深度求索") || cleaned.contains("深度") ->
                    BrainProviderType.DEEPSEEK

                cleaned.contains("qwen") || cleaned.contains("千问") || cleaned.contains("通义") || cleaned.contains("阿里") ->
                    BrainProviderType.QWEN

                cleaned.contains("zhipu") || cleaned.contains("glm") || cleaned.contains("autoglm") || cleaned.contains("智谱") ->
                    BrainProviderType.ZHIPU_GLM

                cleaned.contains("doubao") || cleaned.contains("uitars") || cleaned.contains("豆包") || cleaned.contains("火山") ->
                    BrainProviderType.DOUBAO_UITARS

                cleaned.contains("openrouter") || cleaned.contains("路由") ->
                    BrainProviderType.OPENROUTER

                cleaned.contains("custom") || cleaned.contains("ollama") || cleaned.contains("自定义") || cleaned.contains("局域网") ->
                    BrainProviderType.CUSTOM_OPENAI

                else -> null
            }
        }
    }
}
