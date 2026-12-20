package io.github.abhik9.caffeinedose.diagnostics

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import io.github.abhik9.caffeinedose.core.EventLog
import io.github.abhik9.caffeinedose.settings.SettingsStore
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.concurrent.Executors

/**
 * Diagnostics log, only written while diagnostics are enabled in the settings.
 *
 * - Local: kept in the app's no-backup storage, it only leaves the device when the user exports it.
 * - Bounded: rotated into a single previous file once it reaches [MAX_FILE_BYTES].
 * - Cheap when disabled: messages are not even built.
 */
class DiagnosticsLog internal constructor(
    private val dir: File,
    private val writer: ExecutorCoroutineDispatcher,
    private val isEnabled: () -> Boolean,
) : EventLog {

    companion object {
        private const val TAG = "CaffeineDose"
        private const val MAX_FILE_BYTES = 256 * 1024L
        private const val MAX_MESSAGE_CHARS = 2048

        @Volatile
        private var instance: DiagnosticsLog? = null

        /** Process-wide instance: every component of the app appends to the same log. */
        fun get(context: Context): DiagnosticsLog = instance ?: synchronized(this) {
            instance ?: context.applicationContext.let { app ->
                val settings = SettingsStore.from(app)
                val writer = Executors.newSingleThreadExecutor { Thread(it, "diagnostics").apply { isDaemon = true } }
                DiagnosticsLog(File(app.noBackupFilesDir, "diagnostics"), writer.asCoroutineDispatcher()) { settings.diagnosticsEnabled }
            }.also { instance = it }
        }
    }

    private val current = File(dir, "diagnostics.log")
    private val previous = File(dir, "diagnostics.1.log")

    // Ordinary work goes through the FIFO writer. A crash handler can bypass it, so both paths lock the file pair.
    private val lock = Any()

    private val bytes = MutableStateFlow(0L)

    /** Load any previous session when the UI first needs its size. A shortcut with recording off needs no worker. */
    val sizeBytes by lazy {
        writer.executor.execute { synchronized(lock) { updateSize() } }
        bytes.asStateFlow()
    }

    override fun record(message: () -> String) {
        if (!isEnabled()) return
        // Capture the event time, caller thread and mutable timer state before work moves to the writer.
        val line = line(message)
        writer.executor.execute { append(line) }
    }

    /** Use a fixed description. Framework exceptions may include document URIs, file paths or intent data. */
    fun warn(message: String, error: Throwable? = null) {
        val summary = if (error == null) message else "$message: ${error.javaClass.simpleName}"
        Log.w(TAG, summary)
        record { summary }
    }

    /** Records synchronously, e.g. right before the process dies after a crash. */
    fun recordNow(message: () -> String) {
        if (!isEnabled()) return
        append(line(message))
    }

    /** Capture both files after pending appends. The caller writes to the document provider on an I/O thread. */
    @Throws(IOException::class)
    suspend fun export(output: OutputStream, header: String) {
        val contents = withContext(writer) {
            synchronized(lock) {
                listOf(previous, current).filter(File::isFile).map { file ->
                    // Older versions could append an entire stack trace past the rotation threshold.
                    if (file.length() > MAX_FILE_BYTES) "[oversized legacy log omitted]\n".toByteArray() else file.readBytes()
                }
            }
        }
        // A slow destination must not block recording, rotation or a synchronous crash report.
        output.write("$header\n--- Log ---\n".toByteArray())
        contents.forEach(output::write)
        output.flush()
    }

    /** Clearing shares the append queue so an entry recorded before confirmation cannot reappear afterwards. */
    suspend fun clear(): Unit = withContext(writer) {
        synchronized(lock) {
            try {
                Files.deleteIfExists(previous.toPath())
                Files.deleteIfExists(current.toPath())
            } finally {
                updateSize()
            }
        }
    }

    /** Called under the file lock so a synchronous crash append cannot publish an older size. */
    private fun updateSize() {
        bytes.value = current.length() + previous.length()
    }

    private fun line(message: () -> String): String {
        val text = try {
            message().take(MAX_MESSAGE_CHARS)
        } catch (e: RuntimeException) {
            "<message failed: ${e.javaClass.simpleName}>"
        }
        // Wall clock for humans, elapsedRealtime to compare with timer deadlines.
        val now = OffsetDateTime.now().truncatedTo(ChronoUnit.MILLIS)
        val thread = if (Looper.myLooper() == Looper.getMainLooper()) "main" else "worker"
        return "$now [${SystemClock.elapsedRealtime()}] [$thread] $text"
    }

    private fun append(line: String) {
        val entry = "$line\n".toByteArray()
        synchronized(lock) {
            try {
                if (!dir.isDirectory) dir.mkdirs()
                if (current.length() + entry.size > MAX_FILE_BYTES) {
                    Files.move(current.toPath(), previous.toPath(), REPLACE_EXISTING)
                }
                current.appendBytes(entry)
            } catch (e: IOException) {
                Log.w(TAG, "Diagnostics not recorded: ${e.javaClass.simpleName}")
            } finally {
                updateSize()
            }
        }
    }
}

/** The diagnostics log of this app. */
val Context.diagnostics: DiagnosticsLog get() = DiagnosticsLog.get(this)
