package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.HostKeyStore
import com.vivekkaushik.wrtpulse.net.JschSshClient
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * JVM-side spike against a real router, skipped unless a host is supplied:
 *
 *   WRTPULSE_HOST=192.168.1.1 WRTPULSE_KEY=$HOME/.ssh/vk \
 *     ./gradlew testDebugUnitTest --tests '*TerminalCloseSpike*' -i
 *
 * Closing a terminal tab closes its shell on the router: the tab's `ash` is gone within a
 * moment even though it sat idle at its prompt, and so is a shell whose tab was closed
 * while it was still opening. The other tab's shell and the connection stay up. Only
 * `echo` and reads of /proc are run on the router.
 */
class TerminalCloseSpike {

    @Test
    fun `a closed tab's shell is gone from the router`() = runBlocking {
        val host = System.getenv("WRTPULSE_HOST")
        assumeTrue("set WRTPULSE_HOST to run this spike", !host.isNullOrBlank())
        val keyPath = System.getenv("WRTPULSE_KEY")
        assumeTrue("set WRTPULSE_KEY to a private key the router accepts", !keyPath.isNullOrBlank())

        val target = SshTarget(host!!, 22, "root")
        val hostKeys = HostKeyStore(File.createTempFile("wrtpulse-known-hosts", ".txt"))
        val client = JschSshClient(hostKeys)
        hostKeys.trust(target, client.probeHostKey(target))
        val pem = File(keyPath!!).readBytes()
        val session = RouterSession(target, client, { SshAuth.PrivateKey(pem) })
        // The tabs run on this one thread, as they do on the main thread in the app.
        val scope = CoroutineScope(coroutineContext + Job())
        val sessions = TerminalSessions(session, scope)

        suspend fun waitFor(what: String, timeoutMs: Long = 10_000, test: suspend () -> Boolean) {
            withTimeout(timeoutMs) { while (!test()) delay(50) }.also { println("  $what") }
        }

        /** The shell's own pid and its parent's — dropbear's process for this connection. */
        suspend fun pids(engine: TermEngine): Pair<Int, Int> {
            waitFor("shell at its prompt") { engine.connected && engine.promptLine() != null }
            engine.send("echo PID=\$\$ PPID=\$PPID\r")
            val found = Regex("""PID=(\d+) PPID=(\d+)""")
            var match: MatchResult? = null
            waitFor("pid echoed") {
                match = engine.text.firstNotNullOfOrNull { found.find(it) }
                match != null
            }
            return match!!.groupValues[1].toInt() to match!!.groupValues[2].toInt()
        }

        suspend fun alive(pid: Int): Boolean =
            session.exec("[ -d /proc/$pid ] && echo alive || echo gone").stdout.trim() == "alive"

        /** Login shells (`-ash`) on this connection, the ones the tabs opened. */
        suspend fun loginShells(connection: Int): Int = session.exec(
            "n=0; for s in /proc/[0-9]*/status; do " +
                "grep -q \"^PPid:[[:space:]]*$connection\$\" \$s 2>/dev/null || continue; " +
                "[ \"\$(head -c 4 \${s%/status}/cmdline 2>/dev/null)\" = \"-ash\" ] && n=\$((n+1)); " +
                "done; echo \$n",
        ).stdout.trim().toInt()

        try {
            sessions.open()
            val (kept, connection) = pids(sessions.tabs[0])
            sessions.open()
            val (closed, sameConnection) = pids(sessions.tabs[1])
            check(connection == sameConnection) { "tabs on different connections: $connection, $sameConnection" }
            println("tab 0 shell $kept, tab 1 shell $closed, connection $connection")
            check(loginShells(connection) == 2) { "expected two login shells before the close" }

            // Tab 1 sits idle at its prompt: nothing will come from it to wake a blocked read.
            val started = System.nanoTime()
            sessions.close(1)
            waitFor("closed tab's shell gone", timeoutMs = 5_000) { !alive(closed) }
            println("closed tab's ash $closed gone after ${(System.nanoTime() - started) / 1_000_000} ms")
            check(alive(kept)) { "the other tab's shell went too" }
            check(loginShells(connection) == 1) { "a login shell was left behind" }

            // A tab closed while its shell is still opening: the shell that comes up is hung up.
            // The short wait lets the tab start asking for its shell; the channel takes far
            // longer than that to come up.
            sessions.open()
            val opening = sessions.tabs[1]
            delay(5)
            println("closing a tab while its shell is ${opening.status}")
            check(opening.status == TermEngine.Status.Opening) { "the shell came up before the close" }
            sessions.close(1)
            delay(3_000)
            val left = loginShells(connection)
            println("login shells after closing a tab while it opened: $left")
            check(left == 1) { "the shell of a tab closed while it opened was left behind" }
            check(alive(kept)) { "the other tab's shell went" }
        } finally {
            sessions.closeAll()
            scope.cancel()
            runCatching { session.disconnect() }
        }
    }
}
