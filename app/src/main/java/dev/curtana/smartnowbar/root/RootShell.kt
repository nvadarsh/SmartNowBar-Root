package dev.curtana.smartnowbar.root

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

object RootShell {
    suspend fun exec(command: String, timeoutMs: Long = 3_000L): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val proc = ProcessBuilder("su", "-c", command)
                    .redirectErrorStream(true)
                    .start()

                val output = proc.inputStream.bufferedReader().use { it.readText() }
                val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    error("su timed out after ${timeoutMs}ms")
                }
                if (proc.exitValue() != 0) {
                    error("su exited ${proc.exitValue()}: ${output.trim()}")
                }
                output.trim()
            }
        }

    suspend fun hasRoot(): Boolean =
        exec("id -u", timeoutMs = 2_000L).getOrNull()?.trim() == "0"
}
