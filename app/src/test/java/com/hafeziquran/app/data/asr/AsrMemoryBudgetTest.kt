package com.hafeziquran.app.data.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsrMemoryBudgetTest {
    private val mib = 1024L * 1024L
    private val model = 88_307_366L // real fastconformer_full_mixed.onnx size

    @Test
    fun lowMemoryPhoneCanLoadButFitsOnlyShorterChunks() {
        // SM-J701F class device: 1.8 GB total, ~287 MiB available, 32-bit.
        val avail = 287L * mib
        val total = 1800L * mib
        assertTrue(AsrMemoryBudget.canLoad(avail, model))
        val seconds = AsrMemoryBudget.maxAudioSeconds(avail, model)
        assertTrue("seconds=$seconds", seconds in 3..14)
        assertTrue(AsrMemoryBudget.isLowMemory(avail, model, total, lowMemoryFlag = false))
    }

    @Test
    fun roomyPhoneAllowsFullLengthAudioAndKeepsArena() {
        val avail = 1024L * mib
        val total = 6000L * mib
        assertEquals(15, AsrMemoryBudget.maxAudioSeconds(avail, model))
        assertFalse(AsrMemoryBudget.isLowMemory(avail, model, total, lowMemoryFlag = false))
    }

    @Test
    fun starvedDeviceRefusesLoadAndRun() {
        val avail = 100L * mib
        assertFalse(AsrMemoryBudget.canLoad(avail, model))
        assertFalse(AsrMemoryBudget.canRun(avail, model))
        assertEquals(3, AsrMemoryBudget.maxAudioSeconds(avail, model))
    }

    @Test
    fun budgetScalesWithModelSize() {
        val smallModel = 20L * mib
        val avail = 250L * mib
        assertTrue(AsrMemoryBudget.canLoad(avail, model))
        assertEquals(15, AsrMemoryBudget.maxAudioSeconds(1024L * mib, smallModel))
        assertTrue(
            AsrMemoryBudget.loadBudgetBytes(model) > AsrMemoryBudget.loadBudgetBytes(smallModel),
        )
        assertTrue(
            AsrMemoryBudget.runBudgetBytes(model) < AsrMemoryBudget.loadBudgetBytes(model),
        )
    }

    @Test
    fun lowMemoryFlagForcesConstrainedMode() {
        assertTrue(
            AsrMemoryBudget.isLowMemory(
                availBytes = 1024L * mib,
                modelBytes = model,
                totalBytes = 6000L * mib,
                lowMemoryFlag = true,
            ),
        )
    }
}
