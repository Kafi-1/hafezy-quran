package com.hafeziquran.app.data.asr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.hafeziquran.app.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ONNX Runtime host for the FastConformer Quranic-Arabic model.
 *
 * One [OrtSession] is kept for the whole process and guarded by a [Mutex], so a
 * Settings-driven delete can never free the session mid-transcription.
 *
 * Native ONNX failures cannot be caught in Kotlin, so the engine refuses to enter
 * the native loader when the file looks corrupt or the device is short on memory
 * ([AsrModelValidator], [AsrMemoryBudget]). Everything after that is wrapped in
 * `Result` with an [AsrFailureKind] so callers can show an accurate message
 * instead of a process kill or a pointless re-download.
 */
@Singleton
class FastConformerEngine @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val mutex = Mutex()

    private var environment: OrtEnvironment? = null

    // Read by isReady (main thread); written under the mutex.
    @Volatile
    private var session: OrtSession? = null

    private var decoder: CtcDecoder? = null

    private var loadedKey: String? = null
    private var loadedModelBytes: Long = 0L
    private var audioInput = DEFAULT_AUDIO_INPUT
    private var lengthInput = DEFAULT_LENGTH_INPUT

    /** Wall-clock cost of the most recent model load; 0 until a load happens. */
    @Volatile
    var lastLoadTimeMs: Long = 0L
        private set

    /** True once a session is resident; used by the recitation screen UI. */
    val isReady: Boolean
        get() = session != null

    /**
     * Loads the graph and vocabulary ahead of the first segment so recording
     * never waits for the parse on a cold start. Idempotent for the same files.
     */
    suspend fun preload(modelPath: String, vocabPath: String): Result<Unit> =
        withContext(Dispatchers.Default) {
            try {
                mutex.withLock { ensureLoaded(modelPath, vocabPath) }
                Result.success(Unit)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                Log.e(TAG, "model preload failed", throwable)
                AsrDiagnostics.event(
                    "PRELOAD_FAILED ${throwable.javaClass.simpleName}: ${throwable.message}",
                )
                Result.failure(throwable)
            }
        }

    /**
     * Transcribes one segment. Audio longer than [MAX_AUDIO_SECONDS] is truncated.
     * Anything that does not fit the current memory budget is split into shorter
     * chunks at quiet points ([AsrChunker]) instead of being truncated or
     * overflowing the 32-bit process.
     */
    suspend fun transcribe(
        modelPath: String,
        vocabPath: String,
        samples: FloatArray,
    ): Result<String> = withContext(Dispatchers.Default) {
        mutex.withLock {
            try {
                if (samples.isEmpty()) {
                    throw AsrFailureException(AsrFailureKind.AUDIO_TOO_SHORT, "Empty audio")
                }
                val usable = limitAudio(samples)
                ensureLoaded(modelPath, vocabPath)
                ensureMemoryForInference()
                val chunkLimit = currentChunkSamples()
                val chunks = AsrChunker.split(usable, chunkLimit)
                AsrDiagnostics.stageStart(
                    "INFERENCE",
                    "samples=${usable.size} chunks=${chunks.size} chunkLimit=$chunkLimit",
                )
                val transcript = StringBuilder()
                try {
                    for ((index, chunk) in chunks.withIndex()) {
                        AsrDiagnostics.stageStart(
                            "CHUNK",
                            "i=$index n=${chunks.size} samples=${chunk.size}",
                        )
                        val startedAt = SystemClock.elapsedRealtime()
                        val text = runInferenceSafely(chunk)
                        AsrDiagnostics.stageEnd(
                            "CHUNK",
                            "i=$index ms=${SystemClock.elapsedRealtime() - startedAt}",
                        )
                        if (text.isNotBlank()) {
                            if (transcript.isNotEmpty()) transcript.append(' ')
                            transcript.append(text.trim())
                        }
                    }
                    AsrDiagnostics.stageEnd("INFERENCE", "done")
                } catch (throwable: Throwable) {
                    AsrDiagnostics.stageEnd(
                        "INFERENCE",
                        "failed=${throwable.javaClass.simpleName}",
                    )
                    throw throwable
                }
                Result.success(transcript.toString().trim())
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                Log.e(TAG, "transcription failed", throwable)
                AsrDiagnostics.event(
                    "TRANSCRIBE_FAILED ${throwable.javaClass.simpleName}: ${throwable.message}",
                )
                Result.failure(throwable)
            }
        }
    }

    suspend fun release() {
        mutex.withLock { releaseLocked() }
    }

    private fun ensureLoaded(modelPath: String, vocabPath: String) {
        val key = "$modelPath|$vocabPath"
        if (session != null && loadedKey == key) return

        // Free the previous graph before measuring headroom for the next one.
        releaseLocked()

        val modelFile = File(modelPath)
        val vocabFile = File(vocabPath)
        if (!AsrModelValidator.isValidModel(modelFile, 1L)) {
            throw AsrFailureException(
                AsrFailureKind.MODEL_MISSING,
                "Model file is missing or corrupt",
            )
        }
        if (!AsrModelValidator.isValidVocab(vocabFile, 1L)) {
            throw AsrFailureException(
                AsrFailureKind.MODEL_MISSING,
                "Vocabulary file is missing or corrupt",
            )
        }
        val modelBytes = modelFile.length()
        val memory = memorySnapshot()
        if (memory != null && !AsrMemoryBudget.canLoad(memory.availMem, modelBytes)) {
            throw AsrFailureException(
                AsrFailureKind.MEMORY,
                "Insufficient memory to load the model: need " +
                    "~${AsrMemoryBudget.loadBudgetBytes(modelBytes) / MIB}MB, " +
                    "available ${memory.availMem / MIB}MB",
            )
        }
        val lowMemory = memory?.let {
            AsrMemoryBudget.isLowMemory(it.availMem, modelBytes, it.totalMem, it.lowMemory)
        } ?: false

        val startedAt = SystemClock.elapsedRealtime()
        val env = environment ?: OrtEnvironment.getEnvironment().also { environment = it }
        val vocab = FastConformerVocab.load(vocabFile)
        val threads = if (lowMemory) {
            MIN_THREADS
        } else {
            Runtime.getRuntime().availableProcessors().coerceIn(MIN_THREADS, MAX_THREADS)
        }
        val options = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(threads)
            setInterOpNumThreads(1)
            if (lowMemory) {
                // The CPU arena and memory patterns keep large preallocated
                // buffers alive for the whole session; on a 1.8 GB phone that
                // alone can starve inference. Only enable them when memory is
                // plentiful.
                setCPUArenaAllocator(false)
                setMemoryPatternOptimization(false)
            }
        }
        runCatching { System.gc() }
        AsrDiagnostics.stageStart(
            "LOAD_CREATE",
            "model=$modelBytes avail=${memory?.availMem ?: -1} " +
                "total=${memory?.totalMem ?: -1} lowFlag=${memory?.lowMemory} " +
                "lowMode=$lowMemory threads=$threads",
        )
        val createStartedAt = SystemClock.elapsedRealtime()
        val ortSession = try {
            try {
                env.createSession(modelPath, options)
            } catch (oom: OutOfMemoryError) {
                throw AsrFailureException(
                    AsrFailureKind.MEMORY,
                    "Not enough memory to load the model",
                    oom,
                )
            } catch (throwable: Throwable) {
                throw AsrFailureException(
                    AsrFailureKind.MODEL_LOAD,
                    "ONNX Runtime could not load the model",
                    throwable,
                )
            }
        } catch (throwable: Throwable) {
            AsrDiagnostics.stageEnd(
                "LOAD_CREATE",
                "failed=${throwable.javaClass.simpleName}",
            )
            throw throwable
        } finally {
            options.close()
        }
        AsrDiagnostics.stageEnd(
            "LOAD_CREATE",
            "ms=${SystemClock.elapsedRealtime() - createStartedAt}",
        )

        val inputs = ortSession.inputNames.toList()
        audioInput = inputs.firstOrNull { it.equals("audio_signal", true) }
            ?: inputs.firstOrNull { !it.contains("len", true) }
            ?: DEFAULT_AUDIO_INPUT
        lengthInput = inputs.firstOrNull { it != audioInput } ?: DEFAULT_LENGTH_INPUT

        session = ortSession
        decoder = CtcDecoder(vocab)
        loadedKey = key
        loadedModelBytes = modelBytes
        lastLoadTimeMs = SystemClock.elapsedRealtime() - startedAt
        if (BuildConfig.DEBUG) {
            Log.d(
                TAG,
                "model loaded in ${lastLoadTimeMs}ms " +
                    "(inputs=$inputs, lowMemory=$lowMemory, threads=$threads): $modelPath",
            )
        }
    }

    private fun runInferenceSafely(samples: FloatArray): String = try {
        runInference(samples)
    } catch (oom: OutOfMemoryError) {
        throw AsrFailureException(AsrFailureKind.MEMORY, "Inference ran out of memory", oom)
    } catch (throwable: Throwable) {
        throw AsrFailureException(AsrFailureKind.INFERENCE, "Inference failed", throwable)
    }

    private fun runInference(samples: FloatArray): String {
        val env = environment ?: error("ONNX environment unavailable")
        val ortSession = session ?: error("Model is not loaded")
        val activeDecoder = decoder ?: error("Model is not loaded")

        val count = samples.size.toLong()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(samples), longArrayOf(1, count)).use { audio ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(count)), longArrayOf(1)).use { length ->
                val inputs = HashMap<String, OnnxTensor>(2)
                inputs[audioInput] = audio
                inputs[lengthInput] = length

                ortSession.run(inputs).use { result ->
                    val output = result.get(0) as OnnxTensor
                    val shape = (output.info as TensorInfo).shape
                    check(shape.size >= 2) { "Unexpected model output rank ${shape.size}" }
                    val frames = shape[shape.size - 2].toInt()
                    val classes = shape[shape.size - 1].toInt()
                    check(frames > 0 && classes > 0) { "Model returned an empty output" }
                    val logProbs = output.floatBuffer
                        ?: error("Unexpected non-float model output")
                    return activeDecoder.decode(logProbs, frames, classes)
                }
            }
        }
    }

    private fun limitAudio(samples: FloatArray): FloatArray {
        if (samples.size < MIN_AUDIO_SAMPLES) {
            throw AsrFailureException(
                AsrFailureKind.AUDIO_TOO_SHORT,
                "Audio is too short: ${samples.size} samples",
            )
        }
        if (samples.size <= MAX_AUDIO_SAMPLES) return samples
        if (BuildConfig.DEBUG) {
            Log.w(
                TAG,
                "audio truncated from ${samples.size} to $MAX_AUDIO_SAMPLES samples " +
                    "($MAX_AUDIO_SECONDS s limit)",
            )
        }
        return samples.copyOf(MAX_AUDIO_SAMPLES)
    }

    /**
     * `availMem` includes reclaimable page cache, so it is the closest practical
     * estimate of what the native allocator can get. The budget scales with the
     * real model size and leaves room for the shortest chunk.
     */
    private fun ensureMemoryForInference() {
        val memory = memorySnapshot() ?: return
        val modelBytes = loadedModelBytes.takeIf { it > 0L }
            ?: AsrMemoryBudget.DEFAULT_MODEL_BYTES
        if (!AsrMemoryBudget.canRun(memory.availMem, modelBytes)) {
            throw AsrFailureException(
                AsrFailureKind.MEMORY,
                "Insufficient memory for inference: need " +
                    "~${AsrMemoryBudget.runBudgetBytes(modelBytes) / MIB}MB, " +
                    "available ${memory.availMem / MIB}MB",
            )
        }
    }

    /** Longest single inference window that fits the current free memory. */
    private fun currentChunkSamples(): Int {
        val modelBytes = loadedModelBytes.takeIf { it > 0L }
            ?: AsrMemoryBudget.DEFAULT_MODEL_BYTES
        val memory = memorySnapshot() ?: return MAX_AUDIO_SAMPLES
        return SAMPLE_RATE * AsrMemoryBudget.maxAudioSeconds(memory.availMem, modelBytes)
    }

    private data class MemorySnapshot(
        val availMem: Long,
        val totalMem: Long,
        val lowMemory: Boolean,
    )

    private fun memorySnapshot(): MemorySnapshot? {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return null
        val info = ActivityManager.MemoryInfo()
        if (!runCatching { manager.getMemoryInfo(info) }.isSuccess) return null
        return MemorySnapshot(info.availMem, info.totalMem, info.lowMemory)
    }

    private fun releaseLocked() {
        session?.runCatching { close() }
        session = null
        decoder = null
        loadedKey = null
        loadedModelBytes = 0L
    }

    private companion object {
        const val TAG = "SOBOK_ASR"
        const val MIN_THREADS = 2
        const val MAX_THREADS = 4
        const val DEFAULT_AUDIO_INPUT = "audio_signal"
        const val DEFAULT_LENGTH_INPUT = "length"

        const val SAMPLE_RATE = 16_000
        const val MAX_AUDIO_SECONDS = AsrMemoryBudget.MAX_AUDIO_SECONDS
        const val MAX_AUDIO_SAMPLES = SAMPLE_RATE * MAX_AUDIO_SECONDS

        /** ~250 ms; shorter than this is an accidental tap, not a recitation. */
        const val MIN_AUDIO_SAMPLES = SAMPLE_RATE / 4

        const val MIB = 1024L * 1024L
    }
}