package com.skydive.mobile.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.Vad
import com.skydive.mobile.brain.BrainRegistry
import com.skydive.mobile.core.BrainProfile
import com.skydive.mobile.core.BrainProviderType
import com.skydive.mobile.core.VoiceMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Multi-engine resilient bilingual (Chinese + English) voice capture pipeline for Landsoar.
 *
 * - **Primary Engine 0 (Default)**: On-device **Alibaba SenseVoice-Small int8 + Silero Neural VAD**
 *   ([OfflineSherpaAsrEngine]) with clean OEM `VOICE_RECOGNITION` front-end (no stacked software NS),
 *   DC-offset + soft peak normalization, ~70–120ms CPU decoding, and `<1ms` [SpeechPostProcessor].
 * - **Fallback Engine 1**: Android System Streaming [SpeechRecognizer] (when offline assets
 *   unavailable and a bindable system RecognitionService exists).
 * - **Fallback Engine 2**: Direct 16kHz PCM [AudioRecord] + adaptive RMS VAD + strictly validated
 *   single-key cloud ASR (Gemini / Qwen Omni / Zhipu GLM / OpenRouter / OpenAI).
 */
class BilingualSpeechRecognizer(
    context: Context,
    private val audioFocusAecHelper: AudioFocusAecHelper,
    private val voiceModeProvider: () -> VoiceMode,
    private val brainsProvider: () -> Pair<BrainProfile, List<BrainProfile>>,
    private val listener: Listener
) {

    enum class ActiveEngine(val label: String) {
        OFFLINE_SHERPA("离线 SenseVoice 高精双语 / Offline SenseVoice"),
        SYSTEM_ASR("系统流式语音 / System ASR"),
        AUDIO_RECORD_VAD("直录VAD云端引擎 / Direct Mic VAD"),
        UNAVAILABLE("点麦克风自动授权 / Mic Ready on Tap")
    }

    interface Listener {
        fun onEngineChanged(engine: ActiveEngine, detail: String)
        fun onListeningChanged(isListening: Boolean)
        fun onAudioLevel(normalizedLevel: Float)
        fun onPartialTranscript(text: String)
        fun onSpeculativeCommand(command: String)
        fun onFinalTranscript(text: String)
        fun onStatusMessage(message: String)
        fun onError(message: String, recoverable: Boolean, detail: String = "")
    }

    companion object {
        private const val TAG = "LandsoarVoice"
        private const val SAMPLE_RATE_HZ = 16_000
        private const val VAD_WINDOW_SAMPLES = OfflineSherpaAsrEngine.VAD_WINDOW_SIZE // 512 (32ms)
        private const val FRAME_SAMPLES = 320 // 20ms @ 16kHz (for legacy fallback RMS VAD)
        private const val FRAME_BYTES = FRAME_SAMPLES * 2
        private const val CALIBRATION_FRAMES = 8
        private const val PRE_ROLL_FRAMES = 15
        private const val MIN_SPEECH_RMS = 160.0
        private const val MAX_ADAPTIVE_THRESHOLD = 1800.0
        private const val MIN_VOICED_FRAMES = 5
        private const val SILENCE_END_FRAMES = 18
        private const val MIN_MANUAL_COMMIT_MS = 280L
        private const val MIN_MANUAL_COMMIT_SAMPLES = (SAMPLE_RATE_HZ * MIN_MANUAL_COMMIT_MS / 1000L).toInt()
        private const val MIN_MANUAL_COMMIT_BYTES = MIN_MANUAL_COMMIT_SAMPLES * 2
        private const val MAX_UTTERANCE_MS = 12_000L
        private const val MAX_ROLLING_SAMPLES = (SAMPLE_RATE_HZ * MAX_UTTERANCE_MS / 1000L).toInt()
        private const val MAX_ROLLING_BYTES = MAX_ROLLING_SAMPLES * 2
        private const val IDLE_TIMEOUT_MS = 8_500L

        private val SPECULATIVE_EXACT_COMMANDS: Set<String> = setOf(
            "返回", "后退", "返回上一页",
            "回桌面", "回到桌面", "去桌面", "返回桌面",
            "最近任务", "多任务",
            "下拉通知", "打开通知栏",
            "往下滑", "向下滑", "下滑", "往下翻", "下一页",
            "往上滑", "向上滑", "上滑", "往上翻", "上一页",
            "往左滑", "左滑", "往右滑", "右滑",
            "跳过广告", "关闭广告",
            "停止", "暂停", "别动", "取消任务",
            "go back", "back", "go home", "home screen",
            "recents", "recent apps", "notifications",
            "scroll down", "page down", "swipe up",
            "scroll up", "page up", "swipe down",
            "swipe left", "swipe right",
            "skip ad", "dismiss ad",
            "stop", "cancel", "abort"
        )

        fun matchSpeculativeCommand(partial: String): String? {
            val normalized = partial.trim()
                .lowercase()
                .replace(Regex("[\\p{Punct}\\u3000-\\u303F\\uFF00-\\uFFEF]+"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (normalized.isEmpty()) return null
            return if (normalized in SPECULATIVE_EXACT_COMMANDS) normalized else null
        }

        fun buildWavBytes(
            pcmData: ByteArray,
            sampleRate: Int = SAMPLE_RATE_HZ,
            channels: Int = 1,
            bitsPerSample: Int = 16
        ): ByteArray {
            val byteRate = sampleRate * channels * bitsPerSample / 8
            val blockAlign = (channels * bitsPerSample / 8).toShort()
            val totalDataLen = pcmData.size + 36
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(totalDataLen)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1)
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(byteRate)
                putShort(blockAlign)
                putShort(bitsPerSample.toShort())
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(pcmData.size)
            }.array()

            val out = ByteArray(44 + pcmData.size)
            System.arraycopy(header, 0, out, 0, 44)
            System.arraycopy(pcmData, 0, out, 44, pcmData.size)
            return out
        }

        private fun audioSourceName(source: Int): String = when (source) {
            MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
            MediaRecorder.AudioSource.MIC -> "MIC"
            MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
            else -> "SOURCE_$source"
        }
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(28, TimeUnit.SECONDS)
        .writeTimeout(22, TimeUnit.SECONDS)
        .build()

    val sherpaEngine: OfflineSherpaAsrEngine = OfflineSherpaAsrEngine(appContext) {
        mainHandler.post {
            if (!listeningFlag.get()) {
                probeAndReportEngineStatus()
            }
        }
    }

    private val listeningFlag = AtomicBoolean(false)
    private val forceVadFallback = AtomicBoolean(false)
    private val commitRequested = AtomicBoolean(false)

    private var speechRecognizer: SpeechRecognizer? = null
    private var captureJob: Job? = null
    private var activeEngine: ActiveEngine = ActiveEngine.OFFLINE_SHERPA
    private var systemAsrConsecutiveFailures = 0

    @Volatile
    private var speculativeFiredForSession = false

    @Volatile
    private var lastSpeculativeCommand: String? = null

    val isSystemAsrAvailable: Boolean
        get() = runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)

    fun isDefaultSystemAsrBindable(): Boolean {
        if (!isSystemAsrAvailable) return false

        val defaultCheck: Boolean? = runCatching {
            val defaultFlat = Settings.Secure.getString(
                appContext.contentResolver,
                "voice_recognition_service"
            )
            if (defaultFlat.isNullOrBlank()) return@runCatching null
            val comp = ComponentName.unflattenFromString(defaultFlat) ?: return@runCatching null
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getServiceInfo(
                    comp,
                    PackageManager.ComponentInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getServiceInfo(comp, 0)
            }
            val requiresPrivilegedPerm = info.permission == "android.permission.BIND_VOICE_INTERACTION"
            info.enabled && info.exported && !requiresPrivilegedPerm
        }.getOrNull()

        if (defaultCheck == false) return false
        if (defaultCheck == true) return true

        return runCatching {
            val queryIntent = Intent(RecognitionService.SERVICE_INTERFACE)
            val services = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.queryIntentServices(
                    queryIntent,
                    PackageManager.ResolveInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.queryIntentServices(queryIntent, 0)
            }
            services.any { ri ->
                val si = ri.serviceInfo ?: return@any false
                si.enabled &&
                    si.exported &&
                    si.permission != "android.permission.BIND_VOICE_INTERACTION"
            }
        }.getOrDefault(false)
    }

    val currentEngine: ActiveEngine
        get() = activeEngine

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun probeAndReportEngineStatus(): String {
        val (activeBrain, allBrains) = brainsProvider()

        if (!hasRecordAudioPermission()) {
            activeEngine = ActiveEngine.UNAVAILABLE
            val msg = when (sherpaEngine.loadState.value) {
                is OfflineSherpaAsrEngine.LoadState.Ready ->
                    "点击麦克风即刻说话 · 离线 SenseVoice 高精双语已就绪"
                else ->
                    "点击麦克风即刻说话 · Landsoar 双语语音待命"
            }
            listener.onEngineChanged(activeEngine, msg)
            return msg
        }

        // Primary Engine 0: Alibaba SenseVoice-Small int8 + Silero Neural VAD
        when (val state = sherpaEngine.loadState.value) {
            is OfflineSherpaAsrEngine.LoadState.Ready -> {
                activeEngine = ActiveEngine.OFFLINE_SHERPA
                val vadTag = if (sherpaEngine.hasSileroVad) "Silero VAD" else "RMS VAD"
                val msg = "离线 SenseVoice 高精语音就绪 ($vadTag) · 当前大脑: ${activeBrain.displayNameZh}"
                Log.i(TAG, "Engine probe: SENSEVOICE READY (${state.loadTimeMs}ms, vad=$vadTag, brain=${activeBrain.type})")
                listener.onEngineChanged(activeEngine, msg)
                return msg
            }
            is OfflineSherpaAsrEngine.LoadState.Loading -> {
                activeEngine = ActiveEngine.OFFLINE_SHERPA
                val msg = "离线 SenseVoice 高精语音加载中…"
                listener.onEngineChanged(activeEngine, msg)
                return msg
            }
            is OfflineSherpaAsrEngine.LoadState.Failed -> {
                Log.w(TAG, "SenseVoice unavailable (${state.reason}), probing fallbacks")
            }
        }

        val bindable = isDefaultSystemAsrBindable()
        if (!bindable) {
            forceVadFallback.set(true)
        }
        if (bindable && !forceVadFallback.get()) {
            activeEngine = ActiveEngine.SYSTEM_ASR
            val msg = "系统流式语音就绪 / System Streaming ASR"
            listener.onEngineChanged(activeEngine, msg)
            return msg
        }

        activeEngine = ActiveEngine.AUDIO_RECORD_VAD
        val audioProfile = findBestValidAudioProfile(activeBrain, allBrains)
        val msg = if (audioProfile != null) {
            "直录16kHz VAD · 语音通道: ${audioProfile.displayNameZh}"
        } else {
            "直录16kHz VAD · 当前大脑(${activeBrain.displayNameZh})为纯文本模式"
        }
        listener.onEngineChanged(activeEngine, msg)
        return msg
    }

    fun startListening() {
        if (!hasRecordAudioPermission()) {
            activeEngine = ActiveEngine.UNAVAILABLE
            Log.w(TAG, "startListening blocked: RECORD_AUDIO not granted")
            listener.onEngineChanged(activeEngine, "等待麦克风授权")
            listener.onError(
                message = "需要麦克风权限才能语音控屏",
                recoverable = false,
                detail = "RECORD_AUDIO missing"
            )
            return
        }
        if (audioFocusAecHelper.isMicBlockedByTts()) {
            Log.i(TAG, "startListening deferred: mic blocked by active TTS")
            listener.onStatusMessage("播报中，稍候自动恢复收音")
            return
        }
        if (!listeningFlag.compareAndSet(false, true)) {
            Log.d(TAG, "startListening ignored: already listening")
            return
        }

        speculativeFiredForSession = false
        lastSpeculativeCommand = null
        commitRequested.set(false)

        if (sherpaEngine.isReady || sherpaEngine.isLoading) {
            Log.i(TAG, "Starting Engine 0: SenseVoice-Small + Silero VAD (ready=${sherpaEngine.isReady}, brain=${brainsProvider().first.type})")
            startOfflineSenseVoiceCapture()
            return
        }

        if (!isDefaultSystemAsrBindable()) {
            forceVadFallback.set(true)
        }
        if (isSystemAsrAvailable && !forceVadFallback.get()) {
            Log.i(TAG, "Starting Fallback Engine 1: System SpeechRecognizer")
            startSystemSpeechRecognizer()
        } else {
            Log.i(TAG, "Starting Fallback Engine 2: Direct AudioRecord VAD + Cloud ASR")
            startAudioRecordVadFallback(reason = "直录VAD已开启")
        }
    }

    fun stopListening(commitAudio: Boolean = false) {
        if (commitAudio &&
            (activeEngine == ActiveEngine.OFFLINE_SHERPA || activeEngine == ActiveEngine.AUDIO_RECORD_VAD) &&
            listeningFlag.get()
        ) {
            Log.i(TAG, "Manual commit requested for engine=$activeEngine")
            commitRequested.set(true)
            return
        }
        if (commitAudio && activeEngine == ActiveEngine.SYSTEM_ASR && listeningFlag.get()) {
            Log.i(TAG, "Manual stopListening commit for System SpeechRecognizer")
            mainHandler.post {
                runCatching { speechRecognizer?.stopListening() }
            }
            return
        }

        Log.i(TAG, "Cancelling voice capture session (engine=$activeEngine)")
        listeningFlag.set(false)
        commitRequested.set(false)
        captureJob?.cancel()
        captureJob = null

        mainHandler.post {
            runCatching {
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            }
            speechRecognizer = null
        }

        audioFocusAecHelper.abandonCaptureFocus()
        listener.onAudioLevel(0f)
        listener.onListeningChanged(false)
    }

    fun resetSystemAsrPreference() {
        forceVadFallback.set(false)
        systemAsrConsecutiveFailures = 0
        probeAndReportEngineStatus()
    }

    fun destroy() {
        stopListening(commitAudio = false)
        sherpaEngine.release()
    }

    // -------------------------------------------------------------------------
    // Primary Engine 0: Silero Neural VAD + Alibaba SenseVoice-Small int8
    // -------------------------------------------------------------------------

    private fun startOfflineSenseVoiceCapture() {
        activeEngine = ActiveEngine.OFFLINE_SHERPA
        val activeBrainName = brainsProvider().first.displayNameZh
        listener.onEngineChanged(
            activeEngine,
            "离线 SenseVoice 高精语音 · 当前大脑: $activeBrainName"
        )
        listener.onListeningChanged(true)

        captureJob?.cancel()
        captureJob = scope.launch {
            if (!sherpaEngine.isReady) {
                withContext(Dispatchers.Main) {
                    listener.onStatusMessage("正在加载高精语音模型…")
                }
                val loaded = sherpaEngine.awaitReady(timeoutMs = 15_000L)
                if (!loaded) {
                    if (!listeningFlag.get()) return@launch
                    Log.w(TAG, "SenseVoice did not become ready; falling back to Engine 1/2")
                    withContext(Dispatchers.Main) {
                        if (!isDefaultSystemAsrBindable()) forceVadFallback.set(true)
                        if (isSystemAsrAvailable && !forceVadFallback.get()) {
                            startSystemSpeechRecognizer()
                        } else {
                            startAudioRecordVadFallback(reason = "离线引擎未就绪，已切换直录VAD")
                        }
                    }
                    return@launch
                }
            }
            runSenseVoiceCaptureLoop()
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun runSenseVoiceCaptureLoop() {
        var audioRecord: AudioRecord? = null
        var chosenSource = -1
        var effects: AudioFocusAecHelper.AttachedAudioEffects? = null
        var vad: Vad? = null

        val rollingChunks = ArrayDeque<FloatArray>()
        var rollingSamplesCount = 0
        var capturedSamples: FloatArray = FloatArray(0)
        var peakRms = 0.0
        var speechDetectedByVad = false
        var stopReason = "cancelled"
        val startElapsed = SystemClock.elapsedRealtime()

        try {
            val (rec, src) = openBestAudioRecord()
            audioRecord = rec
            chosenSource = src
            if (rec == null) {
                Log.e(TAG, "AudioRecord initialization failed for SenseVoice")
                withContext(Dispatchers.Main) {
                    listener.onError(
                        message = "无法打开麦克风(可能被其他应用占用)",
                        recoverable = false,
                        detail = "AudioRecord init failed"
                    )
                }
                return
            }

            vad = sherpaEngine.createVad(
                threshold = 0.45f,
                minSilenceDuration = 0.45f,
                minSpeechDuration = 0.20f,
                maxSpeechDuration = 12.0f
            )

            audioFocusAecHelper.requestCaptureFocus(useVoiceCommunicationMode = false) {
                stopListening(commitAudio = false)
            }
            // Keep VOICE_RECOGNITION front-end completely clean (no stacked NS/AGC clipping consonants!)
            effects = audioFocusAecHelper.attachAudioEffects(rec.audioSessionId, chosenSource)
            rec.startRecording()

            Log.i(
                TAG,
                "SenseVoice capture started: source=${audioSourceName(chosenSource)}, " +
                    "sileroVad=${vad != null}, sampleRate=$SAMPLE_RATE_HZ"
            )
            withContext(Dispatchers.Main) {
                listener.onStatusMessage("正在聆听…")
            }

            val shortChunk = ShortArray(VAD_WINDOW_SAMPLES)
            var speechStartElapsed = 0L

            // Fallback RMS endpoint state if Silero VAD asset were ever absent
            var fallbackSilentChunks = 0
            var fallbackVoicedChunks = 0

            while (coroutineContext.isActive && listeningFlag.get()) {
                val read = rec.read(shortChunk, 0, shortChunk.size, AudioRecord.READ_BLOCKING)
                if (read <= 0) continue

                if (audioFocusAecHelper.isMicBlockedByTts()) {
                    listener.onAudioLevel(0f)
                    continue
                }

                val rms = computeRms(shortChunk, read)
                if (rms > peakRms) peakRms = rms
                val normalized = (rms / 2400.0).toFloat().coerceIn(0f, 1f)
                listener.onAudioLevel(normalized)

                val floatChunk = FloatArray(read) { i -> shortChunk[i] / 32768.0f }
                rollingChunks.addLast(floatChunk)
                rollingSamplesCount += floatChunk.size
                while (rollingSamplesCount > MAX_ROLLING_SAMPLES && rollingChunks.isNotEmpty()) {
                    rollingSamplesCount -= rollingChunks.removeFirst().size
                }

                val now = SystemClock.elapsedRealtime()

                if (vad != null && read == VAD_WINDOW_SAMPLES) {
                    vad.acceptWaveform(floatChunk)

                    if (!speechDetectedByVad && vad.isSpeechDetected()) {
                        speechDetectedByVad = true
                        speechStartElapsed = now
                        Log.i(TAG, "Silero VAD speech start (rms=${rms.toInt()})")
                        withContext(Dispatchers.Main) {
                            listener.onPartialTranscript("正在听您说话…")
                        }
                    }

                    if (!vad.empty()) {
                        capturedSamples = drainVadSegments(vad)
                        stopReason = "silero_vad_endpoint"
                        break
                    }

                    if (commitRequested.get()) {
                        vad.flush()
                        capturedSamples = if (!vad.empty()) {
                            drainVadSegments(vad)
                        } else if (rollingSamplesCount >= MIN_MANUAL_COMMIT_SAMPLES) {
                            flattenFloatChunks(rollingChunks, rollingSamplesCount)
                        } else {
                            FloatArray(0)
                        }
                        stopReason = "manual_commit"
                        break
                    }

                    if (!speechDetectedByVad && (now - startElapsed) >= IDLE_TIMEOUT_MS) {
                        stopReason = "idle_timeout"
                        break
                    }
                    if (speechDetectedByVad && (now - speechStartElapsed) >= MAX_UTTERANCE_MS) {
                        vad.flush()
                        capturedSamples = if (!vad.empty()) {
                            drainVadSegments(vad)
                        } else {
                            flattenFloatChunks(rollingChunks, rollingSamplesCount)
                        }
                        stopReason = "max_duration"
                        break
                    }
                } else {
                    // Safety RMS fallback if Silero VAD wasn't available
                    val isVoiced = rms >= MIN_SPEECH_RMS
                    if (isVoiced) {
                        if (!speechDetectedByVad) {
                            speechDetectedByVad = true
                            speechStartElapsed = now
                            withContext(Dispatchers.Main) {
                                listener.onPartialTranscript("正在听您说话…")
                            }
                        }
                        fallbackVoicedChunks++
                        fallbackSilentChunks = 0
                    } else if (speechDetectedByVad) {
                        fallbackSilentChunks++
                    }

                    if (speechDetectedByVad && fallbackVoicedChunks >= 4 && fallbackSilentChunks >= 14) {
                        capturedSamples = flattenFloatChunks(rollingChunks, rollingSamplesCount)
                        stopReason = "rms_endpoint"
                        break
                    }
                    if (commitRequested.get()) {
                        capturedSamples = if (rollingSamplesCount >= MIN_MANUAL_COMMIT_SAMPLES) {
                            flattenFloatChunks(rollingChunks, rollingSamplesCount)
                        } else {
                            FloatArray(0)
                        }
                        stopReason = "manual_commit"
                        break
                    }
                    if (!speechDetectedByVad && (now - startElapsed) >= IDLE_TIMEOUT_MS) {
                        stopReason = "idle_timeout"
                        break
                    }
                    if (speechDetectedByVad && (now - speechStartElapsed) >= MAX_UTTERANCE_MS) {
                        capturedSamples = flattenFloatChunks(rollingChunks, rollingSamplesCount)
                        stopReason = "max_duration"
                        break
                    }
                }
            }

            runCatching { rec.stop() }
        } catch (e: SecurityException) {
            Log.e(TAG, "SenseVoice capture SecurityException", e)
            withContext(Dispatchers.Main) {
                listener.onError("需要麦克风权限", false, "SecurityException: ${e.message}")
            }
            return
        } catch (e: Exception) {
            Log.e(TAG, "SenseVoice capture error", e)
            withContext(Dispatchers.Main) {
                listener.onError("语音采集异常: ${e.message}", true, e.stackTraceToString().take(200))
            }
            return
        } finally {
            runCatching { vad?.release() }
            effects?.release()
            runCatching { audioRecord?.release() }
            audioFocusAecHelper.abandonCaptureFocus()
            listeningFlag.set(false)
            commitRequested.set(false)
            withContext(Dispatchers.Main) {
                listener.onAudioLevel(0f)
                listener.onListeningChanged(false)
            }
        }

        if (stopReason == "cancelled") return

        if (capturedSamples.size < SAMPLE_RATE_HZ / 5) { // < 200ms
            val quietMsg = "未听清语音内容 (峰值音量 ${peakRms.toInt()})，请靠近麦克风再试一次"
            Log.i(TAG, "SenseVoice capture too short: reason=$stopReason, samples=${capturedSamples.size}, peakRms=${peakRms.toInt()}")
            withContext(Dispatchers.Main) {
                listener.onPartialTranscript("")
                listener.onError(
                    message = quietMsg,
                    recoverable = true,
                    detail = "reason=$stopReason samples=${capturedSamples.size} peakRms=${peakRms.toInt()}"
                )
            }
            return
        }

        withContext(Dispatchers.Main) {
            listener.onPartialTranscript("正在识别…")
        }

        val output = sherpaEngine.recognizeFloatSamples(capturedSamples)
        val cleaned = output.cleanText.trim()

        withContext(Dispatchers.Main) {
            if (cleaned.isEmpty()) {
                listener.onPartialTranscript("")
                listener.onError(
                    message = "未识别到清晰语句，请再说一次",
                    recoverable = true,
                    detail = "SenseVoice empty (decodeMs=${output.decodeMs}, samples=${capturedSamples.size})"
                )
            } else {
                listener.onPartialTranscript(cleaned)
                listener.onFinalTranscript(cleaned)
            }
        }
    }

    private fun drainVadSegments(vad: Vad): FloatArray {
        val parts = mutableListOf<FloatArray>()
        var total = 0
        while (!vad.empty()) {
            val seg = vad.front()
            vad.pop()
            if (seg.samples.isNotEmpty()) {
                parts.add(seg.samples)
                total += seg.samples.size
            }
        }
        if (parts.isEmpty()) return FloatArray(0)
        if (parts.size == 1) return parts[0]
        val out = FloatArray(total)
        var offset = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, offset, p.size)
            offset += p.size
        }
        return out
    }

    private fun flattenFloatChunks(chunks: ArrayDeque<FloatArray>, totalSize: Int): FloatArray {
        val out = FloatArray(totalSize)
        var offset = 0
        for (c in chunks) {
            val copyLen = minOf(c.size, totalSize - offset)
            if (copyLen <= 0) break
            System.arraycopy(c, 0, out, offset, copyLen)
            offset += copyLen
        }
        return out
    }

    // -------------------------------------------------------------------------
    // Fallback Engine 1: Android System Native Streaming SpeechRecognizer
    // -------------------------------------------------------------------------

    private fun startSystemSpeechRecognizer() {
        activeEngine = ActiveEngine.SYSTEM_ASR
        listener.onEngineChanged(activeEngine, "系统流式语音识别中")
        listener.onListeningChanged(true)

        mainHandler.post {
            if (!listeningFlag.get()) return@post
            runCatching {
                speechRecognizer?.destroy()
                val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
                speechRecognizer = recognizer
                recognizer.setRecognitionListener(createRecognitionListener())

                audioFocusAecHelper.requestCaptureFocus(useVoiceCommunicationMode = false) {
                    stopListening(commitAudio = false)
                }

                val intent = buildRecognizerIntent(voiceModeProvider())
                recognizer.startListening(intent)
            }.onFailure { e ->
                Log.w(TAG, "System SpeechRecognizer failed to start, falling back to AudioRecord VAD", e)
                forceVadFallback.set(true)
                speechRecognizer = null
                startAudioRecordVadFallback(reason = "已自动切换直录VAD")
            }
        }
    }

    private fun buildRecognizerIntent(mode: VoiceMode): Intent {
        val primaryLang = when (mode) {
            VoiceMode.CHINESE -> "zh-CN"
            VoiceMode.ENGLISH -> "en-US"
            VoiceMode.AUTO_BILINGUAL -> "zh-CN"
        }
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, primaryLang)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, primaryLang)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 650L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 450L)
            if (mode == VoiceMode.AUTO_BILINGUAL) {
                putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf("en-US", "zh-CN"))
            }
        }
    }

    private fun createRecognitionListener(): RecognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            listener.onStatusMessage("正在聆听…")
        }

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) {
            if (audioFocusAecHelper.isMicBlockedByTts()) {
                listener.onAudioLevel(0f)
                return
            }
            val normalized = ((rmsdB + 2f) / 10f).coerceIn(0f, 1f)
            listener.onAudioLevel(normalized)
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            listener.onAudioLevel(0f)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (audioFocusAecHelper.isMicBlockedByTts()) return
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val best = SpeechPostProcessor.process(matches?.firstOrNull().orEmpty())
            if (best.isEmpty()) return

            listener.onPartialTranscript(best)

            if (!speculativeFiredForSession) {
                val speculative = matchSpeculativeCommand(best)
                if (speculative != null) {
                    speculativeFiredForSession = true
                    lastSpeculativeCommand = speculative
                    listener.onSpeculativeCommand(speculative)
                    stopListening(commitAudio = false)
                }
            }
        }

        override fun onResults(results: Bundle?) {
            systemAsrConsecutiveFailures = 0
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val best = SpeechPostProcessor.process(matches?.firstOrNull().orEmpty())
            cleanupSystemAsrAfterSession()

            if (best.isEmpty()) {
                listener.onError("未识别到清晰语音，请重试", true, "System ASR empty result")
                return
            }

            if (speculativeFiredForSession) {
                val matched = matchSpeculativeCommand(best)
                if (matched != null && matched == lastSpeculativeCommand) return
            }

            listener.onPartialTranscript(best)
            listener.onFinalTranscript(best)
        }

        override fun onError(error: Int) {
            val isServiceFailure = error == SpeechRecognizer.ERROR_CLIENT ||
                error == SpeechRecognizer.ERROR_SERVER ||
                error == SpeechRecognizer.ERROR_AUDIO ||
                error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ||
                error == SpeechRecognizer.ERROR_NETWORK ||
                error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
                error == 12 ||
                error == 13 ||
                error == 14

            if (speculativeFiredForSession) {
                cleanupSystemAsrAfterSession()
                return
            }

            if (isServiceFailure) {
                systemAsrConsecutiveFailures++
                forceVadFallback.set(true)
                runCatching { speechRecognizer?.destroy() }
                speechRecognizer = null
                audioFocusAecHelper.abandonCaptureFocus()
                if (listeningFlag.get()) {
                    startAudioRecordVadFallback(reason = "已自动切换直录VAD")
                }
                return
            }

            cleanupSystemAsrAfterSession()
            if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                systemAsrConsecutiveFailures++
                if (systemAsrConsecutiveFailures >= 2) forceVadFallback.set(true)
                listener.onError("未检测到有效语音，请靠近麦克风重试", true, "System ASR error=$error")
            } else {
                listener.onError("语音识别中断(code=$error)", true, "System ASR error=$error")
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun cleanupSystemAsrAfterSession() {
        listeningFlag.set(false)
        mainHandler.post {
            runCatching { speechRecognizer?.destroy() }
            speechRecognizer = null
        }
        audioFocusAecHelper.abandonCaptureFocus()
        listener.onAudioLevel(0f)
        listener.onListeningChanged(false)
    }

    // -------------------------------------------------------------------------
    // Fallback Engine 2: Direct Mic AudioRecord (16kHz PCM) + RMS VAD + Cloud ASR
    // -------------------------------------------------------------------------

    private fun startAudioRecordVadFallback(reason: String) {
        activeEngine = ActiveEngine.AUDIO_RECORD_VAD
        val (activeBrain, allBrains) = brainsProvider()
        val audioProfile = findBestValidAudioProfile(activeBrain, allBrains)
        val engineLabel = if (audioProfile != null) {
            "直录16kHz VAD · 语音通道: ${audioProfile.displayNameZh}"
        } else {
            "直录16kHz VAD · 当前大脑(${activeBrain.displayNameZh})无云端语音通道"
        }
        listener.onEngineChanged(activeEngine, engineLabel)
        listener.onStatusMessage("$reason · 请说话")
        listener.onListeningChanged(true)

        captureJob?.cancel()
        captureJob = scope.launch {
            runVadCaptureAndTranscribe()
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun runVadCaptureAndTranscribe() {
        var audioRecord: AudioRecord? = null
        var chosenSource = -1
        var effects: AudioFocusAecHelper.AttachedAudioEffects? = null
        val vadPcmBuffer = ByteArrayOutputStream(SAMPLE_RATE_HZ * 2 * 4)
        val rollingFrames = ArrayDeque<ByteArray>()
        var rollingByteCount = 0

        var ambientRms = 0.0
        var speechThreshold = MIN_SPEECH_RMS
        var peakRms = 0.0
        var speechStarted = false
        var voicedFrames = 0
        var stopReason = "cancelled"
        var manualCommitFlag = false

        try {
            val (rec, src) = openBestAudioRecord()
            audioRecord = rec
            chosenSource = src
            if (rec == null) {
                withContext(Dispatchers.Main) {
                    listener.onError("无法打开麦克风(可能被其他应用占用)", false, "AudioRecord init failed")
                }
                return
            }

            audioFocusAecHelper.requestCaptureFocus(useVoiceCommunicationMode = false) {
                stopListening(commitAudio = false)
            }
            effects = audioFocusAecHelper.attachAudioEffects(rec.audioSessionId, chosenSource)
            rec.startRecording()

            val shortFrame = ShortArray(FRAME_SAMPLES)
            val preRollQueue = ArrayDeque<ByteArray>(PRE_ROLL_FRAMES + 1)

            var calibrationFrames = 0
            var ambientRmsSum = 0.0
            var consecutiveSilenceFrames = 0
            val startElapsed = SystemClock.elapsedRealtime()
            var speechStartElapsed = 0L

            while (coroutineContext.isActive && listeningFlag.get()) {
                val read = rec.read(shortFrame, 0, shortFrame.size, AudioRecord.READ_BLOCKING)
                if (read <= 0) continue

                if (audioFocusAecHelper.isMicBlockedByTts()) {
                    listener.onAudioLevel(0f)
                    continue
                }

                val rms = computeRms(shortFrame, read)
                if (rms > peakRms) peakRms = rms
                val normalized = (rms / 2400.0).toFloat().coerceIn(0f, 1f)
                listener.onAudioLevel(normalized)

                val frameBytes = shortsToLittleEndianBytes(shortFrame, read)
                rollingFrames.addLast(frameBytes)
                rollingByteCount += frameBytes.size
                while (rollingByteCount > MAX_ROLLING_BYTES && rollingFrames.isNotEmpty()) {
                    rollingByteCount -= rollingFrames.removeFirst().size
                }

                if (!speechStarted && calibrationFrames < CALIBRATION_FRAMES) {
                    ambientRmsSum += rms
                    calibrationFrames++
                    if (calibrationFrames == CALIBRATION_FRAMES) {
                        ambientRms = ambientRmsSum / CALIBRATION_FRAMES
                        speechThreshold = maxOf(ambientRms * 1.8, MIN_SPEECH_RMS)
                            .coerceAtMost(MAX_ADAPTIVE_THRESHOLD)
                    }
                }

                val now = SystemClock.elapsedRealtime()
                val isVoiced = rms >= speechThreshold

                if (!speechStarted) {
                    preRollQueue.addLast(frameBytes)
                    while (preRollQueue.size > PRE_ROLL_FRAMES) preRollQueue.removeFirst()
                    if (isVoiced) {
                        speechStarted = true
                        speechStartElapsed = now
                        voicedFrames = 1
                        consecutiveSilenceFrames = 0
                        for (pre in preRollQueue) vadPcmBuffer.write(pre)
                        preRollQueue.clear()
                        withContext(Dispatchers.Main) {
                            listener.onPartialTranscript("正在听您说话…")
                        }
                    } else if (commitRequested.get()) {
                        manualCommitFlag = true
                        stopReason = "manual_commit_low_rms"
                        break
                    } else if (now - startElapsed > IDLE_TIMEOUT_MS) {
                        stopReason = "idle_timeout"
                        break
                    }
                } else {
                    vadPcmBuffer.write(frameBytes)
                    if (isVoiced) {
                        voicedFrames++
                        consecutiveSilenceFrames = 0
                    } else {
                        consecutiveSilenceFrames++
                    }

                    val elapsedSpeech = now - speechStartElapsed
                    if (voicedFrames >= MIN_VOICED_FRAMES && consecutiveSilenceFrames >= SILENCE_END_FRAMES) {
                        stopReason = "vad_endpoint"
                        break
                    }
                    if (commitRequested.get()) {
                        manualCommitFlag = true
                        stopReason = "manual_commit"
                        break
                    }
                    if (elapsedSpeech >= MAX_UTTERANCE_MS) {
                        stopReason = "max_duration"
                        break
                    }
                }
            }

            runCatching { rec.stop() }
        } catch (e: SecurityException) {
            withContext(Dispatchers.Main) {
                listener.onError("需要麦克风权限", false, "SecurityException: ${e.message}")
            }
            return
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                listener.onError("录音异常: ${e.message}", true, e.stackTraceToString().take(200))
            }
            return
        } finally {
            effects?.release()
            runCatching { audioRecord?.release() }
            audioFocusAecHelper.abandonCaptureFocus()
            listeningFlag.set(false)
            commitRequested.set(false)
            withContext(Dispatchers.Main) {
                listener.onAudioLevel(0f)
                listener.onListeningChanged(false)
            }
        }

        val pcmBytes: ByteArray = when {
            speechStarted && vadPcmBuffer.size() >= MIN_MANUAL_COMMIT_BYTES / 2 -> vadPcmBuffer.toByteArray()
            manualCommitFlag && rollingByteCount >= MIN_MANUAL_COMMIT_BYTES -> {
                val out = ByteArrayOutputStream(rollingByteCount)
                for (chunk in rollingFrames) out.write(chunk)
                out.toByteArray()
            }
            else -> ByteArray(0)
        }

        val durationSec = pcmBytes.size.toFloat() / (SAMPLE_RATE_HZ * 2f)
        if (pcmBytes.size < SAMPLE_RATE_HZ / 4) {
            val quietMsg = "声音太轻或未说话 (峰值音量 ${peakRms.toInt()})，请靠近麦克风再试一次"
            withContext(Dispatchers.Main) {
                listener.onPartialTranscript("")
                listener.onError(quietMsg, true, "reason=$stopReason peak=${peakRms.toInt()}")
            }
            return
        }

        val wavBytes = buildWavBytes(pcmBytes)
        withContext(Dispatchers.Main) {
            val transcribingMsg = "云端语音转写中 (${String.format(Locale.US, "%.1fs", durationSec)})…"
            listener.onPartialTranscript(transcribingMsg)
            listener.onStatusMessage(transcribingMsg)
        }

        val transcriptionStartNs = System.nanoTime()
        val transcriptionResult = transcribeWavAudio(wavBytes, voiceModeProvider())
        val transcriptionMs = ((System.nanoTime() - transcriptionStartNs) / 1_000_000L).coerceAtLeast(1L)

        withContext(Dispatchers.Main) {
            transcriptionResult.onSuccess { transcript ->
                val cleaned = SpeechPostProcessor.process(transcript)
                if (cleaned.isEmpty()) {
                    listener.onError("未听清语音内容，请再说一次", true, "Empty (${transcriptionMs}ms)")
                } else {
                    listener.onPartialTranscript(cleaned)
                    listener.onFinalTranscript(cleaned)
                }
            }.onFailure { err ->
                val msg = err.message ?: "语音转写失败"
                listener.onPartialTranscript("")
                listener.onStatusMessage(msg)
                listener.onError(msg, false, "Cloud ASR (${transcriptionMs}ms): $msg")
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openBestAudioRecord(): Pair<AudioRecord?, Int> {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(VAD_WINDOW_SAMPLES * 2 * 4)

        val preferredSources = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        )

        for (source in preferredSources) {
            val candidate = runCatching {
                AudioRecord(
                    source,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 4
                )
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate to source
            } else {
                runCatching { candidate?.release() }
            }
        }
        return null to -1
    }

    private fun findBestValidAudioProfile(
        activeBrain: BrainProfile,
        allBrains: List<BrainProfile>
    ): BrainProfile? {
        if (isValidAudioCandidate(activeBrain)) return activeBrain
        BrainRegistry.findBestAudioTranscriptionProfile(activeBrain, allBrains)
            ?.takeIf { isValidAudioCandidate(it) }
            ?.let { return it }
        return allBrains.firstOrNull { isValidAudioCandidate(it) }
    }

    private fun isValidAudioCandidate(profile: BrainProfile): Boolean =
        isAudioCapableType(profile.type) &&
            profile.apiKey.isNotBlank() &&
            BrainRegistry.validateKeyForProvider(profile.type, profile.apiKey) == null

    private fun transcribeWavAudio(wavBytes: ByteArray, mode: VoiceMode): Result<String> {
        val (activeBrain, allBrains) = brainsProvider()
        val bestPrimary = findBestValidAudioProfile(activeBrain, allBrains)

        val candidates = LinkedHashSet<BrainProfile>().apply {
            bestPrimary?.let { add(it) }
            BrainRegistry.findBestAudioTranscriptionProfile(activeBrain, allBrains)
                ?.takeIf { isValidAudioCandidate(it) }
                ?.let { add(it) }
            allBrains.filter { isValidAudioCandidate(it) }.forEach { add(it) }
        }

        val errors = mutableListOf<String>()
        for (profile in candidates) {
            val result = when (profile.type) {
                BrainProviderType.GEMINI -> transcribeWithGeminiNativeAudio(profile, wavBytes, mode)
                BrainProviderType.QWEN -> transcribeWithQwenOmniAudio(profile, wavBytes, mode)
                BrainProviderType.ZHIPU_GLM -> transcribeWithZhipuAsr(profile, wavBytes, mode)
                BrainProviderType.OPENROUTER -> transcribeWithOpenRouterAudio(profile, wavBytes, mode)
                BrainProviderType.OPENAI,
                BrainProviderType.CUSTOM_OPENAI -> transcribeWithOpenAiAudioEndpoint(profile, wavBytes, mode, "whisper-1")
                else -> continue
            }
            if (result.isSuccess) return result
            val errMsg = result.exceptionOrNull()?.message ?: "unknown error"
            errors.add("语音通道(${profile.displayNameZh}): $errMsg")
        }

        if (errors.isNotEmpty()) {
            return Result.failure(
                IllegalStateException("当前大脑: ${activeBrain.displayNameZh} · ${errors.joinToString(" | ")}")
            )
        }

        val durationStr = String.format(
            Locale.US,
            "%.1fs",
            (wavBytes.size - 44).coerceAtLeast(0) / (SAMPLE_RATE_HZ * 2f)
        )
        return Result.failure(
            IllegalStateException(
                "当前大脑 ${activeBrain.displayNameZh} 无云端语音通道，且离线语音未就绪（已录 $durationStr）"
            )
        )
    }

    private fun isAudioCapableType(type: BrainProviderType): Boolean =
        type == BrainProviderType.GEMINI ||
            type == BrainProviderType.OPENAI ||
            type == BrainProviderType.QWEN ||
            type == BrainProviderType.ZHIPU_GLM ||
            type == BrainProviderType.OPENROUTER ||
            type == BrainProviderType.CUSTOM_OPENAI

    private fun transcribeWithGeminiNativeAudio(
        profile: BrainProfile,
        wavBytes: ByteArray,
        mode: VoiceMode
    ): Result<String> = runCatching {
        val baseUrl = profile.baseUrl.trimEnd('/')
        val model = profile.modelId.ifBlank { "gemini-2.5-flash" }
        val url = "$baseUrl/models/$model:generateContent?key=${profile.apiKey.trim()}"
        val base64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)

        val langInstruction = when (mode) {
            VoiceMode.CHINESE -> "The user is speaking Simplified Chinese (possibly with English app names)."
            VoiceMode.ENGLISH -> "The user is speaking English."
            VoiceMode.AUTO_BILINGUAL -> "The user may speak Simplified Chinese, English, or mixed Chinese-English."
        }

        val bodyJson = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray()
                            .put(
                                JSONObject().put(
                                    "text",
                                    "Transcribe this voice command verbatim. $langInstruction " +
                                        "Return ONLY the exact spoken text with no quotes, markdown, or extra explanation."
                                )
                            )
                            .put(
                                JSONObject().put(
                                    "inline_data",
                                    JSONObject()
                                        .put("mime_type", "audio/wav")
                                        .put("data", base64Audio)
                                )
                            )
                    )
                )
            )
            put("generationConfig", JSONObject().put("temperature", 0.0).put("maxOutputTokens", 128))
        }

        val request = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("HTTP ${response.code}: ${raw.take(140)}")
            JSONObject(raw).optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optString("text")
                .orEmpty()
                .trim()
        }
    }

    private fun transcribeWithQwenOmniAudio(
        profile: BrainProfile,
        wavBytes: ByteArray,
        mode: VoiceMode
    ): Result<String> {
        val baseUrl = profile.baseUrl.trimEnd('/')
        val url = "$baseUrl/chat/completions"
        val base64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val models = listOf("qwen-omni-turbo", "qwen2.5-omni-7b")
        val langHint = when (mode) {
            VoiceMode.CHINESE -> "请将语音逐字转写为简体中文指令，仅输出原话文本，不要解释或加引号。"
            VoiceMode.ENGLISH -> "Transcribe this English voice command verbatim. Output ONLY the spoken text."
            VoiceMode.AUTO_BILINGUAL -> "请将这段中英双语语音逐字转写，仅输出用户原话文本，不要任何解释或引号。"
        }

        var lastError: Throwable? = null
        for (model in models) {
            val streamAttempt = callQwenOmniChatCompletions(url, profile.apiKey.trim(), model, base64Audio, langHint, true)
            if (streamAttempt.isSuccess) return streamAttempt
            lastError = streamAttempt.exceptionOrNull()

            val nonStreamAttempt = callQwenOmniChatCompletions(url, profile.apiKey.trim(), model, base64Audio, langHint, false)
            if (nonStreamAttempt.isSuccess) return nonStreamAttempt
            lastError = nonStreamAttempt.exceptionOrNull()
        }
        return Result.failure(lastError ?: IllegalStateException("Qwen Omni 转写失败"))
    }

    private fun callQwenOmniChatCompletions(
        url: String,
        apiKey: String,
        model: String,
        base64Audio: String,
        prompt: String,
        stream: Boolean
    ): Result<String> = runCatching {
        val contentArray = JSONArray()
            .put(
                JSONObject()
                    .put("type", "input_audio")
                    .put("input_audio", JSONObject().put("data", "data:;base64,$base64Audio").put("format", "wav"))
            )
            .put(JSONObject().put("type", "text").put("text", prompt))

        val bodyJson = JSONObject().apply {
            put("model", model)
            put("modalities", JSONArray().put("text"))
            put("stream", stream)
            put("temperature", 0.0)
            put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", contentArray)))
        }

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("HTTP ${response.code} ($model): ${raw.take(140)}")
            if (stream) {
                parseSseContent(raw)
            } else {
                JSONObject(raw).optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
                    .trim()
            }
        }
    }

    private fun parseSseContent(rawSse: String): String {
        val sb = StringBuilder()
        for (line in rawSse.lineSequence()) {
            val trimmed = line.trim()
            if (!trimmed.startsWith("data:")) continue
            val payload = trimmed.removePrefix("data:").trim()
            if (payload.isEmpty() || payload == "[DONE]") continue
            runCatching {
                val obj = JSONObject(payload)
                val choice = obj.optJSONArray("choices")?.optJSONObject(0) ?: return@runCatching
                val deltaText = choice.optJSONObject("delta")?.optString("content").orEmpty()
                if (deltaText.isNotEmpty()) sb.append(deltaText)
                else {
                    val msgText = choice.optJSONObject("message")?.optString("content").orEmpty()
                    if (msgText.isNotEmpty()) sb.append(msgText)
                }
            }
        }
        return sb.toString().trim()
    }

    private fun transcribeWithZhipuAsr(
        profile: BrainProfile,
        wavBytes: ByteArray,
        mode: VoiceMode
    ): Result<String> {
        val first = transcribeWithOpenAiAudioEndpoint(profile, wavBytes, mode, "glm-asr-2512")
        if (first.isSuccess) return first
        return transcribeWithOpenAiAudioEndpoint(profile, wavBytes, mode, "glm-asr")
    }

    private fun transcribeWithOpenRouterAudio(
        profile: BrainProfile,
        wavBytes: ByteArray,
        mode: VoiceMode
    ): Result<String> = runCatching {
        val baseUrl = profile.baseUrl.trimEnd('/')
        val url = "$baseUrl/chat/completions"
        val model = profile.modelId.ifBlank { "google/gemini-2.5-flash" }
        val base64Audio = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val langInstruction = when (mode) {
            VoiceMode.CHINESE -> "The user is speaking Simplified Chinese."
            VoiceMode.ENGLISH -> "The user is speaking English."
            VoiceMode.AUTO_BILINGUAL -> "The user may speak Simplified Chinese, English, or mixed ZH/EN."
        }

        val contentArray = JSONArray()
            .put(JSONObject().put("type", "text").put("text", "Transcribe this voice command verbatim. $langInstruction Return ONLY the exact spoken text."))
            .put(JSONObject().put("type", "input_audio").put("input_audio", JSONObject().put("data", base64Audio).put("format", "wav")))

        val bodyJson = JSONObject().apply {
            put("model", model)
            put("temperature", 0.0)
            put("max_tokens", 128)
            put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", contentArray)))
        }

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${profile.apiKey.trim()}")
            .header("HTTP-Referer", "https://landsoar.app")
            .header("X-Title", "Landsoar")
            .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("HTTP ${response.code}: ${raw.take(140)}")
            JSONObject(raw).optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
                .orEmpty()
                .trim()
        }
    }

    private fun transcribeWithOpenAiAudioEndpoint(
        profile: BrainProfile,
        wavBytes: ByteArray,
        mode: VoiceMode,
        asrModel: String
    ): Result<String> = runCatching {
        val baseUrl = profile.baseUrl.trimEnd('/')
        val url = "$baseUrl/audio/transcriptions"

        val multipartBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "command.wav", wavBytes.toRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", asrModel)

        if (profile.type != BrainProviderType.ZHIPU_GLM) {
            when (mode) {
                VoiceMode.CHINESE -> multipartBuilder.addFormDataPart("language", "zh")
                VoiceMode.ENGLISH -> multipartBuilder.addFormDataPart("language", "en")
                VoiceMode.AUTO_BILINGUAL -> Unit
            }
        }

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${profile.apiKey.trim()}")
            .post(multipartBuilder.build())
            .build()

        httpClient.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("HTTP ${response.code} ($asrModel): ${raw.take(140)}")
            JSONObject(raw).optString("text").trim()
        }
    }

    private fun computeRms(samples: ShortArray, count: Int): Double {
        if (count <= 0) return 0.0
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble()
            sumSq += s * s
        }
        return sqrt(sumSq / count)
    }

    private fun shortsToLittleEndianBytes(samples: ShortArray, count: Int): ByteArray {
        val out = ByteArray(count * 2)
        for (i in 0 until count) {
            val v = samples[i].toInt()
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        return out
    }
}
