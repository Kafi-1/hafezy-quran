package com.hafeziquran.app.data.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsrFailureTest {

    @Test
    fun explicitKindsSurviveWrapping() {
        val error = RuntimeException(
            "wrapper",
            AsrFailureException(AsrFailureKind.MEMORY, "Insufficient memory to load the model"),
        )
        assertEquals(AsrFailureKind.MEMORY, AsrFailures.kindOf(error))
        assertTrue(AsrFailures.userMessage(error).contains("মেমরি"))
        assertFalse(AsrFailures.userMessage(error).contains("ডাউনলোড"))
    }

    @Test
    fun outOfMemoryErrorIsMemoryFailure() {
        val error = IllegalStateException("x", OutOfMemoryError("native"))
        assertEquals(AsrFailureKind.MEMORY, AsrFailures.kindOf(error))
    }

    @Test
    fun legacyMessagesAreClassified() {
        assertEquals(
            AsrFailureKind.MEMORY,
            AsrFailures.kindOf(IllegalStateException("Insufficient memory to load the model: need ~280MB")),
        )
        assertEquals(
            AsrFailureKind.MODEL_MISSING,
            AsrFailures.kindOf(IllegalStateException("Model file is missing or corrupt")),
        )
        assertEquals(
            AsrFailureKind.MODEL_LOAD,
            AsrFailures.kindOf(IllegalStateException("ONNX Runtime could not load the model")),
        )
        assertEquals(
            AsrFailureKind.AUDIO_TOO_SHORT,
            AsrFailures.kindOf(IllegalArgumentException("Audio is too short: 100 samples")),
        )
    }

    @Test
    fun onlyMissingOrUnloadableModelSuggestsRedownload() {
        val redownload = listOf(
            AsrFailureKind.MODEL_MISSING,
            AsrFailureKind.MODEL_LOAD,
        ).map { kind ->
            AsrFailures.userMessage(AsrFailureException(kind, "x"))
        }
        for (message in redownload) {
            assertTrue("expected download hint in: $message", message.contains("ডাউনলোড"))
        }
        val other = listOf(
            AsrFailureKind.MEMORY,
            AsrFailureKind.AUDIO_TOO_SHORT,
            AsrFailureKind.INFERENCE,
            AsrFailureKind.PREVIOUS_CRASH,
            AsrFailureKind.UNKNOWN,
        ).map { kind ->
            AsrFailures.userMessage(AsrFailureException(kind, "x"))
        }
        for (message in other) {
            assertFalse("unexpected download hint in: $message", message.contains("ডাউনলোড"))
        }
    }

    @Test
    fun previousCrashMessageCarriesTheStage() {
        val message = AsrFailures.userMessage(
            AsrFailureException(AsrFailureKind.PREVIOUS_CRASH, "STAGE:LOAD_CREATE"),
        )
        assertTrue(message.contains("STAGE:LOAD_CREATE"))
        assertTrue(message.contains("মেমরি") || message.contains("অন্য অ্যাপ"))
    }
}
