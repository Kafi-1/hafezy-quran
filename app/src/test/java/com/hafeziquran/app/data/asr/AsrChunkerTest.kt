package com.hafeziquran.app.data.asr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class AsrChunkerTest {

    @Test
    fun shortAudioIsReturnedAsSingleChunk() {
        val audio = FloatArray(10_000) { 0.1f }
        val chunks = AsrChunker.split(audio, maxChunkSamples = 64_000)
        assertEquals(1, chunks.size)
        assertArrayEquals(audio, chunks.single(), 0f)
    }

    @Test
    fun longAudioIsSplitWithoutLosingOrReorderingSamples() {
        val audio = FloatArray(200_000) { i ->
            (sin(i * 0.02) * 0.5).toFloat()
        }
        val limit = 64_000
        val chunks = AsrChunker.split(audio, limit)
        assertTrue("expected multiple chunks", chunks.size >= 3)
        val joined = FloatArray(audio.size)
        var offset = 0
        for (chunk in chunks) {
            assertTrue("empty chunk", chunk.isNotEmpty())
            assertEquals("chunk lands mid-frame", 0, chunk.size % AsrChunker.FRAME_SAMPLES)
            chunk.copyInto(joined, offset)
            offset += chunk.size
        }
        assertEquals(audio.size, offset)
        assertArrayEquals(audio, joined, 0f)
    }

    @Test
    fun cutFallsOnSilenceWhenOneIsAvailable() {
        val limit = 64_000
        val silenceStart = 50_000
        val silenceFrames = 20
        val silenceEnd = silenceStart + silenceFrames * AsrChunker.FRAME_SAMPLES
        val audio = FloatArray(150_000) { i ->
            if (i in silenceStart until silenceEnd) 0f else 0.4f
        }
        val chunks = AsrChunker.split(audio, limit)
        val firstCut = chunks.first().size
        // A quiet frame is the last frame in the preceding chunk, so the cut
        // must land on a frame boundary inside the silent stretch.
        assertTrue(
            "first cut $firstCut not inside silence $silenceStart..$silenceEnd",
            firstCut in (silenceStart + AsrChunker.FRAME_SAMPLES)..silenceEnd,
        )
    }

    @Test
    fun tinyTailIsMergedIntoPreviousChunk() {
        val limit = 64_000
        val audio = FloatArray(limit + 100) { 0f }
        val chunks = AsrChunker.split(audio, limit)
        assertEquals(1, chunks.size)
        assertEquals(audio.size, chunks.single().size)
    }

    @Test
    fun everyChunkIsBoundedExceptTailMerge() {
        val limit = 64_000
        val audio = FloatArray(300_000) { 0.2f }
        val chunks = AsrChunker.split(audio, limit)
        for ((index, chunk) in chunks.withIndex()) {
            val bound = limit + AsrChunker.DEFAULT_MIN_CHUNK_SAMPLES
            assertTrue("chunk $index too large: ${chunk.size}", chunk.size <= bound)
        }
    }
}
