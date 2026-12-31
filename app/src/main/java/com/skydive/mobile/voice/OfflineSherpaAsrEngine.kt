package com.skydive.mobile.voice

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Primary Engine 0: On-Device Offline High-Accuracy Bilingual (Chinese + English + Cantonese)
 * ASR powered by **Alibaba FunAudioLLM SenseVoice-Small int8** + **Silero Neural VAD**
 * loaded directly from APK assets via `sherpa-onnx`.
 *
 * Delivers 3–4x lower Chinese/English WER than 2023 Zipformer with ~70–120ms CPU decoding,
 * built-in ITN + punctuation, zero cloud STT key requirement, and zero Google ASR dependency.
 */
class OfflineSherpaAsrEngine(
    context: Context,
    private val onStateChanged: (() -> Unit)? = null
) {

    sealed class LoadState {
        data object Loading : LoadState()
        data class Ready(val loadTimeMs: Long, val numThreads: Int) : LoadState()
        data class Failed(val reason: String) : LoadState()
    }

    data class RecognitionOutput(
        val rawText: String,
        val cleanText: String,
        val lang: String,
        val decodeMs: Long
    )

    companion object {
        private const val TAG = "LandsoarVoice"
        const val SAMPLE_RATE_HZ = 16_000
        const val VAD_WINDOW_SIZE = 512 // 32ms @ 16kHz required by Silero VAD

        private const val SENSE_VOICE_DIR = "sherpa-sense-voice"
        private const val SENSE_VOICE_MODEL = "$SENSE_VOICE_DIR/model.int8.onnx"
        private const val SENSE_VOICE_TOKENS = "$SENSE_VOICE_DIR/tokens.txt"

        private const val SILERO_VAD_DIR = "silero-vad"
        private const val SILERO_VAD_MODEL = "$SILERO_VAD_DIR/silero_vad_v5.onnx"
        private const val SILERO_VAD_SHA256 = "6b99cbfd39246b6706f98ec13c7c50c6b299181f2474fa05cbc8046acc274396"

        private const val TAIL_SILENCE_SAMPLES = 2_560 // 160ms silence tail for clean SenseVoice endings

        fun normalizeRecognizedText(raw: String): String = SpeechPostProcessor.process(raw)
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val released = AtomicBoolean(false)
    private val loadDeferred = CompletableDeferred<Boolean>()

    @Volatile
    private var recognizer: OfflineRecognizer? = null

    @Volatile
    private var sileroAssetPresent: Boolean = false

    private val _loadState = MutableStateFlow<LoadState>(LoadState.Loading)
    val loadState: StateFlow<LoadState> = _loadState.asStateFlow()

    val isReady: Boolean
        get() = _loadState.value is LoadState.Ready && recognizer != null && !released.get()

    val isLoading: Boolean
        get() = _loadState.value is LoadState.Loading && !released.get()

    val hasSileroVad: Boolean
        get() = sileroAssetPresent && !released.get()

    init {
        preloadAsync()
    }

    private fun preloadAsync() {
        scope.launch {
            val startMs = SystemClock.elapsedRealtime()
            try {
                val svFiles = appContext.assets.list(SENSE_VOICE_DIR)?.toSet().orEmpty()
                sileroAssetPresent = hasCompatibleSileroVad()

                if ("model.int8.onnx" !in svFiles || "tokens.txt" !in svFiles) {
                    val msg = "Missing SenseVoice assets in $SENSE_VOICE_DIR (found=$svFiles)"
                    Log.w(TAG, msg)
                    _loadState.value = LoadState.Failed(msg)
                    loadDeferred.complete(false)
                    onStateChanged?.invoke()
                    return@launch
                }

                val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
                val config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(
                        sampleRate = SAMPLE_RATE_HZ,
                        featureDim = 80
                    ),
                    modelConfig = OfflineModelConfig(
                        senseVoice = OfflineSenseVoiceModelConfig(
                            model = SENSE_VOICE_MODEL,
                            language = "auto",
                            useInverseTextNormalization = true
                        ),
                        tokens = SENSE_VOICE_TOKENS,
                        numThreads = threads,
                        debug = false,
                        provider = "cpu"
                    ),
                    decodingMethod = "greedy_search"
                )

                val instance = OfflineRecognizer(appContext.assets, config)
                val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)

                synchronized(lock) {
                    if (released.get()) {
                        runCatching { instance.release() }
                        loadDeferred.complete(false)
                        return@launch
                    }
                    recognizer = instance
                }

                _loadState.value = LoadState.Ready(loadTimeMs = elapsedMs, numThreads = threads)
                loadDeferred.complete(true)
                Log.i(
                    TAG,
                    "SenseVoice-Small int8 READY in ${elapsedMs}ms " +
                        "(threads=$threads, sileroVad=$sileroAssetPresent, itn=true, lang=auto)"
                )
                onStateChanged?.invoke()
            } catch (t: Throwable) {
                val msg = "${t.javaClass.simpleName}: ${t.message}"
                Log.e(TAG, "SenseVoice-Small initialization failed: $msg", t)
                _loadState.value = LoadState.Failed(msg)
                loadDeferred.complete(false)
                onStateChanged?.invoke()
            }
        }
    }

    private fun hasCompatibleSileroVad(): Boolean {
        // sherpa-onnx exits the process for an unsupported VAD graph before JNI can report an error.
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = runCatching {
            appContext.assets.open(SILERO_VAD_MODEL).use { input ->
                val buffer = ByteArray(8192)
                var count = input.read(buffer)
                while (count != -1) {
                    digest.update(buffer, 0, count)
                    count = input.read(buffer)
                }
            }
            digest.digest().joinToString("") { byte -> "%02x".format(byte) }
        }.getOrNull()
        if (hash == SILERO_VAD_SHA256) return true
        Log.w(TAG, "Silero v5 asset missing or incompatible; skipping native VAD")
        return false
    }

    suspend fun awaitReady(timeoutMs: Long = 15_000L): Boolean {
        if (isReady) return true
        if (_loadState.value is LoadState.Failed || released.get()) return false
        return withTimeoutOrNull(timeoutMs) { loadDeferred.await() } == true && isReady
    }

    /**
     * Creates an isolated Silero v5 VAD instance (1 CPU thread).
     * Caller MUST invoke `vad.release()` when its capture session ends.
     */
    fun createVad(
        threshold: Float = 0.45f,
        minSilenceDuration: Float = 0.45f,
        minSpeechDuration: Float = 0.20f,
        maxSpeechDuration: Float = 12.0f
    ): Vad? {
        if (!sileroAssetPresent || released.get()) return null
        return runCatching {
            val vadConfig = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = SILERO_VAD_MODEL,
                    threshold = threshold,
                    minSilenceDuration = minSilenceDuration,
                    minSpeechDuration = minSpeechDuration,
                    windowSize = VAD_WINDOW_SIZE,
                    maxSpeechDuration = maxSpeechDuration
                ),
                sampleRate = SAMPLE_RATE_HZ,
                numThreads = 1,
                provider = "cpu",
                debug = false
            )
            Vad(appContext.assets, vadConfig)
        }.onFailure { e ->
            Log.w(TAG, "Failed creating Silero VAD instance: ${e.message}")
        }.getOrNull()
    }

    /**
     * Decodes a 16kHz mono float PCM utterance (`-1f..1f`) with SenseVoice-Small int8 in ~70–120ms.
     * Applies DC-offset removal + soft peak normalization before decoding and [SpeechPostProcessor]
     * (<1ms) immediately after.
     */
    fun recognizeFloatSamples(rawSamples: FloatArray): RecognitionOutput {
        if (rawSamples.isEmpty() || released.get()) {
            return RecognitionOutput("", "", "", 0L)
        }
        val rec = recognizer ?: return RecognitionOutput("", "", "", 0L)

        val conditioned = AudioFocusAecHelper.preprocessPcmForAsr(rawSamples)
        val padded = FloatArray(conditioned.size + TAIL_SILENCE_SAMPLES)
        System.arraycopy(conditioned, 0, padded, 0, conditioned.size)

        val startNs = System.nanoTime()
        return synchronized(lock) {
            if (released.get()) return@synchronized RecognitionOutput("", "", "", 0L)
            runCatching {
                val stream = rec.createStream()
                val result = try {
                    stream.acceptWaveform(padded, SAMPLE_RATE_HZ)
                    rec.decode(stream)
                    rec.getResult(stream)
                } finally {
                    runCatching { stream.release() }
                }
                val decodeMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                val rawText = result.text.trim()
                val cleaned = SpeechPostProcessor.process(rawText)
                val audioSec = rawSamples.size.toFloat() / SAMPLE_RATE_HZ.toFloat()
                Log.i(
                    TAG,
                    "SenseVoice decoded in ${decodeMs}ms " +
                        "(audio=${String.format(Locale.US, "%.2fs", audioSec)}, lang=${result.lang}): " +
                        "raw='$rawText' -> clean='$cleaned'"
                )
                RecognitionOutput(
                    rawText = rawText,
                    cleanText = cleaned,
                    lang = result.lang,
                    decodeMs = decodeMs
                )
            }.getOrElse { e ->
                Log.e(TAG, "SenseVoice decode failed: ${e.message}", e)
                RecognitionOutput("", "", "", 0L)
            }
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        loadDeferred.complete(false)
        synchronized(lock) {
            runCatching { recognizer?.release() }
            recognizer = null
        }
        Log.i(TAG, "SenseVoice-Small engine released")
    }
}
