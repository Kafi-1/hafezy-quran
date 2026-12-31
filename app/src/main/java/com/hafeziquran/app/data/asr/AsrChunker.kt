package com.hafeziquran.app.data.asr

import kotlin.math.sqrt

/**
 * Splits recitation audio that does not fit the memory budget into chunks,
 * cutting on the quietest 20 ms frame in a lookback window so boundaries fall
 * between words instead of mid-syllable. Concatenating the chunks reproduces
 * the original samples exactly.
 */
object AsrChunker {
    const val FRAME_SAMPLES = 320 // 20 ms at 16 kHz
    const val DEFAULT_MIN_CHUNK_SAMPLES = 4_000 // 250 ms
    private const val MAX_LOOKBACK_SAMPLES = 16_000 // 1 s

    fun split(
        samples: FloatArray,
        maxChunkSamples: Int,
        minChunkSamples: Int = DEFAULT_MIN_CHUNK_SAMPLES,
    ): List<FloatArray> {
        if (samples.isEmpty()) return emptyList()
        val limit = maxChunkSamples.coerceAtLeast(FRAME_SAMPLES * 2)
        if (samples.size <= limit) return listOf(samples)

        val chunks = ArrayList<FloatArray>(samples.size / limit + 2)
        var start = 0
        while (samples.size - start > limit) {
            val hardEnd = start + limit
            val lookback = minOf(MAX_LOOKBACK_SAMPLES, limit / 2)
            val searchStart = hardEnd - lookback
            val cut = quietestCut(samples, start + FRAME_SAMPLES, searchStart, hardEnd)
            chunks += samples.copyOfRange(start, cut)
            start = cut
        }
        val tail = samples.copyOfRange(start, samples.size)
        if (tail.isNotEmpty()) {
            if (chunks.isNotEmpty() && tail.size < minChunkSamples) {
                val previous = chunks.removeAt(chunks.lastIndex)
                chunks += previous + tail
            } else {
                chunks += tail
            }
        }
        return chunks
    }

    private fun quietestCut(
        samples: FloatArray,
        minCut: Int,
        searchStart: Int,
        hardEnd: Int,
    ): Int {
        val start = searchStart.coerceAtLeast(minCut)
        val alignedStart = minCut + ceilToFrame(start - minCut)
        var cut = hardEnd
        var quietest = Float.MAX_VALUE
        var pos = alignedStart
        while (pos + FRAME_SAMPLES <= hardEnd) {
            val rms = frameRms(samples, pos)
            // Ties pick the latest frame, keeping chunks close to the limit.
            if (rms <= quietest) {
                quietest = rms
                cut = pos + FRAME_SAMPLES
            }
            pos += FRAME_SAMPLES
        }
        return cut.coerceIn(minCut, hardEnd)
    }

    private fun ceilToFrame(offset: Int): Int {
        if (offset <= 0) return 0
        return ((offset + FRAME_SAMPLES - 1) / FRAME_SAMPLES) * FRAME_SAMPLES
    }

    private fun frameRms(samples: FloatArray, offset: Int): Float {
        var sum = 0.0
        for (i in offset until offset + FRAME_SAMPLES) {
            val value = samples[i].toDouble()
            sum += value * value
        }
        return sqrt(sum / FRAME_SAMPLES).toFloat()
    }
}
