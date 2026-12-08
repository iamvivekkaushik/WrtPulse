package com.vivekkaushik.wrtpulse.net

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * JVM-side spike against a real router, skipped unless a host is supplied:
 *
 *   WRTPULSE_HOST=192.168.1.1 WRTPULSE_KEY=$HOME/.ssh/vk \
 *     ./gradlew testDebugUnitTest --tests '*ShellEndSpike*' -i
 *
 * How a terminal shell ends, as the terminal sees it (#62): a shell that exits — `exit`, or
 * killed by a signal — ends its output normally, and a connection that drops fails it with
 * [SshException.Disconnected]. The drop is the router's sshd ending this connection (`kill
 * $PPID` from inside the shell): nothing else on the router is touched.
 */
class ShellEndSpike {

    @Test
    fun `shell ends are told apart against a router`() = runBlocking {
        val host = System.getenv("WRTPULSE_HOST")
        assumeTrue("set WRTPULSE_HOST to run this spike", !host.isNullOrBlank())
        val keyPath = System.getenv("WRTPULSE_KEY")
        assumeTrue("set WRTPULSE_KEY to a private key the router accepts", !keyPath.isNullOrBlank())

        val target = SshTarget(host!!, 22, "root")
        val hostKeys = HostKeyStore(File.createTempFile("wrtpulse-known-hosts", ".txt"))
        val client = JschSshClient(hostKeys)
        hostKeys.trust(target, client.probeHostKey(target))
        val pem = File(keyPath!!).readBytes()

        /** Opens a shell on a connection of its own, types [line], and says how the output ended. */
        suspend fun endOf(line: String): Throwable? {
            val session = RouterSession(target, client, { SshAuth.PrivateKey(pem) })
            val shell = session.openShell(80, 24)
            return try {
                withTimeout(20_000) {
                    // Let the login settle, then type.
                    launch { delay(1_500); shell.write("$line\r") }
                    shell.output.collect()
                }
                null
            } catch (e: SshException) {
                e
            } finally {
                runCatching { shell.close() }
                runCatching { session.disconnect() }
            }
        }

        val exit = runCatching { endOf("exit") }
        println("exit        -> ${exit.exceptionOrNull() ?: exit.getOrNull() ?: "ended normally"}")
        check(exit.isSuccess && exit.getOrNull() == null) { "exit was not an exit: $exit" }

        val killed = runCatching { endOf("kill -9 \$\$") }
        println("kill -9 \$\$  -> ${killed.exceptionOrNull() ?: killed.getOrNull() ?: "ended normally"}")
        check(killed.isSuccess && killed.getOrNull() == null) { "a killed shell was not an exit: $killed" }

        val dropped = runCatching { endOf("kill \$PPID") }
        println("kill \$PPID  -> ${dropped.exceptionOrNull() ?: dropped.getOrNull() ?: "ended normally"}")
        check(dropped.getOrNull() is SshException.Disconnected) { "a dropped connection was not a drop: $dropped" }
    }
}
