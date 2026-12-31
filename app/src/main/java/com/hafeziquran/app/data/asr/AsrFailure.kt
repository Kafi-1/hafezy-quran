package com.hafeziquran.app.data.asr

enum class AsrFailureKind {
    MEMORY,
    MODEL_MISSING,
    AUDIO_TOO_SHORT,
    MODEL_LOAD,
    INFERENCE,
    PREVIOUS_CRASH,
    UNKNOWN,
}

class AsrFailureException(
    val kind: AsrFailureKind,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Turns engine failures into accurate Bangla messages. Re-downloading the
 * model only helps for [AsrFailureKind.MODEL_MISSING] / [AsrFailureKind.MODEL_LOAD];
 * low RAM must not send the user into a download loop.
 */
object AsrFailures {
    private const val MAX_CAUSE_DEPTH = 8

    fun kindOf(error: Throwable?): AsrFailureKind {
        if (error == null) return AsrFailureKind.UNKNOWN
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is AsrFailureException) return current.kind
            if (current is OutOfMemoryError) return AsrFailureKind.MEMORY
            val message = current.message.orEmpty().lowercase()
            when {
                message.contains("insufficient memory") ||
                    message.contains("not enough memory") ||
                    message.contains("out of memory") -> return AsrFailureKind.MEMORY

                message.contains("missing or corrupt") -> return AsrFailureKind.MODEL_MISSING
                message.contains("audio is too short") ||
                    message.contains("empty audio") -> return AsrFailureKind.AUDIO_TOO_SHORT

                message.contains("could not load the model") -> return AsrFailureKind.MODEL_LOAD
            }
            current = current.cause
            depth++
        }
        return AsrFailureKind.UNKNOWN
    }

    fun userMessage(error: Throwable?): String = when (kindOf(error)) {
        AsrFailureKind.MEMORY ->
            "ফোনে পর্যাপ্ত মেমরি (RAM) নেই। অন্য অ্যাপ বন্ধ করে আবার চেষ্টা করুন।"

        AsrFailureKind.MODEL_MISSING ->
            "সবক মডেল পাওয়া যায়নি। মডেলটি আবার ডাউনলোড করুন।"

        AsrFailureKind.AUDIO_TOO_SHORT ->
            "খুব কম শব্দ রেকর্ড হয়েছে। মাইক্রোফোনের কাছে গিয়ে আবার চেষ্টা করুন।"

        AsrFailureKind.MODEL_LOAD ->
            "ভয়েস মডেল চালু করা যায়নি। ফোন রিস্টার্ট করে আবার চেষ্টা করুন; " +
                "না হলে মডেলটি পুনরায় ডাউনলোড করুন।"

        AsrFailureKind.INFERENCE ->
            "তেলাওয়াত প্রসেস করা যায়নি। আবার চেষ্টা করুন।"

        AsrFailureKind.PREVIOUS_CRASH -> {
            val stage = error?.message?.takeIf { it.isNotBlank() } ?: "unknown"
            "আগের বার ভয়েস মডেল চালানোর সময় অ্যাপ বন্ধ হয়ে গিয়েছিল (ধাপ: $stage)। " +
                "অন্য অ্যাপ বন্ধ করে আবার চেষ্টা করুন।"
        }

        AsrFailureKind.UNKNOWN ->
            "প্রসেস করা যায়নি। আবার চেষ্টা করুন।"
    }
}
