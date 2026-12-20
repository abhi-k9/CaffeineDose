package io.github.abhik9.caffeinedose

import androidx.test.platform.app.InstrumentationRegistry
import io.github.abhik9.caffeinedose.diagnostics.DiagnosticsLog
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors

class DiagnosticsLogTest {
    private fun withLog(test: suspend (File, DiagnosticsLog) -> Unit) {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.toPath()
        val dir = Files.createTempDirectory(cache, "diagnostics-test").toFile()
        try {
            Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { writer ->
                runBlocking { test(dir, DiagnosticsLog(dir, writer) { true }) }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun warningsAndFormattingErrorsOmitExceptionMessages() = withLog { _, log ->
        val privateText = "content://example/private-document"
        log.warn("export failed", IllegalArgumentException(privateText))
        log.record { error(privateText) }
        val output = ByteArrayOutputStream()
        log.export(output, "report")
        val report = output.toString("UTF-8")
        assertTrue(report.contains("export failed: IllegalArgumentException"))
        assertTrue(report.contains("message failed: IllegalStateException"))
        assertFalse(report.contains(privateText))
    }

    @Test
    fun rotatesBeforeUtf8EntryCrossesTheLimitAndBoundsSingleEntries() = withLog { dir, log ->
        val limit = 256 * 1024
        val current = dir.resolve("diagnostics.log")
        current.writeBytes(ByteArray(limit - 200))
        log.recordNow { "☕".repeat(100) }
        assertEquals((limit - 200).toLong(), dir.resolve("diagnostics.1.log").length())
        assertTrue(current.readText().contains("☕".repeat(100)))
        log.recordNow { "x".repeat(limit) }
        assertTrue(current.length() < limit)
    }

    @Test
    fun exportsPendingEntriesInOrderAndClearsThemBeforeNewEntries() = withLog { dir, log ->
        dir.resolve("diagnostics.1.log").writeText("previous session\n")
        dir.resolve("diagnostics.log").writeText("current session\n")
        val events = (1..100).map { "queued event $it" }
        events.forEach { event -> log.record { event } }
        val output = ByteArrayOutputStream()
        log.export(output, "report")
        val lines = output.toString("UTF-8").lines()
        assertEquals(listOf("report", "--- Log ---", "previous session", "current session"), lines.take(4))
        assertEquals(events, lines.drop(4).filter(String::isNotEmpty).map { it.substringAfterLast("] ") })
        assertEquals((output.size() - "report\n--- Log ---\n".length).toLong(), log.sizeBytes.value)
        events.forEach { event -> log.record { event } }
        log.clear()
        assertEquals(0L, log.sizeBytes.value)
        log.record { "new session" }
        output.reset()
        log.export(output, "report")
        assertEquals(
            listOf("new session"),
            output.toString("UTF-8").trimEnd().lines().drop(2).map {
                it.substringAfterLast("] ")
            },
        )
    }
}
