package com.hafeziquran.app.data.asr

/**
 * Pure sizing maths for running the FastConformer model on memory-starved
 * phones. Inference memory grows by roughly 13 MB per second of audio (Tilawi
 * README); planning at 16 MB/s leaves a safety margin. On a 1.8 GB / 32-bit
 * device a full 15 s clip cannot fit next to the model, so long audio is split
 * into shorter chunks and the session runs without the ORT CPU arena.
 */
object AsrMemoryBudget {
    const val MAX_AUDIO_SECONDS = 15
    const val MIN_AUDIO_SECONDS = 3

    /** Planning rate; the model author measured ~13 MB per second of audio. */
    const val ACTIVATION_BYTES_PER_SECOND = 16L * 1024L * 1024L

    /** Session creation needs roughly the graph again plus protobuf scratch. */
    const val LOAD_OVERHEAD_BYTES = 64L * 1024L * 1024L

    /** Extra process/runtime memory needed while one chunk runs. */
    const val RUN_OVERHEAD_BYTES = 24L * 1024L * 1024L

    const val DEFAULT_MODEL_BYTES = 88L * 1024L * 1024L
    const val LOW_RAM_TOTAL_BYTES = 3L * 1024L * 1024L * 1024L

    fun loadBudgetBytes(modelBytes: Long): Long =
        modelBytes + ACTIVATION_BYTES_PER_SECOND * MIN_AUDIO_SECONDS + LOAD_OVERHEAD_BYTES

    fun runBudgetBytes(modelBytes: Long): Long =
        modelBytes + ACTIVATION_BYTES_PER_SECOND * MIN_AUDIO_SECONDS + RUN_OVERHEAD_BYTES

    fun canLoad(availBytes: Long, modelBytes: Long): Boolean =
        availBytes >= loadBudgetBytes(modelBytes)

    fun canRun(availBytes: Long, modelBytes: Long): Boolean =
        availBytes >= runBudgetBytes(modelBytes)

    /**
     * Longest audio window, in seconds, that fits into [availBytes] next to the
     * loaded model. Clamped to [MIN_AUDIO_SECONDS]..[MAX_AUDIO_SECONDS]; longer
     * recordings are chunked by [AsrChunker] rather than truncated.
     */
    fun maxAudioSeconds(availBytes: Long, modelBytes: Long): Int {
        val usable = availBytes - modelBytes - LOAD_OVERHEAD_BYTES
        if (usable <= 0L) return MIN_AUDIO_SECONDS
        val seconds = usable / ACTIVATION_BYTES_PER_SECOND
        return seconds
            .coerceIn(MIN_AUDIO_SECONDS.toLong(), MAX_AUDIO_SECONDS.toLong())
            .toInt()
    }

    /**
     * True when even a full-length clip does not fit, or the device itself is
     * low-RAM. Such devices get the arena-free session options.
     */
    fun isLowMemory(
        availBytes: Long,
        modelBytes: Long,
        totalBytes: Long,
        lowMemoryFlag: Boolean,
    ): Boolean =
        lowMemoryFlag ||
            totalBytes < LOW_RAM_TOTAL_BYTES ||
            availBytes < modelBytes +
            ACTIVATION_BYTES_PER_SECOND * MAX_AUDIO_SECONDS +
            LOAD_OVERHEAD_BYTES
}
