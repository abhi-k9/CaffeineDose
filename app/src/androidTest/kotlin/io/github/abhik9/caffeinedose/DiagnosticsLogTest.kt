package io.github.abhik9.caffeinedose

import androidx.test.platform.app.InstrumentationRegistry
import io.github.abhik9.caffeinedose.diagnostics.DiagnosticsLog
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.concurrent.Executors

class DiagnosticsLogTest {
    @Test
    fun exportsPendingEntriesInOrderAndClearsThemBeforeNewEntries() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.toPath()
        val dir = Files.createTempDirectory(cache, "diagnostics-test").toFile()
        try {
            dir.resolve("diagnostics.1.log").writeText("previous session\n")
            dir.resolve("diagnostics.log").writeText("current session\n")
            Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { writer ->
                val log = DiagnosticsLog(dir, writer) { true }
                runBlocking {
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
        } finally {
            dir.deleteRecursively()
        }
    }
}
