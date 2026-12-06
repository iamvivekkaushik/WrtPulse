package com.vivekkaushik.wrtpulse.data

import com.jcraft.jsch.KeyPair
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshKeys
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.KeyFixtures
import com.vivekkaushik.wrtpulse.ops.KeyFixtures.PASS
import com.vivekkaushik.wrtpulse.ops.KeyImport
import com.vivekkaushik.wrtpulse.ops.KeysShell
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.coroutines.CoroutineContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The switch to a key the user already has, on a fake dropbear that judges logins by its own
 * authorized_keys. What runs, in what order, and what is left when any step fails.
 */
class KeyImportStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val target = SshTarget("192.168.1.1", identity = "home-gw")

    /** The app's own generated key, and two keys a user might bring. */
    private val app = KeyFixtures.jsch(KeyPair.ED25519)
    private val laptop = KeyFixtures.jsch(KeyPair.ED25519)
    private val desk = KeyFixtures.jsch(KeyPair.RSA, 2048)

    private fun line(kp: KeyPair, comment: String) = "${kp.keyTypeString} ${KeyFixtures.blob(kp)} $comment"
    private fun blob(kp: KeyPair) = KeyFixtures.blob(kp)

    /** The phone's side: the saved row's key, and the record of keys the user brought. */
    private class Phone(var stored: ByteArray?, val imported: MutableSet<String> = mutableSetOf()) {
        var saveWorks = true
        val saves = mutableListOf<String>()
        /** How many commands the router had run when the key was saved. */
        var savedAfter = -1

        fun current(): KeyImport.AppKey? =
            ImportedKeys.appKeyOf(stored?.let { SshKeys.publicLineFrom(it) }) { it in imported }
    }

    private class Rig(val router: FakeKeyRouter, val phone: Phone, val live: RouterSession, val store: KeyImportStore)

    /** A router the app signs in to with [signedInWith], its own key unless said otherwise. */
    private fun rig(router: FakeKeyRouter, signedInWith: KeyPair? = app, imported: Set<String> = emptySet()): Rig {
        val phone = Phone(signedInWith?.let { KeyFixtures.openssh(it, null) }, imported.toMutableSet())
        val client = FakeKeyClient(router)
        val pem = phone.stored
        val live = RouterSession(target, client, {
            if (pem != null) SshAuth.PrivateKey(pem.copyOf()) else SshAuth.Password(router.password!!.toCharArray())
        })
        val store = KeyImportStore(
            live, client,
            currentKey = { phone.current() },
            saveKey = { key, fingerprint ->
                if (!phone.saveWorks) false else {
                    phone.imported += fingerprint
                    phone.stored = key.copyOf()
                    phone.saves += fingerprint
                    phone.savedAfter = router.execs.size
                    true
                }
            },
        )
        return Rig(router, phone, live, store)
    }

    /** Opens the card: the router is read, the key taken in and, when it has one, unlocked. */
    private suspend fun Rig.bring(kp: KeyPair, passphrase: String? = null) {
        store.check()
        store.take(KeyFixtures.openssh(kp, passphrase))
        if (passphrase != null) assertTrue(store.unlock(passphrase.toCharArray()))
    }

    private suspend fun Rig.reconnectsWith(): String? {
        live.disconnect()
        live.ensureConnected()
        return FakeKeyRouter.blobOf(router.logins.last().second)
    }

    /** The reporter's question: the key is authorized already, so it is proved and used, and nothing is written. */
    @Test
    fun `a key already on the router is proved, switched to, and nothing is written`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"), line(laptop, "laptop@home"))
        val r = rig(router)
        r.bring(laptop)
        assertEquals("laptop@home", r.store.plan?.onRouter?.comment)
        assertTrue(r.store.ready)

        val out = r.store.use() as ImportOutcome.Switched
        assertFalse(out.added)
        assertNull(out.removed)
        assertEquals(blob(app), out.kept?.blob)
        assertTrue(out.keptGenerated)
        assertTrue("nothing written: ${router.writes}", router.writes.isEmpty())
        assertTrue(router.execs.all { it == Commands.KEY_IMPORT_READ || it == Commands.KEY_PROOF })
        assertEquals(listOf(line(app, "wrtpulse"), line(laptop, "laptop@home")), router.file)
        // Proved by a NEW login with that key alone, to the same router on its pinned identity.
        val (proofTarget, proofAuth) = router.logins.last()
        assertEquals(target, proofTarget)
        assertEquals(blob(laptop), FakeKeyRouter.blobOf(proofAuth))
        assertNull((proofAuth as SshAuth.PrivateKey).passphrase)
        // Saved once, and the live session now reconnects with it.
        assertEquals(listOf(Parsers.keyFingerprint(blob(laptop))), r.phone.saves)
        assertEquals(blob(laptop), r.reconnectsWith())
    }

    @Test
    fun `a new key is added, proved, saved, and only then does the app's own key come off`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"))
        val r = rig(router)
        r.bring(laptop)
        assertEquals(blob(app), r.store.plan?.removeOld?.blob)

        val out = r.store.use() as ImportOutcome.Switched
        assertTrue(out.added)
        assertEquals(blob(app), out.removed?.blob)
        assertNull(out.removalFailed)
        assertEquals(listOf(blob(laptop)), router.blobs())

        val add = router.execs.indexOfFirst { it.startsWith("mkdir -p /etc/dropbear") }
        val proof = router.execs.indexOf(Commands.KEY_PROOF)
        val remove = router.execs.indexOfFirst { it.contains("grep -vF '${blob(app)}'") }
        assertTrue("${router.execs}", add in 0 until proof)
        assertTrue("saved after the proof", r.phone.savedAfter > proof)
        assertTrue("saved before the removal", r.phone.savedAfter <= remove)
        // Every write is followed by a re-read that confirms it.
        assertEquals(Commands.KEY_IMPORT_READ, router.execs[add + 1])
        assertEquals(Commands.KEY_IMPORT_READ, router.execs[remove + 1])
        assertEquals(blob(laptop), r.reconnectsWith())
        // The steps the screen showed, each with its command, all done.
        assertEquals(4, r.store.steps.size)
        assertTrue(r.store.steps.all { it.state == ImportStep.State.Done })
        assertEquals(Commands.KEY_PROOF, r.store.steps[1].command)
    }

    @Test
    fun `a refused proof switches nothing and takes back out the line it added`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"))
        val r = rig(router)
        r.bring(laptop)
        r.live.ensureConnected()
        router.refuseKeys = true

        val out = r.store.use() as ImportOutcome.Failed
        assertTrue(out.message.en(), out.message.en().startsWith("The router refused a login with this key, so nothing switched."))
        assertTrue(out.message.en(), out.message.en().endsWith("The line this added was taken back out."))
        assertEquals(listOf(line(app, "wrtpulse")), router.file)
        assertTrue(r.phone.saves.isEmpty())
        router.refuseKeys = false
        assertEquals("the old key keeps working", blob(app), r.reconnectsWith())
    }

    @Test
    fun `a refused proof never touches a line that was there before`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"), line(laptop, "laptop@home"))
        val r = rig(router)
        r.bring(laptop)
        r.live.ensureConnected()
        router.refuseKeys = true

        assertTrue(r.store.use() is ImportOutcome.Failed)
        assertTrue(router.writes.isEmpty())
        assertEquals(2, router.file.size)
    }

    @Test
    fun `a proof that times out switches nothing either`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"))
        val r = rig(router)
        r.bring(laptop)
        r.live.ensureConnected()
        router.loginsTimeOut = true

        val out = r.store.use() as ImportOutcome.Failed
        assertTrue(out.message.en(), out.message.en().startsWith("Couldn't open a fresh login to prove it"))
        assertEquals(listOf(line(app, "wrtpulse")), router.file)
        assertTrue(r.phone.saves.isEmpty())
    }

    @Test
    fun `if the phone can't keep the key, nothing switches and the added line comes back out`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"))
        val r = rig(router)
        r.bring(laptop)
        r.phone.saveWorks = false

        val out = r.store.use() as ImportOutcome.Failed
        assertTrue(out.message.en(), out.message.en().startsWith("The key works, but WrtPulse couldn't keep it on this phone"))
        assertEquals(listOf(line(app, "wrtpulse")), router.file)
        assertEquals(blob(app), r.reconnectsWith())
    }

    /**
     * A hand-written file whose last line has no newline, with the add and the take-back run in
     * a real sh (and in busybox's, as on OpenWrt). The key goes on a line of its own, and the
     * line that was last before stays as it was.
     */
    @Test
    fun `a key added after a last line with no newline lands on its own line`() = runBlocking {
        for (busybox in listOf(false, true)) {
            val router = FakeKeyRouter(line(app, "wrtpulse"), line(laptop, "user@laptop"))
            router.shell = KeysShell(tmp.newFolder(), busybox)
            router.finalNewline = false
            val r = rig(router)
            r.bring(desk)

            val out = r.store.use()
            assertEquals("busybox=$busybox: ${router.file}", listOf(blob(laptop), blob(desk)), router.blobs())
            assertEquals("busybox=$busybox", line(laptop, "user@laptop"), router.file[0])
            assertTrue("busybox=$busybox: $out", out is ImportOutcome.Switched)
        }
    }

    @Test
    fun `a refused proof after such an add takes back its own line, and only that`() = runBlocking {
        for (busybox in listOf(false, true)) {
            val router = FakeKeyRouter(line(app, "wrtpulse"), line(laptop, "user@laptop"))
            router.shell = KeysShell(tmp.newFolder(), busybox)
            router.finalNewline = false
            val r = rig(router)
            r.bring(desk)
            r.live.ensureConnected()
            router.refuseKeys = true

            val out = r.store.use() as ImportOutcome.Failed
            assertEquals("busybox=$busybox", listOf(line(app, "wrtpulse"), line(laptop, "user@laptop")), router.file)
            assertTrue(out.message.en(), out.message.en().startsWith("The router refused a login with this key"))
            assertTrue(out.message.en(), out.message.en().endsWith("The line this added was taken back out."))
            val k = r.store.unlocked!!
            assertEquals(Commands.takeBackKey(k.type, k.blob, k.comment), r.store.steps.last().command)
        }
    }

    /**
     * The key brought is such a file's last line, labeled or not. Read in a real sh and in
     * busybox's, it is on the router: nothing is written, and the switch goes ahead. Were the
     * line to run into the next section's marker, the key would read as missing; the add would
     * find it there and write nothing, and the re-read would miss it again, every time.
     */
    @Test
    fun `a key on a last line with no newline is found there, and nothing is written`() = runBlocking {
        val bare = "${laptop.keyTypeString} ${blob(laptop)}"
        for (busybox in listOf(false, true)) {
            for ((last, label) in listOf(bare to "", line(laptop, "laptop@home") to "laptop@home")) {
                val router = FakeKeyRouter(line(app, "wrtpulse"), last)
                router.shell = KeysShell(tmp.newFolder(), busybox)
                router.finalNewline = false
                val r = rig(router)
                r.bring(laptop)
                val shown = r.store.plan

                val out = r.store.use()
                val where = "busybox=$busybox, label [$label]"
                assertTrue("$where: $out", out is ImportOutcome.Switched && !out.added)
                assertEquals(where, label, shown?.onRouter?.comment)
                assertTrue("$where, nothing written: ${router.writes}", router.writes.isEmpty())
                assertEquals(where, listOf(line(app, "wrtpulse"), last), router.file)
            }
        }
    }

    @Test
    fun `an add that doesn't land stops before the proof`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"))
        val r = rig(router)
        r.bring(laptop)
        router.addIsNoOp = true
        val logins = router.logins.size

        val out = r.store.use() as ImportOutcome.Failed
        assertTrue(out.message.en(), out.message.en().startsWith("The key didn't land in authorized_keys"))
        assertEquals("no proof was tried", logins, router.logins.size)
        assertTrue(r.phone.saves.isEmpty())
    }

    /**
     * OpenWrt's dropbear lets root in with no password at all when root has none, so a login
     * there proves nothing about the key. The fake lets anyone in then, as the router would.
     */
    @Test
    fun `a blank root password stops the switch before anything runs`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"), rootBlank = true)
        val r = rig(router)
        r.bring(laptop)
        assertTrue(r.store.plan?.blocked!!.en().startsWith("root has no password"))
        assertFalse(r.store.ready)

        val out = r.store.use() as ImportOutcome.Failed
        assertTrue(out.message.en().startsWith("root has no password"))
        assertTrue(router.writes.isEmpty())
        assertTrue(router.logins.none { FakeKeyRouter.blobOf(it.second) == blob(laptop) })
    }

    @Test
    fun `with password logins off, a blank root password no longer lets a bad key through`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"), rootBlank = true, dropbear = "dropbear.@dropbear[0].PasswordAuth='off'")
        val r = rig(router)
        r.bring(laptop)
        assertNull(r.store.plan?.blocked)
        r.live.ensureConnected()
        router.refuseKeys = true
        assertTrue(r.store.use() is ImportOutcome.Failed)
        assertEquals(listOf(line(app, "wrtpulse")), router.file)
    }

    @Test
    fun `a type this dropbear wasn't built with is refused before anything runs`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"), help = KeyFixtures.HELP_DEFAULT)
        val r = rig(router)
        val p384 = KeyFixtures.jsch(KeyPair.ECDSA, 384)
        r.bring(p384)
        assertTrue(r.store.plan?.blocked!!.en().contains("can't use ECDSA P-384 keys"))
        assertFalse(r.store.ready)
        assertTrue(r.store.use() is ImportOutcome.Failed)
        assertTrue(router.writes.isEmpty())
        assertTrue(router.logins.none { FakeKeyRouter.blobOf(it.second) == blob(p384) })
    }

    /** The first import may be how the user's laptop gets in: the second must leave it there. */
    @Test
    fun `a second import never takes the first key the user brought off the router`() = runBlocking {
        val router = FakeKeyRouter(line(laptop, "laptop@home"))
        val r = rig(router, signedInWith = laptop, imported = setOf(Parsers.keyFingerprint(blob(laptop))))
        r.bring(desk)
        val out = r.store.use() as ImportOutcome.Switched
        assertTrue(out.added)
        assertNull(out.removed)
        assertEquals(blob(laptop), out.kept?.blob)
        assertFalse(out.keptGenerated)
        assertEquals(listOf(blob(laptop), blob(desk)), router.blobs())
        assertTrue(router.execs.none { it.contains("grep -vF") })
    }

    @Test
    fun `a router signed into with a password gains the key and drops the password`() = runBlocking {
        val router = FakeKeyRouter(line(laptop, "laptop@home"), password = "old-router-pw")
        val r = rig(router, signedInWith = null)
        r.bring(laptop)
        val out = r.store.use() as ImportOutcome.Switched
        assertTrue(out.passwordDropped)
        assertNull(out.removed)
        assertNull(out.kept)
        assertTrue(router.writes.isEmpty())
        assertEquals(blob(laptop), r.reconnectsWith())
    }

    @Test
    fun `the key the app signs in with already is refused`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"))
        val r = rig(router)
        r.bring(app)
        assertEquals("WrtPulse already signs in to this router with this key.", r.store.plan?.blocked?.en())
        assertTrue(r.store.use() is ImportOutcome.Failed)
        assertTrue(router.writes.isEmpty())
    }

    @Test
    fun `a key behind options is refused rather than added a second time`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"), "command=\"/bin/true\" ${line(laptop, "laptop@home")}")
        val r = rig(router)
        r.bring(laptop)
        assertTrue(r.store.plan?.blocked!!.en().contains("options"))
        assertTrue(r.store.use() is ImportOutcome.Failed)
        assertTrue(router.writes.isEmpty())
    }

    /** dropbear takes the first line that matches, so the options line would be the one it used. */
    @Test
    fun `a key with an options line is refused even when a plain line has it too`() = runBlocking {
        val laptopLine = line(laptop, "laptop@home")
        val router = FakeKeyRouter(line(app, "wrtpulse"), "command=\"/usr/bin/backup.sh\" $laptopLine", laptopLine)
        val r = rig(router)
        r.bring(laptop)
        assertTrue(r.store.plan?.blocked?.en(), r.store.plan?.blocked?.en()?.contains("options") == true)
        assertFalse(r.store.ready)
        assertTrue(r.store.use() is ImportOutcome.Failed)
        assertTrue(router.writes.isEmpty())
        assertTrue(router.logins.none { FakeKeyRouter.blobOf(it.second) == blob(laptop) })
        assertTrue(r.phone.saves.isEmpty())
    }

    /**
     * A key switched off with a `#` is no key to dropbear: it is added as any new key is, in a
     * real sh, and a take-back leaves the commented line as it was.
     */
    @Test
    fun `a commented-out copy doesn't stop the import, and stays through a take-back`() = runBlocking {
        val commented = "#" + line(laptop, "laptop@home")
        for (busybox in listOf(false, true)) {
            val router = FakeKeyRouter(line(app, "wrtpulse"), commented)
            router.shell = KeysShell(tmp.newFolder(), busybox)
            val r = rig(router)
            r.bring(laptop)
            assertNull("busybox=$busybox", r.store.plan?.blocked)
            assertTrue("busybox=$busybox", r.store.plan?.add != null)
            r.live.ensureConnected()
            router.refuseKeys = true

            val failed = r.store.use() as ImportOutcome.Failed
            assertTrue(failed.message.en(), failed.message.en().endsWith("The line this added was taken back out."))
            assertEquals("busybox=$busybox", listOf(line(app, "wrtpulse"), commented), router.file)

            router.refuseKeys = false
            assertTrue("busybox=$busybox", r.store.use() is ImportOutcome.Switched)
            assertEquals("busybox=$busybox", commented, router.file.first())
            assertEquals("busybox=$busybox", listOf(blob(laptop)), router.blobs())
        }
    }

    /**
     * A hand-edited file holds the key only on lines dropbear skips: a tab in front, or two spaces
     * after the type. Neither counts as the key being there, so a line dropbear reads is added,
     * proved and switched to, and the copy is left as it was. Imitated, then in a real sh and in
     * busybox's; with the copy as the file's first line and as its last.
     */
    @Test
    fun `a key whose only copy dropbear skips is added, proved and switched to`() = runBlocking {
        for (busybox in listOf(null, false, true)) {
            for (dead in deadCopies(laptop)) {
                for (lines in listOf(listOf(dead, line(app, "wrtpulse")), listOf(line(app, "wrtpulse"), dead))) {
                    val router = FakeKeyRouter(*lines.toTypedArray())
                    if (busybox != null) router.shell = KeysShell(tmp.newFolder(), busybox)
                    val r = rig(router)
                    r.bring(laptop)
                    val where = "busybox=$busybox, $lines"
                    assertNull(where, r.store.plan?.blocked)
                    assertNull("$where: it is not on the router yet", r.store.plan?.onRouter)

                    val out = r.store.use()
                    assertTrue("$where: $out", out is ImportOutcome.Switched)
                    assertTrue(where, (out as ImportOutcome.Switched).added)
                    assertEquals(where, blob(app), out.removed?.blob)
                    assertEquals("$where: ${router.file}", 2, router.file.size)
                    assertEquals(where, dead, router.file[0])
                    assertTrue(where, router.file[1].startsWith("${laptop.keyTypeString} ${blob(laptop)}"))
                    assertEquals(where, blob(laptop), r.reconnectsWith())
                }
            }
        }
    }

    /** A take-back leaves such a copy as it was, and still reads as done: dropbear never let the key in through it. */
    @Test
    fun `a refused proof takes back only the added line, and leaves a copy dropbear skips`() = runBlocking {
        for (busybox in listOf(null, false, true)) {
            for (dead in deadCopies(laptop)) {
                val router = FakeKeyRouter(line(app, "wrtpulse"), dead)
                if (busybox != null) router.shell = KeysShell(tmp.newFolder(), busybox)
                val r = rig(router)
                r.bring(laptop)
                r.live.ensureConnected()
                router.refuseKeys = true

                val out = r.store.use()
                val where = "busybox=$busybox, [$dead]"
                assertTrue("$where: $out", out is ImportOutcome.Failed)
                val message = (out as ImportOutcome.Failed).message.en()
                assertTrue("$where: $message", message.startsWith("The router refused a login with this key"))
                assertTrue("$where: $message", message.endsWith("The line this added was taken back out."))
                assertEquals(where, listOf(line(app, "wrtpulse"), dead), router.file)
                assertTrue(where, r.phone.saves.isEmpty())
            }
        }
    }

    /** The re-read after the add wants a line dropbear reads: such a copy doesn't pass for the add having landed. */
    @Test
    fun `an add that doesn't land next to a copy dropbear skips stops before the proof`() = runBlocking {
        for (dead in deadCopies(laptop)) {
            val router = FakeKeyRouter(line(app, "wrtpulse"), dead)
            val r = rig(router)
            r.bring(laptop)
            router.addIsNoOp = true
            val logins = router.logins.size

            val out = r.store.use() as ImportOutcome.Failed
            assertEquals(dead, "The key didn't land in authorized_keys, so nothing switched.", out.message.en())
            assertEquals("$dead: no proof was tried", logins, router.logins.size)
            assertEquals(dead, listOf(line(app, "wrtpulse"), dead), router.file)
            assertTrue(dead, r.phone.saves.isEmpty())
        }
    }

    /** …nor when its only line left is one dropbear skips: the app's own key may then be the only way in. */
    @Test
    fun `the app's own key stays when the key it signs in with is only on a line dropbear skips`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"), line(laptop, "laptop@home"))
        val r = rig(router)
        r.bring(laptop)
        assertTrue(r.store.use() is ImportOutcome.Switched)
        router.file[1] = "\t" + router.file[1]
        assertTrue(r.store.removeKept().text.en().startsWith("Failed: the key WrtPulse signs in with isn't in authorized_keys"))
        assertEquals(listOf(line(app, "wrtpulse"), "\t" + line(laptop, "laptop@home")), router.file)
    }

    /**
     * The fake is held to the table the plan and the add are: it lets a key in from exactly the
     * lines dropbear reads it on with no options, and its stand-in for the add appends as the
     * real one does in a sh.
     */
    @Test
    fun `the fake router reads each shape of line as dropbear and the add do`() {
        val type = laptop.keyTypeString
        val add = Commands.authorizeKey(type, blob(laptop), "me@laptop")!!
        for ((shape, reads) in KeyFixtures.lineShapes(type, blob(laptop))) {
            assertEquals(shape, reads == KeyFixtures.Reads.PLAIN, FakeKeyRouter.dropbearReads(shape, type) == blob(laptop))
            val router = FakeKeyRouter(shape)
            router.run(add)
            assertEquals(shape, if (reads == KeyFixtures.Reads.NOT) 2 else 1, router.file.size)
        }
    }

    /** The key's line as a hand edit may leave it, and dropbear never reads it: a tab in front, or two spaces after the type. */
    private fun deadCopies(kp: KeyPair) = listOf(
        "\t" + line(kp, "me@laptop"),
        "${kp.keyTypeString}  ${blob(kp)} me@laptop",
    )

    @Test
    fun `after a switch that wrote nothing, the app's own key comes off on request`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"), line(laptop, "laptop@home"))
        val r = rig(router)
        r.bring(laptop)
        r.store.use()
        assertEquals("Took wrtpulse off the router", r.store.removeKept().text.en())
        assertEquals(listOf(line(laptop, "laptop@home")), router.file)
        val out = r.store.outcome as ImportOutcome.Switched
        assertNull(out.kept)
        assertEquals(blob(app), out.removed?.blob)
        assertEquals(Commands.KEY_IMPORT_READ, router.execs.last())
    }

    @Test
    fun `the app's own key stays when the key it signs in with is gone from the file`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"), line(laptop, "laptop@home"))
        val r = rig(router)
        r.bring(laptop)
        r.store.use()
        router.file.removeAt(1)
        assertTrue(r.store.removeKept().text.en().startsWith("Failed: the key WrtPulse signs in with isn't in authorized_keys"))
        assertEquals(listOf(line(app, "wrtpulse")), router.file)
    }

    @Test
    fun `an encrypted key is unlocked once, and a wrong passphrase leaves it locked`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"), line(laptop, "laptop@home"))
        val r = rig(router)
        r.store.check()
        r.store.take(KeyFixtures.openssh(laptop, PASS))
        assertTrue(r.store.needsPassphrase)
        // OpenSSH keeps the public half in clear, so the router's answer shows before unlocking.
        assertEquals("laptop@home", r.store.plan?.onRouter?.comment)
        assertFalse(r.store.ready)

        assertFalse(r.store.unlock("not-it".toCharArray()))
        assertEquals("That passphrase didn't unlock it.", r.store.unlockError?.en())
        assertTrue(r.store.needsPassphrase)

        val typed = PASS.toCharArray()
        assertTrue(r.store.unlock(typed))
        assertEquals("the caller's copy is the caller's to wipe", PASS, String(typed))
        assertFalse(r.store.needsPassphrase)
        assertTrue(r.store.ready)
        assertTrue(r.store.use() is ImportOutcome.Switched)
    }

    @Test
    fun `no copy of the key is held once it is used or forgotten`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"), line(laptop, "laptop@home"))
        val r = rig(router)
        r.store.check()
        r.store.take(KeyFixtures.openssh(laptop, PASS))
        assertTrue(r.store.holdingKey)
        r.store.forget()
        assertFalse(r.store.holdingKey)

        r.store.take(KeyFixtures.openssh(laptop, PASS))
        r.store.unlock(PASS.toCharArray())
        assertTrue(r.store.holdingKey)
        r.store.use()
        assertFalse("wiped once saved", r.store.holdingKey)
    }

    @Test
    fun `a failed switch keeps the unlocked key for another try`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"))
        val r = rig(router)
        r.bring(laptop, PASS)
        r.live.ensureConnected()
        router.loginsTimeOut = true
        assertTrue(r.store.use() is ImportOutcome.Failed)
        assertTrue(r.store.holdingKey)
        router.loginsTimeOut = false
        assertTrue(r.store.use() is ImportOutcome.Switched)
    }

    /** Leaving the screen mid-switch must not strand a line nobody decided on, or a saved key the session ignores. */
    @Test
    fun `a switch runs to its end even if the screen that started it goes away`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"))
        val r = rig(router)
        r.bring(laptop)
        r.live.ensureConnected()
        router.loginDelayMs = 300
        val screen = launch { r.store.use() }
        delay(100)
        assertTrue("the add has run", router.blobs().contains(blob(laptop)))
        screen.cancelAndJoin()
        assertTrue(r.store.outcome is ImportOutcome.Switched)
        assertEquals(listOf(blob(laptop)), router.blobs())
        assertFalse(r.store.running)
        router.loginDelayMs = 0
        assertEquals(blob(laptop), r.reconnectsWith())
    }

    /** The design's one button: a wrong passphrase stops it before the router hears anything. */
    @Test
    fun `a wrong passphrase stops the button before the router hears anything`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"), line(laptop, "laptop@home"))
        val r = rig(router)
        r.store.check()
        r.store.take(KeyFixtures.openssh(laptop, PASS))
        val before = router.execs.size

        assertNull(r.store.unlockAndUse("not-it".toCharArray()))
        assertEquals("That passphrase didn't unlock it.", r.store.unlockError?.en())
        assertEquals(before, router.execs.size)
        assertTrue(router.logins.none { FakeKeyRouter.blobOf(it.second) == blob(laptop) })

        assertTrue(r.store.unlockAndUse(PASS.toCharArray()) is ImportOutcome.Switched)
        assertTrue(router.writes.isEmpty())
    }

    /**
     * An OpenSSH key keeps its label inside the encryption, so the line to add can't be shown
     * whole until it is open. The press that unlocks it stops there; the next one runs the line
     * that was on screen, label and all.
     */
    @Test
    fun `a line to add is shown, label and all, before the press that runs it`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"))
        val r = rig(router)
        val labelled = KeyFixtures.jsch(KeyPair.ED25519).apply { publicKeyComment = "me@desk" }
        r.store.check()
        r.store.take(KeyFixtures.openssh(labelled, PASS))
        assertTrue(r.store.unlocksFirst)
        assertFalse(r.store.plan!!.add!!.contains("me@desk"))

        assertNull(r.store.unlockAndUse(PASS.toCharArray()))
        assertTrue("nothing written by the unlocking press", router.writes.isEmpty())
        val shown = r.store.plan!!.add!!
        assertTrue(shown, shown.contains("echo 'ssh-ed25519 ${blob(labelled)} me@desk' >>"))
        assertFalse(r.store.unlocksFirst)

        assertTrue(r.store.unlockAndUse(null) is ImportOutcome.Switched)
        assertEquals(shown, router.writes.first())
        assertTrue(router.file.contains("ssh-ed25519 ${blob(labelled)} me@desk"))
    }

    /** The reporter's case needs no second press: nothing is added, so nothing is left to show. */
    @Test
    fun `a key already on the router unlocks and switches in one press`() = runBlocking {
        val labelled = KeyFixtures.jsch(KeyPair.ED25519).apply { publicKeyComment = "me@desk" }
        val router = FakeKeyRouter(line(app, "wrtpulse"), line(labelled, "desk"))
        val r = rig(router)
        r.store.check()
        r.store.take(KeyFixtures.openssh(labelled, PASS))
        assertFalse(r.store.unlocksFirst)
        assertTrue(r.store.unlockAndUse(PASS.toCharArray()) is ImportOutcome.Switched)
        assertTrue(router.writes.isEmpty())
    }

    @Test
    fun `a key whose public half is encrypted too is unlocked before anything else`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"), line(laptop, "laptop@home"))
        val r = rig(router)
        r.store.check()
        r.store.take(KeyFixtures.pem(desk, PASS))
        assertNull(r.store.publicKey)
        assertNull(r.store.plan)
        assertTrue(r.store.unlocksFirst)
        assertTrue(r.store.unlock(PASS.toCharArray()))
        assertEquals(blob(desk), r.store.publicKey?.blob)
        assertNull(r.store.plan?.onRouter)
        assertTrue(router.writes.isEmpty())
    }

    /** No read of the router, no plan on screen, and so no press: nothing runs that wasn't shown. */
    @Test
    fun `a failed first read leaves the button off and writes nothing`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"))
        val r = rig(router)
        r.live.ensureConnected()
        router.readFails = true
        r.store.check()
        assertEquals("Couldn't read authorized_keys.", r.store.checkError?.en())
        r.store.take(KeyFixtures.openssh(laptop, null))
        assertNull(r.store.plan)
        assertFalse(r.store.ready)

        router.readFails = false
        val out = r.store.use() as ImportOutcome.Failed
        assertTrue(out.message.en(), out.message.en().contains("hasn't been read, so nothing was tried"))
        assertTrue(router.writes.isEmpty())
        assertTrue(router.logins.none { FakeKeyRouter.blobOf(it.second) == blob(laptop) })

        r.store.check()
        assertTrue("read again, the plan is back", r.store.ready)
    }

    /** What the screen showed is what runs: a file that moved meanwhile stops the press before it writes. */
    @Test
    fun `a file that changed since the screen read it stops the press before any write`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"), line(laptop, "laptop@home"))
        val r = rig(router)
        r.bring(laptop)
        assertTrue(r.store.plan!!.writesNothing)
        router.file.removeAt(1)

        val out = r.store.use() as ImportOutcome.Failed
        assertTrue(out.message.en(), out.message.en().startsWith("authorized_keys changed since this screen read it, so nothing was written."))
        assertTrue(router.writes.isEmpty())
        assertTrue(router.logins.none { FakeKeyRouter.blobOf(it.second) == blob(laptop) })
        // The screen now shows the add and the removal; the next press runs exactly those.
        val shown = r.store.plan!!
        assertTrue(shown.add != null && shown.removeOld != null)
        assertTrue(r.store.use() is ImportOutcome.Switched)
        assertEquals(listOf(shown.add, Commands.removeKey(shown.removeOld!!.blob)), router.writes)
    }

    /** A card closed while a key was still being read or decrypted keeps nothing of it. */
    @Test
    fun `a read or a decrypt that finishes after the card closed is wiped, not kept`() = runBlocking {
        val gate = HeldDispatcher()
        val router = FakeKeyRouter(line(app, "wrtpulse"))
        val client = FakeKeyClient(router)
        val live = RouterSession(target, client, { SshAuth.PrivateKey(KeyFixtures.openssh(app, null)) })
        val store = KeyImportStore(live, client, currentKey = { null }, saveKey = { _, _ -> true }, crypto = gate)

        val pasted = KeyFixtures.openssh(laptop, null)
        val reading = launch { store.take(pasted) }
        yieldUntil { gate.waiting }
        store.forget()
        gate.release()
        reading.join()
        assertNull(store.read)
        assertFalse(store.holdingKey)
        assertTrue("the pasted bytes were wiped", pasted.all { it == 0.toByte() })

        store.take(KeyFixtures.openssh(laptop, PASS))
        assertTrue(store.needsPassphrase)
        gate.hold()
        val unlocking = launch { store.unlock(PASS.toCharArray()) }
        yieldUntil { gate.waiting }
        store.forget()
        gate.release()
        unlocking.join()
        // The decrypt worked on its own copy and finished: what it made was wiped, not kept.
        assertNull(store.unlocked)
        assertNull(store.unlockError)
        assertFalse(store.holdingKey)
    }

    /**
     * The card's own scope runs these, and closing the card cancels it while bcrypt or Argon2 is
     * still at work. A result handed back to a cancelled caller would be thrown away unwiped, so
     * it has to come back to the store, which then wipes it: the card was closed.
     */
    @Test
    fun `a read or a decrypt whose caller is cancelled still comes back to be wiped`() = runBlocking {
        val gate = HeldDispatcher()
        val router = FakeKeyRouter(line(app, "wrtpulse"))
        val client = FakeKeyClient(router)
        val live = RouterSession(target, client, { SshAuth.PrivateKey(KeyFixtures.openssh(app, null)) })
        val store = KeyImportStore(live, client, currentKey = { null }, saveKey = { _, _ -> true }, crypto = gate)

        val pasted = KeyFixtures.openssh(laptop, null)
        val reading = launch { store.take(pasted) }
        yieldUntil { gate.waiting }
        store.forget()
        reading.cancel()
        gate.release()
        reading.join()
        assertTrue("the pasted bytes were wiped", pasted.all { it == 0.toByte() })
        assertNull(store.read)
        assertFalse(store.holdingKey)

        store.take(KeyFixtures.openssh(laptop, PASS))
        gate.hold()
        var returned: Boolean? = null
        val unlocking = launch { returned = store.unlock(PASS.toCharArray()) }
        yieldUntil { gate.waiting }
        store.forget()
        unlocking.cancel()
        gate.release()
        unlocking.join()
        // It returned rather than threw, so the decrypted key reached the branch that wipes it.
        assertEquals(false, returned)
        assertFalse(store.unlocking)
        assertNull(store.unlocked)
        assertFalse(store.holdingKey)
    }

    /** The press that unlocks and switches in one: gone with its card, it switches nothing. */
    @Test
    fun `a press whose caller is cancelled while it unlocks runs nothing on the router`() = runBlocking {
        val gate = HeldDispatcher()
        val router = FakeKeyRouter(line(app, "wrtpulse"), line(laptop, "laptop@home"))
        val client = FakeKeyClient(router)
        val live = RouterSession(target, client, { SshAuth.PrivateKey(KeyFixtures.openssh(app, null)) })
        val store = KeyImportStore(live, client, currentKey = { null }, saveKey = { _, _ -> true }, crypto = gate)
        gate.release()
        store.check()
        store.take(KeyFixtures.openssh(laptop, PASS))
        assertFalse(store.unlocksFirst)
        val reads = router.execs.size

        gate.hold()
        val press = launch { store.unlockAndUse(PASS.toCharArray()) }
        yieldUntil { gate.waiting }
        press.cancel()
        gate.release()
        press.join()
        assertEquals(reads, router.execs.size)
        assertTrue(router.logins.none { FakeKeyRouter.blobOf(it.second) == blob(laptop) })
        assertNull(store.outcome)
    }

    @Test
    fun `nothing here opens a shell or sends anything on stdin`() = runBlocking {
        val router = FakeKeyRouter(line(app, "wrtpulse"))
        val r = rig(router)
        r.bring(laptop, PASS)
        r.store.use()
        assertEquals(0, router.shells)
        assertTrue(router.inputs.isEmpty())
    }

    /**
     * Holds what is dispatched to it while closed, so a test can act in between; once [release]d
     * it runs everything at once, so code that dispatches again can't wait on it forever.
     */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val queue = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        @Volatile private var open = false
        val waiting: Boolean get() = queue.isNotEmpty()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (open) block.run() else queue += block
        }
        fun hold() {
            open = false
        }
        fun release() {
            open = true
            while (true) (queue.poll() ?: return).run()
        }
    }

    private suspend fun yieldUntil(condition: () -> Boolean) {
        repeat(1000) {
            if (condition()) return
            yield()
        }
        error("never happened")
    }
}
