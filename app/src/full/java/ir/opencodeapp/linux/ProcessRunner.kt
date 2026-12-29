package ir.opencodeapp.linux

import kotlinx.coroutines.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Runs a process with three guarantees the v0.2.2 export lacked (it could sit silent for two hours):
 *  1. its merged output is always drained on its own thread, so a chatty child can never block on a full pipe;
 *  2. a hard timeout ([TIMEOUT]) and a stall timeout ([STALLED]: no output line for [stallSec]) kill it;
 *  3. cancelling the calling coroutine destroys it. proot runs with --kill-on-exit, so killing proot takes the whole
 *     guest tree with it; Process.descendants() is not available on Android, so only the direct child is signalled
 *     (SIGTERM first so proot can clean up, then SIGKILL after a short grace period).
 * Pure JVM, so it is unit-tested with real processes.
 */
object ProcessRunner {
    const val TIMEOUT = 124
    const val STALLED = 125
    const val CANCELLED = 130

    suspend fun run(
        pb: ProcessBuilder, timeoutSec: Long, stallSec: Long = 0,
        onStart: (Process) -> Unit = {}, onLine: (String) -> Unit = {},
    ): Int = withContext(Dispatchers.IO) {
        pb.redirectErrorStream(true)
        val p = pb.start()
        onStart(p)
        val last = AtomicLong(System.nanoTime())
        try {
            // a plain daemon thread, not a child coroutine: a grandchild that inherited the pipe can keep a blocking
            // read alive after we killed our child, and a child coroutine would make this function wait for it
            val reader = Thread({
                runCatching {
                    p.inputStream.bufferedReader().useLines { seq ->
                        seq.forEach { line -> last.set(System.nanoTime()); runCatching { onLine(line) } }
                    }
                }
            }, "proc-reader").apply { isDaemon = true; start() }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSec)
            var code: Int? = null
            while (code == null) {
                if (runInterruptible { p.waitFor(250, TimeUnit.MILLISECONDS) }) { code = p.exitValue(); break }
                val now = System.nanoTime()
                if (now > deadline) { kill(p); code = TIMEOUT; break }
                if (stallSec > 0 && now - last.get() > TimeUnit.SECONDS.toNanos(stallSec)) { kill(p); code = STALLED; break }
            }
            // the reader ends when the pipe closes; don't wait forever on a grandchild that kept it open
            runInterruptible { reader.join(3000) }
            code!!
        } finally {
            // runs on cancellation too: the coroutine is gone, the process must go with it
            if (p.isAlive) withContext(NonCancellable) { kill(p) }
        }
    }

    /** SIGTERM, wait up to [graceMs], then SIGKILL. Never throws. */
    fun kill(p: Process, graceMs: Long = 1500) {
        runCatching { p.destroy() }
        runCatching { if (!p.waitFor(graceMs, TimeUnit.MILLISECONDS)) p.destroyForcibly() }
        runCatching { p.destroyForcibly() }
    }
}
