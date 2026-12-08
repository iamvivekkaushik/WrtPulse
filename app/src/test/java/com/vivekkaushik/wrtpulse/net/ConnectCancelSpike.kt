package com.vivekkaushik.wrtpulse.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * JVM-side spike against a real router, skipped unless a host is supplied:
 *
 *   WRTPULSE_HOST=192.168.1.1 WRTPULSE_KEY=$HOME/.ssh/vk \
 *     ./gradlew testDebugUnitTest --tests '*ConnectCancelSpike*' -i
 *
 * A connect cancelled while it dials — a tab closed while its reopen dials, a poll left with
 * the app — leaves no session signed in on the router. The router's own `netstat` counts the
 * SSH connections from this machine; only reads are run there.
 */
class ConnectCancelSpike {

    @Test
    fun `a connect cancelled mid-dial leaves no session on the router`() = runBlocking {
        val host = System.getenv("WRTPULSE_HOST")
        assumeTrue("set WRTPULSE_HOST to run this spike", !host.isNullOrBlank())
        val keyPath = System.getenv("WRTPULSE_KEY")
        assumeTrue("set WRTPULSE_KEY to a private key the router accepts", !keyPath.isNullOrBlank())

        val target = SshTarget(host!!, 22, "root")
        val hostKeys = HostKeyStore(File.createTempFile("wrtpulse-known-hosts", ".txt"))
        val client = JschSshClient(hostKeys)
        hostKeys.trust(target, client.probeHostKey(target))
        val pem = File(keyPath!!).readBytes()
        val auth = SshAuth.PrivateKey(pem)

        val watcher = RouterSession(target, client, { auth })
        try {
            val me = watcher.exec("echo \${SSH_CLIENT%% *}").stdout.trim()
            suspend fun sessionsFromHere(): Int = watcher.exec(
                "netstat -tn 2>/dev/null | grep ESTABLISHED | grep ':22 ' | grep -c ' $me:'",
            ).stdout.trim().toInt()

            val started = System.nanoTime()
            client.connect(target, auth, 10_000).close()
            val dialMs = (System.nanoTime() - started) / 1_000_000
            delay(2_000)
            val base = sessionsFromHere()
            println("a full connect takes $dialMs ms; SSH connections from $me before: $base")

            var midDial = 0
            for (fraction in listOf(0.2, 0.4, 0.6, 0.8)) {
                val at = (dialMs * fraction).toLong()
                val dial = CoroutineScope(Dispatchers.Default).async { client.connect(target, auth, 10_000) }
                delay(at)
                dial.cancel()
                val made = runCatching { dial.await() }.getOrNull()
                made?.close()
                delay(2_000)
                val now = sessionsFromHere()
                println("cancel at $at ms: ${if (made == null) "cancelled mid-dial" else "connect won the race"}; connections now $now")
                if (made == null) {
                    midDial++
                    check(now == base) { "a connect cancelled at $at ms left a session on the router ($now, was $base)" }
                }
            }
            check(midDial > 0) { "no cancel landed mid-dial" }
        } finally {
            runCatching { watcher.disconnect() }
        }
    }
}
