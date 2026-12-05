package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshKeys
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What System › SSH keys says after each action, word for word, and whether it worked (#18). */
class SshKeyStoreMessagesTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    private val laptop = SshKeys.generateEd25519("laptop").publicLine
    private val app = SshKeys.generateEd25519("wrtpulse").publicLine

    private fun blob(line: String) = line.split(' ')[1]

    /** authorized_keys as [lines]; every other command goes to [write], which may change them. */
    private inner class Router(
        val lines: MutableList<String>,
        private val write: Router.(String) -> ExecResult,
    ) : RouterSession(SshTarget("192.168.0.1"), unusedClient, { error("unused") }) {
        override suspend fun exec(command: String, timeoutMs: Long): ExecResult =
            if (command == Commands.SSH_KEYS) {
                ExecResult("${Commands.SECTION} keys\n${lines.joinToString("\n")}\n", "", 0)
            } else write(command)
    }

    private fun store(vararg lines: String, appLine: String? = null, write: Router.(String) -> ExecResult) =
        SshKeyStore(Router(lines.toMutableList(), write), appLine)

    private val nothing: Router.(String) -> ExecResult = { error("nothing may reach the router: $it") }

    @Test
    fun `an add that lands, and one that is already there`() = runBlocking {
        val s = store(write = { lines += laptop; ExecResult("", "", 0) })
        s.load()
        s.add(laptop).let {
            assertEquals(Outcome.Kind.Done, it.kind)
            assertEquals("Installed ${Parsers.keyFingerprint(blob(laptop)).take(20)}…", it.text.en())
        }
        s.add(laptop).let {
            assertEquals(Outcome.Kind.NotSent, it.kind)
            assertEquals("That key is already installed.", it.text.en())
        }
    }

    @Test
    fun `an add the router refuses or that never lands is a failure`() = runBlocking {
        store(write = nothing).add("hello").let {
            assertEquals(Outcome.Kind.Failed, it.kind)
            assertEquals(
                "Failed: that is not a public key line. Paste the contents of a .pub file — it starts with " +
                    "ssh-ed25519 or ssh-rsa.",
                it.text.en(),
            )
        }
        store(write = { ExecResult("", "sh: can't create /etc/dropbear/authorized_keys: Read-only file system", 1) })
            .add(laptop).let {
                assertEquals(Outcome.Kind.Failed, it.kind)
                assertEquals(1, it.exitCode)
                assertEquals("Failed: sh: can't create /etc/dropbear/authorized_keys: Read-only file system", it.text.en())
            }
        store(write = { ExecResult("", "", 0) }).add(laptop).let {
            assertEquals("Failed: the key did not land in the file", it.text.en())
            assertNull(it.exitCode)
        }
        store(write = { throw SshException.Disconnected() }).add(laptop).let {
            assertEquals(Outcome.Kind.Failed, it.kind)
            assertEquals("Failed: Connection lost", it.text.en())
        }
    }

    @Test
    fun `removing and relabelling say what the re-read found`() = runBlocking {
        val s = store(laptop, app, appLine = app, write = { command ->
            if (command == Commands.removeKey(blob(laptop))) lines.removeAt(0)
            ExecResult("", "", 0)
        })
        s.load()
        val key = s.keys.first { it.blob == blob(laptop) }
        assertEquals("Removed laptop", s.remove(key).text.en())

        val stuck = store(laptop, app, write = { ExecResult("", "", 0) })
        stuck.load()
        stuck.remove(stuck.keys.first()).let {
            assertEquals(Outcome.Kind.Failed, it.kind)
            assertEquals("Failed: the key is still in the file.", it.text.en())
        }
        val refused = store(laptop, app, write = { ExecResult("", "", 1) })
        refused.load()
        refused.remove(refused.keys.first()).let {
            assertEquals("Failed: exit 1", it.text.en())
            assertEquals(1, it.exitCode)
        }

        val relabel = store(laptop, write = { lines[0] = lines[0].substringBeforeLast(' '); ExecResult("", "", 0) })
        relabel.load()
        val k = relabel.keys.single()
        assertEquals(Outcome.Kind.NotSent, relabel.rename(k, "laptop").kind)
        assertEquals("That is already its label.", relabel.rename(k, "laptop").text.en())
        assertEquals("Renamed to (no label)", relabel.rename(k, "").text.en())
    }

    @Test
    fun `the app's own key is refused for removal and installed by name`() = runBlocking {
        val s = store(app, laptop, appLine = app, write = nothing)
        s.load()
        s.remove(s.keys.first { it.isAppKey }).let {
            assertEquals(Outcome.Kind.Failed, it.kind)
            assertEquals(
                "Failed: This is the key WrtPulse is signed in with. Removing it ends this session and the app cannot reconnect.",
                it.text.en(),
            )
        }
        assertEquals("The app's key is already installed.", s.installAppKey().text.en())
        assertEquals(
            "Failed: this router has no app key stored. Re-add it from the router list to generate one.",
            store(write = nothing).installAppKey().text.en(),
        )
        val fresh = store(laptop, appLine = app, write = { lines += app; ExecResult("", "", 0) })
        fresh.load()
        fresh.installAppKey().let {
            assertEquals(Outcome.Kind.Done, it.kind)
            assertEquals("Installed the app's key", it.text.en())
        }
    }
}
