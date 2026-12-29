package ir.opencodeapp.linux

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Collections

/** Real processes (sh): exit codes, streaming, hard timeout, stall timeout, cancellation and a pipe that would fill up. */
class ProcessRunnerTest {
    private fun sh(cmd: String) = ProcessBuilder("sh", "-c", cmd)

    @Test fun exitCodeAndLines() = runBlocking {
        val lines = Collections.synchronizedList(mutableListOf<String>())
        val code = ProcessRunner.run(sh("echo a; echo b 1>&2; exit 3"), timeoutSec = 20) { lines += it }
        assertEquals(3, code)
        assertEquals(listOf("a", "b"), lines.sorted())
    }

    @Test fun hardTimeoutKills() = runBlocking {
        val t0 = System.currentTimeMillis()
        val code = ProcessRunner.run(sh("while true; do echo tick; sleep 0.2; done"), timeoutSec = 1)
        assertEquals(ProcessRunner.TIMEOUT, code)
        assertTrue("took ${System.currentTimeMillis() - t0} ms", System.currentTimeMillis() - t0 < 8000)
    }

    @Test fun silentProcessIsStalled() = runBlocking {
        val code = ProcessRunner.run(sh("echo start; sleep 30"), timeoutSec = 60, stallSec = 1)
        assertEquals(ProcessRunner.STALLED, code)
    }

    @Test fun chattyOutputNeverBlocks() = runBlocking {
        var n = 0
        // ~6 MB through the pipe: without a dedicated reader this child would block on a full pipe forever
        val code = ProcessRunner.run(sh("i=0; while [ \$i -lt 60000 ]; do echo 'xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx'; i=\$((i+1)); done"), timeoutSec = 60) { n++ }
        assertEquals(0, code)
        assertEquals(60000, n)
    }

    @Test fun cancellationDestroysProcess() = runBlocking {
        var proc: Process? = null
        val job = launch(Dispatchers.IO) { ProcessRunner.run(sh("sleep 60"), timeoutSec = 120, onStart = { proc = it }) }
        while (proc == null) delay(20)
        delay(200)
        job.cancelAndJoin()
        assertFalse(proc!!.isAlive)
    }

    @Test fun killEscalatesToSigkill() {
        // a child that ignores SIGTERM still dies
        val p = sh("trap '' TERM; sleep 60").start()
        Thread.sleep(200)
        ProcessRunner.kill(p, graceMs = 300)
        assertTrue(p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS))
    }
}
