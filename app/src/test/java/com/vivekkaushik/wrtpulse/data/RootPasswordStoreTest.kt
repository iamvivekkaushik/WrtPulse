package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.RootPasswordStatus
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NEW = "blue-Kettle-orbit-9"

class RootPasswordStoreTest {

    private val target = SshTarget("192.168.1.1", identity = "home-gw")
    private val saved = mutableListOf<String>()

    /** A router the app signs in to with a password — blank, here, as fresh OpenWrt is. */
    private fun passwordRouter(router: FakeRootRouter = FakeRootRouter()): Pair<RouterSession, RootPasswordStore> {
        val client = FakeRootClient(router)
        // Fixed at sign-in, as onboarding's are: only the store may move them.
        val signedInWith = router.password.toCharArray()
        val live = RouterSession(target, client, { SshAuth.Password(signedInWith.copyOf()) })
        return live to RootPasswordStore(live, client, signsInWithKey = false) { pw -> saved += String(pw); true }
    }

    private fun keyRouter(router: FakeRootRouter): Pair<RouterSession, RootPasswordStore> {
        val client = FakeRootClient(router)
        val live = RouterSession(target, client, { SshAuth.PrivateKey(byteArrayOf(1, 2, 3)) })
        return live to RootPasswordStore(live, client, signsInWithKey = true) { pw -> saved += String(pw); true }
    }

    @Test
    fun `a blank router reads as blank, and as set once changed`() = runBlocking {
        val router = FakeRootRouter()
        val (_, store) = passwordRouter(router)
        store.load()
        assertEquals(RootPasswordStatus.BLANK, store.status)
        store.change(NEW.toCharArray())
        assertEquals(RootPasswordStatus.SET, store.status)
    }

    @Test
    fun `a change is proved by a fresh login as root before it is reported`() = runBlocking {
        val router = FakeRootRouter()
        val (_, store) = passwordRouter(router)
        val result = store.change(NEW.toCharArray())
        assertEquals(PasswordChange.Verified(byLogin = true, savedLoginUpdated = true), result)
        assertEquals(result, store.outcome)
        // The last login is the fresh one: as root, on this router's pinned identity, with the new password.
        val (fresh, auth) = router.logins.last()
        assertEquals("root", fresh.username)
        assertEquals("home-gw", fresh.identity)
        assertEquals(NEW, String((auth as SshAuth.Password).password))
    }

    @Test
    fun `a password router's saved login and live session follow, only after the login`() = runBlocking {
        val router = FakeRootRouter()
        val (live, store) = passwordRouter(router)
        store.change(NEW.toCharArray())
        assertEquals(listOf(NEW), saved)
        // A reconnect on the live session now presents the new password, not the blank one.
        live.disconnect()
        live.ensureConnected()
        assertEquals(NEW, router.passwordLogins.last())
    }

    @Test
    fun `a key router keeps its key and its saved login`() = runBlocking {
        val router = FakeRootRouter(dropbear = "dropbear.@dropbear[0].PasswordAuth='on'", keys = 1)
        val (live, store) = keyRouter(router)
        val result = store.change(NEW.toCharArray())
        assertEquals(PasswordChange.Verified(byLogin = true, savedLoginUpdated = false), result)
        assertTrue("the saved login is not touched", saved.isEmpty())
        live.disconnect()
        live.ensureConnected()
        assertTrue(router.logins.last().second is SshAuth.PrivateKey)
    }

    @Test
    fun `a refused fresh login leaves the saved login and the live session alone`() = runBlocking {
        val router = FakeRootRouter().apply { refusePasswordLogins = false }
        val (live, store) = passwordRouter(router)
        store.load()
        router.refusePasswordLogins = true
        val result = store.change(NEW.toCharArray())
        assertTrue(result is PasswordChange.Unproven)
        assertFalse((result as PasswordChange.Unproven).canRetry)
        assertTrue(saved.isEmpty())
        assertFalse("nothing to retry with a refusal", store.holdingPassword)
        // Still signed in on the session that made the change.
        assertTrue(live.isConnected)
    }

    @Test
    fun `a router that does not answer the check can be checked again`() = runBlocking {
        val router = FakeRootRouter(dropbear = "", keys = 0)
        val (_, store) = keyRouter(router)
        router.passwordLoginsTimeOut = true
        val first = store.change(NEW.toCharArray())
        assertTrue(first is PasswordChange.Unproven && first.canRetry)
        assertTrue("kept for the retry", store.holdingPassword)
        router.passwordLoginsTimeOut = false
        val second = store.checkAgain()
        assertEquals(PasswordChange.Verified(byLogin = true, savedLoginUpdated = false), second)
        assertFalse("dropped once proved", store.holdingPassword)
        assertEquals("passwd ran once; the retry only logs in", 1, router.inputs.size)
    }

    /** Root's entry moved, so the change landed: journaled kept, saying it is not proven yet, once. */
    @Test
    fun `a change that landed but is not proven yet is journaled kept, and Check again adds nothing`() = runBlocking {
        val router = FakeRootRouter(dropbear = "", keys = 0)
        val (live, store) = keyRouter(router)
        val sink = ListSink()
        live.journal = testJournal(sink)
        router.passwordLoginsTimeOut = true
        assertTrue(store.change(NEW.toCharArray()) is PasswordChange.Unproven)
        val e = sink.entries.single()
        assertEquals("Change root password", e.title)
        assertEquals(JournalResult.Kept, e.result)
        assertTrue(e.readBack!!, e.readBack!!.startsWith("root's entry changed; not proven by a fresh login yet: "))
        router.passwordLoginsTimeOut = false
        store.checkAgain()
        assertEquals(1, sink.entries.size)
    }

    /** Root's entry moved, but the fresh login with the new password was refused: no retry, so not kept. */
    @Test
    fun `a change whose fresh login was refused is journaled failed, not kept`() = runBlocking {
        val router = FakeRootRouter(dropbear = "", keys = 0)
        val (live, store) = keyRouter(router)
        val sink = ListSink()
        live.journal = testJournal(sink)
        router.refusePasswordLogins = true
        val result = store.change(NEW.toCharArray())
        assertTrue(result is PasswordChange.Unproven && !result.canRetry)
        val e = sink.entries.single()
        assertEquals(JournalResult.Failed, e.result)
        assertTrue(e.why!!, e.why!!.startsWith("A fresh login as root with the new password was refused, although root's entry changed."))
        assertEquals(null, e.readBack)
    }

    @Test
    fun `a refusal from passwd is a failure, and nothing is logged into or saved`() = runBlocking {
        val router = FakeRootRouter().apply { passwdExit = 1; passwdStderr = "passwd: unknown user root" }
        val (_, store) = passwordRouter(router)
        store.load()
        val loginsBefore = router.logins.size
        val result = store.change(NEW.toCharArray())
        assertEquals("passwd refused it: passwd: unknown user root", (result as PasswordChange.Failed).message.en())
        assertEquals("no fresh login after a failure", loginsBefore, router.logins.size)
        assertTrue(saved.isEmpty())
        assertFalse(store.holdingPassword)
    }

    /** A clean exit is not taken on trust: the re-read of /etc/shadow has to show root's entry moved. */
    @Test
    fun `passwd exiting cleanly without changing the entry is a failure`() = runBlocking {
        val router = FakeRootRouter(hash = "\$1\$old\$abc", password = "old").apply { passwdWrites = false }
        val (_, store) = passwordRouter(router)
        val result = store.change(NEW.toCharArray())
        assertTrue(result is PasswordChange.Failed)
        assertTrue((result as PasswordChange.Failed).message.en().contains("did not change"))
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `changing a password that is already set works the same way`() = runBlocking {
        val router = FakeRootRouter(hash = "\$1\$old\$abc", password = "old-one")
        val (live, store) = passwordRouter(router)
        assertEquals(PasswordChange.Verified(byLogin = true, savedLoginUpdated = true), store.change(NEW.toCharArray()))
        live.disconnect()
        live.ensureConnected()
        assertEquals(NEW, router.passwordLogins.last())
    }

    /**
     * Dropbear refusing root password logins makes a fresh login impossible, not failed. The
     * re-read is then the proof, and the screen says that rather than "a fresh login".
     */
    @Test
    fun `with root password logins off, the re-read is the proof and no login is tried`() = runBlocking {
        val router = FakeRootRouter(dropbear = "dropbear.@dropbear[0].RootPasswordAuth='off'", keys = 1)
        val (_, store) = keyRouter(router)
        val result = store.change(NEW.toCharArray())
        assertEquals(PasswordChange.Verified(byLogin = false, savedLoginUpdated = false), result)
        assertTrue("no password login was attempted", router.passwordLogins.isEmpty())
    }

    /**
     * The link can drop after passwd has written but before it answered. The change is then
     * neither assumed nor abandoned: the fresh login decides, and on a password router the
     * live session comes back on the new password.
     */
    @Test
    fun `a dropped link mid-change is settled by the fresh login`() = runBlocking {
        val router = FakeRootRouter()
        val (live, store) = passwordRouter(router)
        store.load()
        router.dropDuringPasswd = true
        val result = store.change(NEW.toCharArray())
        assertEquals(PasswordChange.Verified(byLogin = true, savedLoginUpdated = true), result)
        assertEquals("passwd is not run twice", 1, router.inputs.count { it.first == Commands.PASSWD_ROOT })
        assertEquals(RootPasswordStatus.SET, store.status)
        assertTrue(live.isConnected)
    }

    /**
     * Back pressed while the fresh login is out: the screen's scope goes, the change does not.
     * Stopping between passwd and the login would leave the router on the new password and the
     * app reconnecting with the old one.
     */
    @Test
    fun `closing the screen mid-change does not stop it half-way`() = runBlocking {
        val router = FakeRootRouter()
        val (live, store) = passwordRouter(router)
        store.load()
        router.passwordLoginDelayMs = 200
        val screen = launch { store.change(NEW.toCharArray()) }
        delay(50)
        assertEquals("passwd has run", NEW, router.password)
        screen.cancelAndJoin()
        // cancelAndJoin returns once the non-cancellable rest has finished.
        assertEquals(PasswordChange.Verified(byLogin = true, savedLoginUpdated = true), store.outcome)
        assertEquals(listOf(NEW), saved)
        assertFalse(store.busy)
        live.disconnect()
        live.ensureConnected()
        assertEquals(NEW, router.passwordLogins.last())
    }

    @Test
    fun `an empty or broken password never reaches the router`() = runBlocking {
        val router = FakeRootRouter()
        val (_, store) = passwordRouter(router)
        assertTrue(store.change(CharArray(0)) is PasswordChange.Failed)
        assertTrue(store.change("two\nlines".toCharArray()) is PasswordChange.Failed)
        assertTrue(router.inputs.isEmpty())
    }

    @Test
    fun `the caller's copy is left to the caller`() = runBlocking {
        val (_, store) = passwordRouter()
        val typed = NEW.toCharArray()
        store.change(typed)
        assertEquals(NEW, String(typed))
    }
}
