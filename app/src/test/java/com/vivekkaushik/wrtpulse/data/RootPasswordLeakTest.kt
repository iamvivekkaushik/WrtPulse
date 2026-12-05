package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Distinctive enough that finding it anywhere means it leaked there. */
private const val CANARY = "Zq7!canary-Root-pw-42"

/**
 * Where the new root password may go, and where it must never be.
 *
 * It may go to exactly two places: passwd's stdin, through the one exec channel that runs
 * `passwd root`; and the fresh login that proves it, as that login's password. It must never
 * be on a command line — what the screen shows, what the router's process list and its
 * journal would see — nor in any message the screen can show, which is what a user pastes
 * into a bug report (the app's report-a-problem link itself carries only the build and the
 * Android version). It never goes near a shell, so it cannot land in a Terminal tab's
 * scrollback or in ash's history file.
 */
class RootPasswordLeakTest {

    private val target = SshTarget("192.168.1.1", identity = "home-gw")

    private class Run(val router: FakeRootRouter, val store: RootPasswordStore, val journal: ListSink)

    private fun run(router: FakeRootRouter, prepare: (FakeRootRouter) -> Unit = {}): Run = runBlocking {
        val client = FakeRootClient(router)
        val signedInWith = router.password.toCharArray()
        val live = RouterSession(target, client, { SshAuth.Password(signedInWith.copyOf()) })
        val journal = ListSink()
        live.journal = testJournal(journal)
        val store = RootPasswordStore(live, client, signsInWithKey = false) { true }
        store.load()
        prepare(router)
        store.change(CANARY.toCharArray())
        Run(router, store, journal)
    }

    /** Every scenario the screen can end in, including a passwd that echoes what it read. */
    private fun scenarios(): List<Run> = listOf(
        run(FakeRootRouter()),
        run(FakeRootRouter()) { it.echoStdin = true },
        run(FakeRootRouter()) { it.echoStdin = true; it.passwdExit = 1; it.passwdStderr = "passwd: failure: " },
        run(FakeRootRouter()) { it.refusePasswordLogins = true },
        run(FakeRootRouter()) { it.passwordLoginsTimeOut = true },
        run(FakeRootRouter()) { it.dropDuringPasswd = true },
        run(FakeRootRouter(dropbear = "dropbear.@dropbear[0].PasswordAuth='off'")),
    )

    @Test
    fun `the shown command is passwd root with bullets, whatever the length`() {
        for (n in 0..64) {
            val preview = Commands.passwdPreview(n)
            assertTrue(preview.startsWith("$ ${Commands.PASSWD_ROOT}\n"))
            assertFalse(preview.contains(CANARY))
        }
        assertFalse(Commands.PASSWD_PREVIEW_NOTE.contains(CANARY))
    }

    @Test
    fun `no command line the router runs carries it`() {
        for (r in scenarios()) {
            for (command in r.router.execs + r.router.inputs.map { it.first }) {
                assertFalse("command line carried it: $command", command.contains(CANARY))
            }
            // The only stdin is passwd's, and it is the password twice — nothing else.
            for ((command, stdin) in r.router.inputs) {
                assertEquals(Commands.PASSWD_ROOT, command)
                assertEquals("$CANARY\n$CANARY\n", String(stdin, Charsets.UTF_8))
            }
            assertTrue(r.router.inputs.size <= 1)
        }
    }

    @Test
    fun `logins only ever carry it as the fresh login's password`() {
        for (r in scenarios()) {
            for ((t, _) in r.router.logins) {
                assertFalse(t.toString().contains(CANARY))
            }
        }
    }

    @Test
    fun `nothing the screen can show, or a report can quote, carries it`() {
        for (r in scenarios()) {
            val shown = listOfNotNull(
                r.store.outcome?.toString(),
                // As the screen shows them, resolved, and as a report would print them.
                (r.store.outcome as? PasswordChange.Unproven)?.message?.en(),
                (r.store.outcome as? PasswordChange.Failed)?.message?.en(),
                r.store.error?.en(),
                r.store.error?.toString(),
                r.store.info?.toString(),
            )
            assertTrue(shown.isNotEmpty())
            for (text in shown) assertFalse("shown text carried it: $text", text.contains(CANARY))
        }
    }

    /** The change journal (#25) lists every change, the command and the verdict; never the password. */
    @Test
    fun `the change journal has the change and never the password`() {
        for (r in scenarios()) {
            val e = r.journal.entries.single()
            assertEquals("Root password changed", e.title)
            assertTrue(e.commands.single().startsWith(Commands.PASSWD_ROOT))
            assertFalse("journal carried it: ${e.everything()}", e.everything().contains(CANARY))
        }
        assertEquals(JournalResult.Kept, scenarios().first().journal.entries.single().result)
    }

    @Test
    fun `no shell is opened, so nothing reaches a Terminal tab or shell history`() {
        for (r in scenarios()) assertEquals(0, r.router.shells)
    }

    @Test
    fun `no copy is held once a change has ended, unless a retry needs it`() {
        for (r in scenarios()) {
            val retry = (r.store.outcome as? PasswordChange.Unproven)?.canRetry == true
            assertEquals(r.store.outcome.toString(), retry, r.store.holdingPassword)
            r.store.forget()
            assertFalse(r.store.holdingPassword)
        }
    }
}
