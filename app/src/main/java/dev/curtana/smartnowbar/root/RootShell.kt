package dev.curtana.smartnowbar.root

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/**
 * Maintains ONE persistent interactive `su` root shell session shared across the app.
 * Instead of spawning `su -c` every 1.5s/12s/20s (which spams Magisk's "granted Superuser rights"
 * toast constantly), this requests root ONCE and reuses the single shell with sentinel framing.
 */
object RootShell {
    private val mutex = Mutex()
    private val seq = AtomicLong(1L)
    private val readerExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SmartNowBar-RootReader").apply { isDaemon = true }
    }

    @Volatile
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null

    private fun isAlive(): Boolean {
        val p = process ?: return false
        return runCatching { p.isAlive }.getOrDefault(false)
    }

    private fun ensureSession() {
        if (isAlive() && writer != null && reader != null) return
        destroySessionLocked()
        val p = ProcessBuilder("su")
            .redirectErrorStream(true)
            .start()
        process = p
        writer = BufferedWriter(OutputStreamWriter(p.outputStream))
        reader = BufferedReader(InputStreamReader(p.inputStream))
    }

    private fun destroySessionLocked() {
        runCatching { writer?.close() }
        runCatching { reader?.close() }
        runCatching { process?.destroyForcibly() }
        writer = null
        reader = null
        process = null
    }

    fun close() {
        destroySessionLocked()
    }

    suspend fun exec(command: String, timeoutMs: Long = 3_500L): Result<String> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    ensureSession()
                    val w = writer ?: error("Root shell writer unavailable")
                    val r = reader ?: error("Root shell reader unavailable")
                    val marker = "__SNB_DONE_${seq.incrementAndGet()}__"

                    // Execute in a subshell block so errors still reach the sentinel echo.
                    val wrapped = "( $command ); echo \"$marker:\$?\"\n"
                    w.write(wrapped)
                    w.flush()

                    val future = readerExec.submit<Pair<String, Int>> {
                        val sb = StringBuilder()
                        var exitCode = 0
                        while (true) {
                            val line = r.readLine() ?: error("Root shell closed unexpectedly")
                            if (line.startsWith("$marker:")) {
                                exitCode = line.substringAfter("$marker:").trim().toIntOrNull() ?: 0
                                break
                            }
                            if (sb.isNotEmpty()) sb.append('\n')
                            sb.append(line)
                        }
                        sb.toString().trim() to exitCode
                    }

                    val (output, exitCode) = try {
                        future.get(timeoutMs, TimeUnit.MILLISECONDS)
                    } catch (_: TimeoutException) {
                        future.cancel(true)
                        destroySessionLocked()
                        error("su command timed out after ${timeoutMs}ms")
                    } catch (e: Exception) {
                        destroySessionLocked()
                        throw e
                    }

                    if (exitCode != 0) {
                        error("su exited $exitCode: $output")
                    }
                    output
                }
            }
        }

    suspend fun hasRoot(): Boolean =
        exec("id -u", timeoutMs = 4_000L).getOrNull()?.trim() == "0"
}
