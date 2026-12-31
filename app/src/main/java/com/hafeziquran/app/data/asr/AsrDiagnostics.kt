package com.hafeziquran.app.data.asr

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Crash forensics for the on-device ASR. Native ONNX failures and LMK kills
 * terminate the process before Kotlin can catch them, so every risky step
 * leaves a flushed breadcrumb. On the next launch the unfinished stage (or an
 * uncaught Java exception) is surfaced once through [takeCrashHint] so the UI
 * can show which step died instead of crashing silently in a loop.
 */
object AsrDiagnostics {
    private const val TAG = "SOBOK_ASR_DIAG"
    private const val FILE_NAME = "asr_diag.log"
    private const val MAX_BYTES = 512L * 1024L
    private const val STAGE_START = "STAGE_START "
    private const val STAGE_END = "STAGE_END "
    private const val JAVA_CRASH = "JAVA_CRASH"

    @Volatile
    private var internalFile: File? = null

    @Volatile
    private var externalFile: File? = null

    @Volatile
    private var pendingCrashHint: String? = null

    fun init(context: Context) {
        val internal = File(context.filesDir, FILE_NAME)
        val external = runCatching { context.getExternalFilesDir(null) }
            .getOrNull()
            ?.let { File(it, FILE_NAME) }
        internalFile = internal
        externalFile = external
        trimIfHuge(internal)
        trimIfHuge(external)
        pendingCrashHint = detectPreviousCrash(internal) ?: detectPreviousCrash(external)
        event("APP_START crashHint=${pendingCrashHint ?: "none"}")
    }

    /** Returns and clears the previous-run crash hint, if any. */
    fun takeCrashHint(): String? {
        val hint = pendingCrashHint
        pendingCrashHint = null
        return hint
    }

    fun event(message: String) {
        runCatching { Log.i(TAG, message) }
        append("${timestamp()} $message")
    }

    fun stageStart(stage: String, detail: String = "") {
        val line = "STAGE_START $stage${if (detail.isBlank()) "" else " $detail"}"
        runCatching { Log.i(TAG, line) }
        append("${timestamp()} $line")
    }

    fun stageEnd(stage: String, detail: String = "") {
        val line = "STAGE_END $stage${if (detail.isBlank()) "" else " $detail"}"
        runCatching { Log.i(TAG, line) }
        append("${timestamp()} $line")
    }

    fun recordCrash(thread: Thread, error: Throwable) {
        val trace = Log.getStackTraceString(error)
        append(
            "${timestamp()} $JAVA_CRASH thread=${thread.name}\n$trace",
        )
        pendingCrashHint = "JAVA_CRASH:${error.javaClass.simpleName}"
    }

    private fun detectPreviousCrash(file: File?): String? {
        if (file == null || !file.exists()) return null
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        val lines = text.lines()
        var from = 0
        for (i in lines.indices) {
            if (lines[i].contains(" APP_START")) from = i + 1
        }
        val stack = ArrayList<String>()
        var javaCrash: String? = null
        for (i in from until lines.size) {
            val line = lines[i]
            val start = line.indexOf(STAGE_START)
            if (start >= 0) {
                val stage = line.substring(start + STAGE_START.length)
                    .substringBefore(' ')
                    .trim()
                if (stage.isNotEmpty()) stack.add(stage)
            }
            val end = line.indexOf(STAGE_END)
            if (end >= 0) {
                val stage = line.substring(end + STAGE_END.length)
                    .substringBefore(' ')
                    .trim()
                if (stack.isNotEmpty() && stack.last() == stage) {
                    stack.removeAt(stack.lastIndex)
                }
            }
            if (line.contains(" $JAVA_CRASH ")) {
                val next = lines.getOrNull(i + 1)?.trim().orEmpty()
                val name = next
                    .substringBefore(':')
                    .substringBefore(' ')
                    .substringAfterLast('.')
                    .takeIf { it.isNotBlank() }
                javaCrash = name ?: "unknown"
            }
        }
        return when {
            stack.isNotEmpty() -> "STAGE:${stack.joinToString("/")}"
            javaCrash != null -> "JAVA_CRASH:$javaCrash"
            else -> null
        }
    }

    private fun append(line: String) {
        synchronized(this) {
            write(internalFile, line)
            write(externalFile, line)
        }
    }

    private fun write(file: File?, line: String) {
        if (file == null) return
        runCatching {
            file.parentFile?.mkdirs()
            file.appendText(line + "\n")
        }
    }

    private fun trimIfHuge(file: File?) {
        if (file == null) return
        runCatching {
            if (file.exists() && file.length() > MAX_BYTES) file.delete()
        }
    }

    private fun timestamp(): String =
        SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
}
