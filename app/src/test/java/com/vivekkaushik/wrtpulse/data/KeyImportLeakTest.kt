package com.vivekkaushik.wrtpulse.data

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.jcraft.jsch.Logger
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshKeys
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.KeyFixtures
import com.vivekkaushik.wrtpulse.ops.KeyImport
import com.vivekkaushik.wrtpulse.text.en
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Distinctive enough that finding it anywhere means it leaked there. */
private const val CANARY = "Zq7!canary-Key-pass-42"

/**
 * Where a key the user brings, and its passphrase, may go — and where they must never be.
 *
 * The passphrase goes to one place: JSch's decrypt, on the phone. The private key goes to two:
 * the fresh login that proves it, as that login's key, and the saved row, sealed (here, the
 * save callback). Neither is ever on a command line — the router only ever hears the public
 * half — nor in any step, outcome or message the screen can show, which is what a user pastes
 * into a bug report, nor in a log line: the app writes none of its own, and JSch's, captured
 * here at every level, must not carry them either. Nothing goes near a shell or a stdin.
 */
class KeyImportLeakTest {

    private val target = SshTarget("192.168.1.1", identity = "home-gw")
    private val app = KeyFixtures.jsch(KeyPair.ED25519)

    private fun line(blob: String, type: String, comment: String) = "$type $blob $comment"

    /** One scenario's leftovers: everything that could have carried a secret. */
    private class Run(
        val name: String,
        val router: FakeKeyRouter,
        val store: KeyImportStore,
        val input: ByteArray,
        val blob: String,
        /** The key as the store held it once unlocked: what the proof and the save carry. */
        val unlocked: ByteArray?,
        val saved: List<ByteArray>,
        val shown: List<String>,
        val logs: List<String>,
    ) {
        override fun toString() = name
    }

    private fun run(
        name: String,
        input: ByteArray,
        type: String,
        blob: String,
        router: FakeKeyRouter,
        wrongFirst: Boolean = false,
        saveWorks: Boolean = true,
        refuseProof: Boolean = false,
        takeOldOff: Boolean = false,
    ): Run = jschLogs { logs ->
        runBlocking {
            val client = FakeKeyClient(router)
            val appPem = KeyFixtures.openssh(app, null)
            val live = RouterSession(target, client, { SshAuth.PrivateKey(appPem.copyOf()) })
            val saved = mutableListOf<ByteArray>()
            var stored = appPem
            val store = KeyImportStore(
                live, client,
                currentKey = { ImportedKeys.appKeyOf(SshKeys.publicLineFrom(stored)) { false } },
                saveKey = { pem, _ -> if (saveWorks) { saved += pem.copyOf(); stored = pem.copyOf(); true } else false },
            )
            val shown = mutableListOf<String>()
            store.check()
            store.take(input.copyOf())
            shown += store.read.toString()
            if (wrongFirst) {
                store.unlock("$CANARY-not".toCharArray())
                shown += listOfNotNull(store.unlockError?.en(), store.unlockError?.toString())
            }
            store.unlock(CANARY.toCharArray())
            val held = heldKey(store)
            shown += listOfNotNull(
                store.unlockError?.en(), store.unlockError?.toString(), store.unlocked?.toString(), store.plan?.toString(),
                store.plan?.blocked?.en(), store.checkError?.en(),
            )
            if (refuseProof) router.refuseKeys = true
            val outcome = store.use()
            shown += outcome.toString()
            shown += listOfNotNull((outcome as? ImportOutcome.Failed)?.message?.en())
            if (takeOldOff) store.removeKept().let { shown += it.text.en(); shown += it.toString() }
            shown += store.steps.map { it.toString() }
            shown += store.steps.flatMap { listOfNotNull(it.label.en(), it.detail?.en()) }
            shown += listOfNotNull(store.outcome?.toString(), store.router?.toString(), store.appKey?.toString())
            Run(name, router, store, input, blob, held, saved, shown, logs)
        }
    }

    private fun scenarios(): List<Run> {
        val ed = KeyFixtures.jsch(KeyPair.ED25519)
        val edBlob = KeyFixtures.blob(ed)
        val rsa = KeyFixtures.jsch(KeyPair.RSA, 2048)
        val rsaBlob = KeyFixtures.blob(rsa)
        val ec = KeyFixtures.jsch(KeyPair.ECDSA, 384)
        val jdk = KeyFixtures.ed25519()
        val jdkBlob = KeyFixtures.blob(jdk)
        val appLine = line(KeyFixtures.blob(app), "ssh-ed25519", "wrtpulse")
        return listOf(
            run("openssh, already on the router", KeyFixtures.openssh(ed, CANARY), "ssh-ed25519", edBlob,
                FakeKeyRouter(appLine, line(edBlob, "ssh-ed25519", "laptop")), takeOldOff = true),
            run("openssh, added then the app's key off", KeyFixtures.openssh(ed, CANARY), "ssh-ed25519", edBlob,
                FakeKeyRouter(appLine), wrongFirst = true),
            run("pem dek-info, proof refused", KeyFixtures.pem(rsa, CANARY), "ssh-rsa", rsaBlob,
                FakeKeyRouter(appLine), refuseProof = true),
            run("openssh rsa, not kept on the phone", KeyFixtures.openssh(rsa, CANARY), "ssh-rsa", rsaBlob,
                FakeKeyRouter(appLine), saveWorks = false),
            run("pkcs#8 pbes2, wrong then right", KeyFixtures.pkcs8Encrypted(jdk, CANARY), "ssh-ed25519", jdkBlob,
                FakeKeyRouter(appLine), wrongFirst = true),
            run("ppk v3, blank root", KeyFixtures.ppk(jdk, 3, CANARY, "ppk"), "ssh-ed25519", jdkBlob,
                FakeKeyRouter(appLine, rootBlank = true), wrongFirst = true),
            run("ppk v2, already on the router", KeyFixtures.ppk(jdk, 2, CANARY, "ppk"), "ssh-ed25519", jdkBlob,
                FakeKeyRouter(appLine, line(jdkBlob, "ssh-ed25519", "desk"))),
            run("openssh ecdsa p-384, dropbear lacks it", KeyFixtures.openssh(ec, CANARY), "ecdsa-sha2-nistp384",
                KeyFixtures.blob(ec), FakeKeyRouter(appLine, help = KeyFixtures.HELP_DEFAULT), wrongFirst = true),
        )
    }

    /**
     * The private material, as text that could turn up somewhere: each base64 line of the file
     * as given, of the key as the store held it once unlocked, and of the key as saved. A line
     * that is part of the public half's own base64 is public, and the router is meant to hear that.
     */
    private fun secretsOf(r: Run): List<String> {
        fun body(bytes: ByteArray) = String(bytes).lines().map { it.trim() }
            .filter { it.length >= 20 && it.all { c -> c.isLetterOrDigit() || c in "+/=" } }
            .filterNot { r.blob.contains(it) }
        return listOf(CANARY) + body(r.input) + (r.unlocked?.let { body(it) } ?: emptyList()) +
            r.saved.flatMap { body(it) }
    }

    /**
     * The store's unlocked key, read reflectively in the test alone: the decrypted key is
     * rewritten with fresh random check bytes each time, so only the store's own copy shows
     * what a leak of it would look like.
     */
    private fun heldKey(store: KeyImportStore): ByteArray? =
        KeyImportStore::class.java.getDeclaredField("pem").apply { isAccessible = true }.get(store)
            .let { (it as ByteArray?)?.copyOf() }

    private val scenarios by lazy { scenarios() }

    @Test
    fun `every scenario had secrets to look for`() {
        for (r in scenarios) {
            assertTrue("$r", secretsOf(r).size >= 2)
            // Every key here unlocks, so the decrypted key's own lines are among them.
            assertTrue("$r", r.unlocked != null && String(r.unlocked).startsWith("-----BEGIN OPENSSH PRIVATE KEY-----"))
        }
        assertTrue(scenarios.any { it.saved.isNotEmpty() })
    }

    @Test
    fun `no command line the router runs carries the key or its passphrase`() {
        for (r in scenarios) {
            for (command in r.router.execs) {
                for (secret in secretsOf(r)) assertFalse("$r: a command carried it: $command", command.contains(secret))
                for (frame in listOf("PRIVATE KEY", "PuTTY-User-Key", "Private-Lines", "DEK-Info")) {
                    assertFalse("$r: $command", command.contains(frame))
                }
            }
        }
    }

    @Test
    fun `nothing goes to a shell or a stdin`() {
        for (r in scenarios) {
            assertTrue("$r", r.router.inputs.isEmpty())
            assertEquals("$r", 0, r.router.shells)
        }
    }

    /** The proof login is the one place the private key travels, and the passphrase never does. */
    @Test
    fun `logins carry the key only as the proof's key, and never the passphrase`() {
        for (r in scenarios) {
            for ((t, auth) in r.router.logins) {
                assertEquals("$r", target, t)
                assertFalse("$r", t.toString().contains(CANARY))
                when (auth) {
                    is SshAuth.PrivateKey -> {
                        assertNull("$r: a passphrase went with a login", auth.passphrase)
                        assertFalse("$r", String(auth.pem).contains(CANARY))
                    }
                    is SshAuth.Password -> assertFalse("$r", String(auth.password).contains(CANARY))
                }
            }
        }
    }

    @Test
    fun `nothing the screen can show, or a report can quote, carries them`() {
        for (r in scenarios) {
            assertTrue("$r", r.shown.isNotEmpty())
            for (text in r.shown) {
                for (secret in secretsOf(r)) assertFalse("$r: shown text carried it: $text", text.contains(secret))
            }
        }
    }

    @Test
    fun `JSch's log, at every level, carries neither`() {
        for (r in scenarios) {
            for (log in r.logs) {
                for (secret in secretsOf(r)) assertFalse("$r: a log line carried it: $log", log.contains(secret))
            }
        }
    }

    @Test
    fun `no copy of the key is held once the card is closed`() {
        for (r in scenarios) {
            r.store.forget()
            assertFalse("$r", r.store.holdingKey)
        }
    }

    @Test
    fun `what the phone keeps is the unencrypted key, never the passphrase`() {
        for (r in scenarios) {
            for (pem in r.saved) {
                assertTrue("$r", String(pem).startsWith("-----BEGIN OPENSSH PRIVATE KEY-----"))
                assertFalse("$r", String(pem).contains(CANARY))
                assertFalse("$r", KeyPair.load(JSch(), pem.copyOf(), null).isEncrypted)
            }
        }
    }

    @Test
    fun `an unlock's result never quotes the passphrase or the key`() {
        // The unlock path is the only one that sees the passphrase; a reason it gives is a fixed sentence.
        val input = KeyFixtures.openssh(KeyFixtures.jsch(KeyPair.ED25519), CANARY)
        val wrong = KeyImport.unlock(input, "$CANARY!".toCharArray())
        assertFalse(wrong.toString().contains(CANARY))
        val done = KeyImport.unlock(input, CANARY.toCharArray())
        assertFalse(done.toString().contains(CANARY))
        assertFalse(done.toString().contains("PRIVATE KEY"))
    }

    private fun <T> jschLogs(block: (List<String>) -> T): T {
        val lines = java.util.Collections.synchronizedList(mutableListOf<String>())
        val before = JSch.getLogger()
        JSch.setLogger(object : Logger {
            override fun isEnabled(level: Int) = true
            override fun log(level: Int, message: String?) {
                lines += message.orEmpty()
            }
        })
        return try {
            block(lines)
        } finally {
            JSch.setLogger(before)
        }
    }
}
