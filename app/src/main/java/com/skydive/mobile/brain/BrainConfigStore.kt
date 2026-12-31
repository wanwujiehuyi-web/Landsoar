package com.skydive.mobile.brain

import android.content.Context
import android.content.SharedPreferences
import com.skydive.mobile.core.BrainProfile
import com.skydive.mobile.core.BrainProviderType
import com.skydive.mobile.core.VoiceMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Abstraction over key-value persistence so [BrainConfigStore] is synchronously safe on Android
 * SharedPreferences and directly testable on pure JVM unit tests without Robolectric.
 */
interface KeyValueStorage {
    fun getString(key: String, defaultValue: String?): String?
    fun putString(key: String, value: String)
    fun getBoolean(key: String, defaultValue: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun remove(key: String)
}

internal class SharedPrefsStorage(private val prefs: SharedPreferences) : KeyValueStorage {
    override fun getString(key: String, defaultValue: String?): String? =
        prefs.getString(key, defaultValue)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        prefs.getBoolean(key, defaultValue)

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

class InMemoryKeyValueStorage : KeyValueStorage {
    private val strings = mutableMapOf<String, String>()
    private val booleans = mutableMapOf<String, Boolean>()

    @Synchronized
    override fun getString(key: String, defaultValue: String?): String? =
        strings[key] ?: defaultValue

    @Synchronized
    override fun putString(key: String, value: String) {
        strings[key] = value
    }

    @Synchronized
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        booleans[key] ?: defaultValue

    @Synchronized
    override fun putBoolean(key: String, value: Boolean) {
        booleans[key] = value
    }

    @Synchronized
    override fun remove(key: String) {
        strings.remove(key)
        booleans.remove(key)
    }
}

/**
 * Persists all 10 preconfigured [BrainProfile] entries, the active [BrainProviderType],
 * and [VoiceMode] with reactive [StateFlow] streams for instant UI & runtime sync.
 */
class BrainConfigStore internal constructor(
    private val storage: KeyValueStorage
) {
    constructor(context: Context) : this(
        SharedPrefsStorage(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        )
    )

    private val lock = Any()

    private val _allProfiles = MutableStateFlow(loadAllProfilesLocked())
    val allProfiles: StateFlow<List<BrainProfile>> = _allProfiles.asStateFlow()

    private val _activeProfile = MutableStateFlow(resolveActiveProfileLocked(_allProfiles.value))
    val activeProfile: StateFlow<BrainProfile> = _activeProfile.asStateFlow()

    private val _voiceMode = MutableStateFlow(loadVoiceModeLocked())
    val voiceMode: StateFlow<VoiceMode> = _voiceMode.asStateFlow()

    fun getAllProfiles(): List<BrainProfile> = _allProfiles.value

    fun getProfile(type: BrainProviderType): BrainProfile =
        _allProfiles.value.firstOrNull { it.type == type } ?: defaultProfile(type)

    fun getActiveType(): BrainProviderType = _activeProfile.value.type

    fun getActiveProfile(): BrainProfile = _activeProfile.value

    fun setActiveType(type: BrainProviderType, modelIdOverride: String? = null): BrainProfile {
        synchronized(lock) {
            storage.putString(KEY_ACTIVE_BRAIN, type.name)
            if (!modelIdOverride.isNullOrBlank()) {
                storage.putString(keyFor(type, SUFFIX_MODEL), modelIdOverride.trim())
            }
            refreshFlowsLocked()
            return _activeProfile.value
        }
    }

    fun updateProfile(profile: BrainProfile): BrainProfile {
        synchronized(lock) {
            val type = profile.type
            storage.putString(keyFor(type, SUFFIX_API_KEY), profile.apiKey.trim())
            storage.putString(keyFor(type, SUFFIX_BASE_URL), profile.baseUrl.trim())
            storage.putString(keyFor(type, SUFFIX_MODEL), profile.modelId.trim())
            storage.putBoolean(keyFor(type, SUFFIX_VISION), profile.supportsVision)
            refreshFlowsLocked()
            return getProfile(type)
        }
    }

    fun updateProfileFields(
        type: BrainProviderType,
        apiKey: String? = null,
        baseUrl: String? = null,
        modelId: String? = null,
        supportsVision: Boolean? = null
    ): BrainProfile {
        synchronized(lock) {
            val current = getProfile(type)
            val updated = current.copy(
                apiKey = apiKey?.trim() ?: current.apiKey,
                baseUrl = baseUrl?.trim()?.ifBlank { defaultProfile(type).baseUrl } ?: current.baseUrl,
                modelId = modelId?.trim()?.ifBlank { defaultProfile(type).modelId } ?: current.modelId,
                supportsVision = supportsVision ?: current.supportsVision
            )
            return updateProfile(updated)
        }
    }

    fun resetProfile(type: BrainProviderType): BrainProfile {
        synchronized(lock) {
            storage.remove(keyFor(type, SUFFIX_API_KEY))
            storage.remove(keyFor(type, SUFFIX_BASE_URL))
            storage.remove(keyFor(type, SUFFIX_MODEL))
            storage.remove(keyFor(type, SUFFIX_VISION))
            refreshFlowsLocked()
            return getProfile(type)
        }
    }

    fun getVoiceMode(): VoiceMode = _voiceMode.value

    fun setVoiceMode(mode: VoiceMode) {
        synchronized(lock) {
            storage.putString(KEY_VOICE_MODE, mode.name)
            _voiceMode.value = mode
        }
    }

    private fun refreshFlowsLocked() {
        val loaded = loadAllProfilesLocked()
        _allProfiles.value = loaded
        _activeProfile.value = resolveActiveProfileLocked(loaded)
    }

    private fun loadAllProfilesLocked(): List<BrainProfile> =
        DEFAULT_PROFILES.map { base ->
            val type = base.type
            val savedKey = storage.getString(keyFor(type, SUFFIX_API_KEY), null)
            val savedUrl = storage.getString(keyFor(type, SUFFIX_BASE_URL), null)
            val savedModel = storage.getString(keyFor(type, SUFFIX_MODEL), null)
            val savedVision = storage.getBoolean(keyFor(type, SUFFIX_VISION), base.supportsVision)
            base.copy(
                apiKey = savedKey ?: base.apiKey,
                baseUrl = if (!savedUrl.isNullOrBlank()) savedUrl else base.baseUrl,
                modelId = if (!savedModel.isNullOrBlank()) savedModel else base.modelId,
                supportsVision = if (base.isLocalOnly) false else savedVision
            )
        }

    private fun resolveActiveProfileLocked(profiles: List<BrainProfile>): BrainProfile {
        val savedName = storage.getString(KEY_ACTIVE_BRAIN, BrainProviderType.LOCAL_FAST.name)
        val type = runCatching { BrainProviderType.valueOf(savedName.orEmpty()) }
            .getOrDefault(BrainProviderType.LOCAL_FAST)
        return profiles.firstOrNull { it.type == type } ?: profiles.first()
    }

    private fun loadVoiceModeLocked(): VoiceMode {
        val saved = storage.getString(KEY_VOICE_MODE, VoiceMode.AUTO_BILINGUAL.name)
        return runCatching { VoiceMode.valueOf(saved.orEmpty()) }
            .getOrDefault(VoiceMode.AUTO_BILINGUAL)
    }

    private fun keyFor(type: BrainProviderType, suffix: String): String =
        "brain_${type.name}_$suffix"

    companion object {
        private const val PREFS_NAME = "skydive_brain_config"
        private const val KEY_ACTIVE_BRAIN = "active_brain_type"
        private const val KEY_VOICE_MODE = "voice_mode"
        private const val SUFFIX_API_KEY = "api_key"
        private const val SUFFIX_BASE_URL = "base_url"
        private const val SUFFIX_MODEL = "model_id"
        private const val SUFFIX_VISION = "supports_vision"

        val DEFAULT_PROFILES: List<BrainProfile> = listOf(
            BrainProfile(
                type = BrainProviderType.LOCAL_FAST,
                displayName = "Local Instant L1",
                displayNameZh = "本地毫秒级引擎",
                baseUrl = "",
                modelId = "l1-instant-local",
                apiKey = "",
                supportsVision = false,
                isLocalOnly = true
            ),
            BrainProfile(
                type = BrainProviderType.GEMINI,
                displayName = "Google Gemini",
                displayNameZh = "Google Gemini",
                baseUrl = "https://generativelanguage.googleapis.com/v1beta",
                modelId = "gemini-2.5-flash",
                apiKey = "",
                supportsVision = true,
                isLocalOnly = false
            ),
            BrainProfile(
                type = BrainProviderType.OPENAI,
                displayName = "OpenAI GPT",
                displayNameZh = "OpenAI GPT",
                baseUrl = "https://api.openai.com/v1",
                modelId = "gpt-4o-mini",
                apiKey = "",
                supportsVision = true,
                isLocalOnly = false
            ),
            BrainProfile(
                type = BrainProviderType.ANTHROPIC,
                displayName = "Anthropic Claude",
                displayNameZh = "Anthropic Claude",
                baseUrl = "https://api.anthropic.com/v1",
                modelId = "claude-sonnet-4-20250514",
                apiKey = "",
                supportsVision = true,
                isLocalOnly = false
            ),
            BrainProfile(
                type = BrainProviderType.DEEPSEEK,
                displayName = "DeepSeek",
                displayNameZh = "深度求索 DeepSeek",
                baseUrl = "https://api.deepseek.com/v1",
                modelId = "deepseek-chat",
                apiKey = "",
                supportsVision = false,
                isLocalOnly = false
            ),
            BrainProfile(
                type = BrainProviderType.QWEN,
                displayName = "Alibaba Qwen",
                displayNameZh = "通义千问 Qwen",
                baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
                modelId = "qwen-vl-max",
                apiKey = "",
                supportsVision = true,
                isLocalOnly = false
            ),
            BrainProfile(
                type = BrainProviderType.ZHIPU_GLM,
                displayName = "Zhipu GLM / AutoGLM",
                displayNameZh = "智谱 GLM / AutoGLM",
                baseUrl = "https://open.bigmodel.cn/api/paas/v4",
                modelId = "glm-4v-flash",
                apiKey = "",
                supportsVision = true,
                isLocalOnly = false
            ),
            BrainProfile(
                type = BrainProviderType.DOUBAO_UITARS,
                displayName = "Doubao / UI-TARS",
                displayNameZh = "豆包 / UI-TARS",
                baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
                modelId = "doubao-1-5-ui-tars-250428",
                apiKey = "",
                supportsVision = true,
                isLocalOnly = false
            ),
            BrainProfile(
                type = BrainProviderType.OPENROUTER,
                displayName = "OpenRouter",
                displayNameZh = "OpenRouter 多模型",
                baseUrl = "https://openrouter.ai/api/v1",
                modelId = "google/gemini-2.5-flash",
                apiKey = "",
                supportsVision = true,
                isLocalOnly = false
            ),
            BrainProfile(
                type = BrainProviderType.CUSTOM_OPENAI,
                displayName = "Custom / Local Ollama",
                displayNameZh = "自定义 / 局域网 Ollama",
                baseUrl = "http://127.0.0.1:11434/v1",
                modelId = "qwen2.5:7b",
                apiKey = "",
                supportsVision = false,
                isLocalOnly = false
            )
        )

        fun defaultProfile(type: BrainProviderType): BrainProfile =
            DEFAULT_PROFILES.first { it.type == type }

        fun createInMemory(): BrainConfigStore = BrainConfigStore(InMemoryKeyValueStorage())
    }
}
