package com.vivekkaushik.wrtpulse.ops

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.vivekkaushik.wrtpulse.ops.KeyFixtures.Fixture
import com.vivekkaushik.wrtpulse.ops.KeyFixtures.PASS
import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.KeyPairGenerator
import java.util.Base64

/**
 * Every key format JSch reads, made fresh each run, through [KeyImport.read] and
 * [KeyImport.unlock]: the public half each reads as, the passphrase it needs, and the
 * unencrypted OpenSSH key it comes out as.
 */
class KeyImportFormatsTest {

    private companion object {
        val ed = KeyFixtures.jsch(KeyPair.ED25519)
        val ec256 = KeyFixtures.jsch(KeyPair.ECDSA, 256)
        val ec384 = KeyFixtures.jsch(KeyPair.ECDSA, 384)
        val ec521 = KeyFixtures.jsch(KeyPair.ECDSA, 521)
        val rsa = KeyFixtures.jsch(KeyPair.RSA, 2048)
        val jdkRsa = KeyFixtures.rsa()
        val jdkEd = KeyFixtures.ed25519()
        val bcEc = KeyFixtures.ec256()

        val all: List<Fixture> by lazy {
            fun j(name: String, kp: KeyPair, bytes: ByteArray, enc: Boolean) =
                Fixture(name, bytes, enc, kp.keyTypeString, KeyFixtures.blob(kp))
            fun d(name: String, kp: java.security.KeyPair, bytes: ByteArray, enc: Boolean) =
                Fixture(name, bytes, enc, KeyFixtures.type(kp), KeyFixtures.blob(kp))
            listOf(
                j("openssh ed25519", ed, KeyFixtures.openssh(ed, null), false),
                j("openssh ed25519, bcrypt", ed, KeyFixtures.openssh(ed, PASS), true),
                j("openssh ecdsa p-256", ec256, KeyFixtures.openssh(ec256, null), false),
                j("openssh ecdsa p-384, bcrypt", ec384, KeyFixtures.openssh(ec384, PASS), true),
                j("openssh ecdsa p-521, bcrypt", ec521, KeyFixtures.openssh(ec521, PASS), true),
                j("openssh rsa", rsa, KeyFixtures.openssh(rsa, null), false),
                j("openssh rsa, bcrypt", rsa, KeyFixtures.openssh(rsa, PASS), true),
                j("pem pkcs#1 rsa", rsa, KeyFixtures.pem(rsa, null), false),
                j("pem pkcs#1 rsa, dek-info", rsa, KeyFixtures.pem(rsa, PASS), true),
                j("pem sec1 ecdsa", ec256, KeyFixtures.pem(ec256, null), false),
                j("pem sec1 ecdsa, dek-info", ec256, KeyFixtures.pem(ec256, PASS), true),
                d("pkcs#8 rsa", jdkRsa, KeyFixtures.pkcs8(jdkRsa), false),
                d("pkcs#8 ed25519", jdkEd, KeyFixtures.pkcs8(jdkEd), false),
                d("pkcs#8 ecdsa", bcEc, KeyFixtures.pkcs8(bcEc), false),
                d("pkcs#8 rsa, pbes2", jdkRsa, KeyFixtures.pkcs8Encrypted(jdkRsa, PASS), true),
                d("pkcs#8 ed25519, pbes2", jdkEd, KeyFixtures.pkcs8Encrypted(jdkEd, PASS), true),
                d("pkcs#8 ecdsa, pbes2", bcEc, KeyFixtures.pkcs8Encrypted(bcEc, PASS), true),
                d("ppk v2 ed25519", jdkEd, KeyFixtures.ppk(jdkEd, 2, null, "ppk2"), false),
                d("ppk v2 rsa, aes", jdkRsa, KeyFixtures.ppk(jdkRsa, 2, PASS, "ppk2"), true),
                d("ppk v2 ecdsa, aes", bcEc, KeyFixtures.ppk(bcEc, 2, PASS, "ppk2"), true),
                d("ppk v3 rsa", jdkRsa, KeyFixtures.ppk(jdkRsa, 3, null, "ppk3"), false),
                d("ppk v3 ed25519, argon2", jdkEd, KeyFixtures.ppk(jdkEd, 3, PASS, "ppk3"), true),
                d("ppk v3 ecdsa, argon2", bcEc, KeyFixtures.ppk(bcEc, 3, PASS, "ppk3"), true),
            )
        }
    }

    @Test
    fun `every format reads, and says whether it needs a passphrase`() {
        for (f in all) {
            val read = KeyImport.read(f.bytes)
            assertTrue("$f: $read", read is KeyImport.Read.Key)
            assertEquals("$f", f.encrypted, (read as KeyImport.Read.Key).encrypted)
            assertEquals("$f", f.bytes.size, read.size)
        }
    }

    @Test
    fun `every format unlocks to an unencrypted OpenSSH key with the same public half`() {
        for (f in all) {
            val result = KeyImport.unlock(f.bytes, if (f.encrypted) PASS.toCharArray() else null)
            assertTrue("$f: $result", result is KeyImport.Unlock.Done)
            val done = result as KeyImport.Unlock.Done
            assertEquals("$f", f.type, done.public.type)
            assertEquals("$f", f.blob, done.public.blob)
            assertTrue("$f", String(done.pem).startsWith("-----BEGIN OPENSSH PRIVATE KEY-----"))
            // What the app keeps opens with no passphrase, as its own generated key does, and signs.
            val back = KeyPair.load(JSch(), done.pem.copyOf(), null)
            assertFalse("$f", back.isEncrypted)
            assertEquals("$f", f.blob, Base64.getEncoder().encodeToString(back.publicKeyBlob))
            assertNotNull("$f", back.getSignature("x".toByteArray()))
        }
    }

    /** What the well can show before the passphrase: OpenSSH and PuTTY keep the public half in clear. */
    @Test
    fun `the public half shows before unlocking where the format keeps it in clear`() {
        for (f in all) {
            val read = KeyImport.read(f.bytes) as KeyImport.Read.Key
            val inClear = !f.encrypted || read.format == KeyImport.Format.OPENSSH || read.format == KeyImport.Format.PUTTY
            if (inClear) assertEquals("$f", f.blob, read.public?.blob) else assertNull("$f", read.public)
        }
    }

    @Test
    fun `the formats are named for what they are`() {
        val formats = all.associate { it.name to (KeyImport.read(it.bytes) as KeyImport.Read.Key).format }
        assertEquals(KeyImport.Format.OPENSSH, formats["openssh ed25519"])
        assertEquals(KeyImport.Format.PEM, formats["pem pkcs#1 rsa, dek-info"])
        assertEquals(KeyImport.Format.PKCS8, formats["pkcs#8 ed25519, pbes2"])
        assertEquals(KeyImport.Format.PUTTY, formats["ppk v3 ed25519, argon2"])
    }

    @Test
    fun `a wrong passphrase is a sentence, never an exception, for every encrypted format`() {
        for (f in all.filter { it.encrypted }) {
            repeat(3) { i ->
                val result = KeyImport.unlock(f.bytes, "wrong-$i".toCharArray())
                assertTrue("$f: $result", result is KeyImport.Unlock.Failed)
                assertTrue("$f", (result as KeyImport.Unlock.Failed).reason.en().startsWith("That passphrase didn't unlock it."))
            }
        }
    }

    @Test
    fun `an encrypted key asks for its passphrase rather than failing on none`() {
        for (f in all.filter { it.encrypted }) {
            for (none in listOf(null, CharArray(0))) {
                val result = KeyImport.unlock(f.bytes, none) as KeyImport.Unlock.Failed
                assertEquals("$f", "It is encrypted. Type its passphrase.", result.reason.en())
            }
        }
    }

    @Test
    fun `a key with no passphrase ignores one typed anyway`() {
        val f = all.first { it.name == "openssh ed25519" }
        assertTrue(KeyImport.unlock(f.bytes, "anything".toCharArray()) is KeyImport.Unlock.Done)
    }

    @Test
    fun `the comment travels with the key, cleaned for the shell`() {
        val kp = KeyFixtures.jsch(KeyPair.ED25519).apply { publicKeyComment = "me@laptop';reboot" }
        val done = KeyImport.unlock(KeyFixtures.openssh(kp, null), null) as KeyImport.Unlock.Done
        assertEquals("me@laptopreboot", done.public.comment)
    }

    @Test
    fun `RSA reports its bits and Ed25519 reads as 256`() {
        val done = KeyImport.unlock(KeyFixtures.openssh(rsa, PASS), PASS.toCharArray()) as KeyImport.Unlock.Done
        assertEquals(2048, done.bits)
        assertEquals(256, (KeyImport.unlock(KeyFixtures.openssh(ed, null), null) as KeyImport.Unlock.Done).bits)
    }
}

/** What the app turns away, and the reason it gives. */
class KeyImportRefusalTest {

    private fun reason(bytes: ByteArray): String = (KeyImport.read(bytes) as KeyImport.Read.Unreadable).reason.en()

    @Test
    fun `a public key is named as the wrong half`() {
        val ed = KeyFixtures.jsch(KeyPair.ED25519)
        val line = "ssh-ed25519 ${KeyFixtures.blob(ed)} me@laptop\n"
        assertTrue(reason(line.toByteArray()).startsWith("That is a public key"))
        assertTrue(reason("-----BEGIN PUBLIC KEY-----\nAAAA\n-----END PUBLIC KEY-----\n".toByteArray()).startsWith("That is a public key"))
    }

    @Test
    fun `nothing, junk and something huge are each named`() {
        assertEquals("There is nothing in it.", reason("  \n\t\n".toByteArray()))
        assertTrue(reason("hello world\n".toByteArray()).startsWith("That isn't a private key WrtPulse can read."))
        assertTrue(reason(ByteArray(KeyImport.MAX_BYTES + 1) { 'A'.code.toByte() }).contains("isn't one"))
    }

    @Test
    fun `a paste that lost its line breaks is told to choose the file`() {
        val text = String(KeyFixtures.openssh(KeyFixtures.jsch(KeyPair.ED25519), null)).replace("\n", " ")
        assertTrue(reason(text.toByteArray()).contains("line breaks were lost"))
    }

    @Test
    fun `a damaged key file is refused with its format named`() {
        val text = String(KeyFixtures.openssh(KeyFixtures.jsch(KeyPair.ED25519), null)).lines()
        val damaged = (listOf(text.first(), "AAAA" + text[1].drop(4).reversed()) + text.drop(2)).joinToString("\n")
        assertTrue(reason(damaged.toByteArray()).startsWith("WrtPulse can't read this OpenSSH key."))
    }

    /** JSch reads DSA and Ed448 files, but signs in with neither, and dropbear takes neither. */
    @Test
    fun `DSA and Ed448 read, then are refused by name`() {
        val dsa = KeyPairGenerator.getInstance("DSA").apply { initialize(1024) }.generateKeyPair()
        val ed448 = KeyPairGenerator.getInstance("Ed448").generateKeyPair()
        for ((jdk, word) in listOf(dsa to "DSA", ed448 to "Ed448")) {
            val bytes = KeyFixtures.pkcs8(jdk)
            assertTrue(KeyImport.read(bytes) is KeyImport.Read.Key)
            val failed = KeyImport.unlock(bytes, null) as KeyImport.Unlock.Failed
            assertTrue(failed.reason.en(), failed.reason.en().contains(word))
        }
        assertNotNull(KeyImport.appRefuses("ssh-dss"))
        assertNotNull(KeyImport.appRefuses("ssh-ed448"))
        for (type in KeyImport.SIGNS_IN_WITH) assertNull(type, KeyImport.appRefuses(type))
    }

    @Test
    fun `an encrypted PKCS#8 key that won't open says the cipher may be the reason`() {
        val bytes = KeyFixtures.pkcs8Encrypted(KeyFixtures.rsa(), PASS)
        val failed = KeyImport.unlock(bytes, "wrong".toCharArray()) as KeyImport.Unlock.Failed
        assertTrue(failed.reason.en().contains("older PKCS#8 cipher"))
        assertTrue(failed.reason.en().contains("ssh-keygen -p"))
    }
}

/** A paste from a note or a mail arrives padded and indented often enough to matter. */
class KeyImportPasteTest {

    private val key = KeyFixtures.jsch(KeyPair.ED25519)
    private val text = String(KeyFixtures.openssh(key, null))
    private val blob = KeyFixtures.blob(key)

    private fun opens(variant: String) {
        val done = KeyImport.unlock(variant.toByteArray(), null)
        assertTrue(variant.take(40), done is KeyImport.Unlock.Done)
        assertEquals(blob, (done as KeyImport.Unlock.Done).public.blob)
    }

    @Test fun `windows line ends`() = opens(text.replace("\n", "\r\n"))
    @Test fun `blank lines around it`() = opens("  \n\n$text\n\n  ")
    @Test fun `every line indented`() = opens(text.lines().joinToString("\n") { "\t  $it" })
    @Test fun `no newline at the end`() = opens(text.trimEnd())

    @Test
    fun `an encrypted PEM keeps the blank line after its headers`() {
        val rsa = KeyFixtures.jsch(KeyPair.RSA, 2048)
        val pem = String(KeyFixtures.pem(rsa, PASS)).lines().joinToString("\n") { "  $it  " }
        val done = KeyImport.unlock(pem.toByteArray(), PASS.toCharArray())
        assertTrue(done.toString(), done is KeyImport.Unlock.Done)
    }

    @Test
    fun `normalising leaves the caller's bytes as they were`() {
        val input = "  \r\n$text".toByteArray()
        val copy = input.copyOf()
        KeyImport.read(input)
        KeyImport.unlock(input, null)
        assertTrue(input.contentEquals(copy))
    }
}

/** `dropbearkey -h`, as OpenWrt builds print it. */
class DropbearTypesTest {

    @Test
    fun `a full build takes every type and every curve`() {
        val t = KeyImport.dropbearTypes(KeyFixtures.HELP_FULL)!!
        assertEquals(setOf("rsa", "ecdsa", "ed25519"), t.types)
        assertEquals(setOf(256, 384, 521), t.ecdsaBits)
        for (type in KeyImport.SIGNS_IN_WITH) assertTrue(type, t.takes(type))
    }

    /** OpenWrt builds ECDSA with P-256 alone unless told otherwise. */
    @Test
    fun `the default build takes P-256 but not P-384 or P-521`() {
        val t = KeyImport.dropbearTypes(KeyFixtures.HELP_DEFAULT)!!
        assertTrue(t.takes("ecdsa-sha2-nistp256"))
        assertFalse(t.takes("ecdsa-sha2-nistp384"))
        assertFalse(t.takes("ecdsa-sha2-nistp521"))
        assertTrue(t.takes("ssh-ed25519"))
        val why = KeyImport.routerRefuses("ecdsa-sha2-nistp384", t)!!.en()
        assertEquals("dropbear on this router can't use ECDSA P-384 keys. It takes ecdsa P-256, ed25519, rsa.", why)
    }

    @Test
    fun `a small-flash build takes RSA alone`() {
        val t = KeyImport.dropbearTypes(KeyFixtures.HELP_RSA_ONLY)!!
        assertEquals(setOf("rsa"), t.types)
        assertFalse(t.takes("ssh-ed25519"))
        assertTrue(t.takes("ssh-rsa"))
        assertEquals("dropbear on this router can't use Ed25519 keys. It takes rsa.", KeyImport.routerRefuses("ssh-ed25519", t)?.en())
    }

    @Test
    fun `DSA is never taken, even by a build that lists it`() {
        val t = KeyImport.dropbearTypes(KeyFixtures.help(listOf("rsa", "dss"), null))!!
        assertFalse(t.takes("ssh-dss"))
    }

    /** No dropbearkey, or a server that isn't dropbear: the fresh login decides instead. */
    @Test
    fun `help that can't be read refuses nothing`() {
        assertNull(KeyImport.dropbearTypes("sh: dropbearkey: not found"))
        assertNull(KeyImport.dropbearTypes(""))
        assertNull(KeyImport.routerRefuses("ssh-ed25519", null))
    }
}

/** What a switch will do, decided from the router's word and the key the app signs in with. */
class KeyImportPlanTest {

    private val app = AuthorizedKey("ssh-ed25519", "AAAAC3NzaC1lZDI1NTE5AAAAIJ8Yr7bT0kQe3Yv1KcXKxJ0mQqL5nR9wZ2aB4cD6eF7g", "wrtpulse")
    private val mine = AuthorizedKey("ssh-ed25519", "AAAAC3NzaC1lZDI1NTE5AAAAIHqW2xY4zL8mN0pQ6rS7tU9vW1xY3zA5bC7dE9fG1hI2", "laptop")
    private val other = AuthorizedKey("ssh-rsa", "AAAAB3NzaC1yc2EAAAADAQABAAABAQDx7y8z9a0b1c2d3e4f5g6h7i8j9k0l1m2n3o4p", "desk")

    private fun router(
        vararg lines: String,
        auth: String = "",
        help: String = KeyFixtures.HELP_DEFAULT,
        rootBlank: Boolean? = false,
    ): KeyImport.RouterKeys {
        val file = lines.joinToString("\n")
        return KeyImport.RouterKeys(Parsers.authorizedKeys(file), file, KeyImport.passwordsAccepted(auth), KeyImport.dropbearTypes(help), rootBlank)
    }

    private fun line(k: AuthorizedKey) = "${k.type} ${k.blob} ${k.comment}"
    private fun generated(k: AuthorizedKey) = KeyImport.AppKey(k.type, k.blob, generated = true)
    private fun imported(k: AuthorizedKey) = KeyImport.AppKey(k.type, k.blob, generated = false)

    /** The reporter's case: the key is authorized already, so nothing is written. */
    @Test
    fun `a key already on the router writes nothing, and the app's own key stays`() {
        val plan = KeyImport.plan(mine, router(line(app), line(mine)), generated(app))
        assertNull(plan.blocked)
        assertEquals("laptop", plan.onRouter?.comment)
        assertNull(plan.add)
        assertNull(plan.removeOld)
        assertTrue(plan.writesNothing)
        assertEquals(app.blob, plan.keepOld?.blob)
        assertTrue(plan.keepOldGenerated)
    }

    @Test
    fun `a new key is added first, and the app's generated key comes off after`() {
        val plan = KeyImport.plan(mine, router(line(app)), generated(app))
        assertNull(plan.blocked)
        assertEquals(Commands.authorizeKey(mine.type, mine.blob, mine.comment), plan.add)
        assertEquals(app.blob, plan.removeOld?.blob)
        assertNull(plan.keepOld)
    }

    /** A second import must not take the first one off: it may be how a laptop gets in. */
    @Test
    fun `a key the user brought earlier is never planned for removal`() {
        val plan = KeyImport.plan(other, router(line(mine)), imported(mine))
        assertNotNull(plan.add)
        assertNull(plan.removeOld)
        assertEquals(mine.blob, plan.keepOld?.blob)
        assertFalse(plan.keepOldGenerated)
    }

    @Test
    fun `a password router just gains the key`() {
        val plan = KeyImport.plan(mine, router(), current = null)
        assertNull(plan.blocked)
        assertNotNull(plan.add)
        assertNull(plan.removeOld)
        assertNull(plan.keepOld)
    }

    @Test
    fun `a generated key that isn't on the router is nothing to remove`() {
        val plan = KeyImport.plan(mine, router(line(other)), generated(app))
        assertNull(plan.removeOld)
        assertNull(plan.keepOld)
    }

    @Test
    fun `the key the app already signs in with is refused`() {
        assertEquals(
            "WrtPulse already signs in to this router with this key.",
            KeyImport.plan(app, router(line(app)), generated(app)).blocked?.en(),
        )
    }

    /** OpenWrt's dropbear lets root in with no password at all when it has none: a login proves nothing. */
    @Test
    fun `a blank root password blocks the switch while passwords are accepted`() {
        val blocked = KeyImport.plan(mine, router(line(app), line(mine), rootBlank = true), generated(app)).blocked?.en()
        assertTrue(blocked, blocked!!.startsWith("root has no password"))
        // PasswordAuth or RootPasswordAuth off: dropbear refuses that, and the login proves the key again.
        for (auth in listOf("dropbear.@dropbear[0].PasswordAuth='off'", "dropbear.@dropbear[0].RootPasswordAuth='off'")) {
            assertNull(auth, KeyImport.plan(mine, router(line(mine), auth = auth, rootBlank = true), generated(app)).blocked)
        }
        // A root password that couldn't be read does not block: OpenWrt always has /etc/shadow.
        assertNull(KeyImport.plan(mine, router(line(mine), rootBlank = null), generated(app)).blocked)
    }

    /**
     * OpenWrt runs a dropbear per `config dropbear` section, each with its own -s and -g, and the
     * fresh login reaches whichever listens where the app connects: here, maybe the second.
     */
    @Test
    fun `a blank root password blocks while any dropbear instance accepts passwords`() {
        val two = listOf(
            "dropbear.main=dropbear", "dropbear.main.PasswordAuth='off'", "dropbear.main.Port='22'",
            "dropbear.@dropbear[1]=dropbear", "dropbear.@dropbear[1].Port='2222'",
        ).joinToString("\n")
        val blocked = KeyImport.plan(mine, router(line(mine), auth = two, rootBlank = true), generated(app)).blocked?.en()
        assertTrue(blocked, blocked!!.startsWith("root has no password"))
        // Every instance refusing root's password, each its own way: the login proves the key again.
        val neither = "$two\ndropbear.@dropbear[1].RootPasswordAuth='0'"
        assertNull(KeyImport.plan(mine, router(line(mine), auth = neither, rootBlank = true), generated(app)).blocked)
    }

    @Test
    fun `a type the router's dropbear lacks is refused before anything runs`() {
        val ecdsa384 = AuthorizedKey("ecdsa-sha2-nistp384", "AAAAE2VjZHNhLXNoYTItbmlzdHAzODQAAAAIbmlzdHAzODQ", "")
        assertTrue(KeyImport.plan(ecdsa384, router(), generated(app)).blocked!!.en().contains("can't use ECDSA P-384"))
        assertTrue(KeyImport.plan(mine, router(help = KeyFixtures.HELP_RSA_ONLY), generated(app)).blocked!!.en().contains("Ed25519"))
        // Unknown support blocks nothing: the fresh login is the test.
        assertNull(KeyImport.plan(ecdsa384, router(help = "sh: dropbearkey: not found"), generated(app)).blocked)
    }

    /** from= or command= would change what the app can run; a second plain line would bypass them. */
    @Test
    fun `a key behind options is neither used nor added again`() {
        val r = router(line(app), "from=\"10.0.0.0/8\",no-pty ${line(mine)}")
        assertTrue(r.keys.none { it.blob == mine.blob })
        assertTrue(r.mentions(mine))
        assertTrue(KeyImport.plan(mine, r, generated(app)).blocked!!.en().contains("options"))
    }

    /** dropbear takes the first line that matches, options and all: a plain line elsewhere doesn't help. */
    @Test
    fun `a key behind options is refused even with a plain line for it too`() {
        for (lines in listOf(
            listOf("command=\"/usr/bin/backup.sh\" ${line(mine)}", line(mine)),
            listOf(line(mine), "from=\"10.0.0.0/8\" ${line(mine)}"),
        )) {
            val r = router(line(app), *lines.toTypedArray())
            assertNotNull(r.keys.firstOrNull { it.blob == mine.blob })
            val blocked = KeyImport.plan(mine, r, generated(app)).blocked?.en()
            assertTrue("$lines: $blocked", blocked?.contains("options") == true)
        }
    }

    /** dropbear skips a `#` line, as the keys list does: a switched-off copy is no copy at all. */
    @Test
    fun `a commented-out copy of the key neither blocks it nor counts as there`() {
        for (comment in listOf("#${line(mine)}", "# ${line(mine)}", "  #command=\"/bin/true\" ${line(mine)}")) {
            val r = router(line(app), comment)
            assertFalse(comment, r.mentions(mine))
            val plan = KeyImport.plan(mine, r, generated(app))
            assertNull(comment, plan.blocked)
            assertEquals(comment, Commands.authorizeKey(mine.type, mine.blob, mine.comment), plan.add)
            assertEquals(comment, app.blob, plan.removeOld?.blob)
        }
    }

    /**
     * dropbear reads a key's plain line only from its first byte: the type, one space, the blob.
     * A copy indented, or with a tab or a second space after the type, it never matches, so that
     * copy doesn't make the key "already on this router": a line dropbear reads is added. Options
     * lines, indented or not, still stop it.
     */
    @Test
    fun `only a line dropbear reads counts as the key being there`() {
        for ((shape, reads) in KeyFixtures.lineShapes(mine.type, mine.blob)) {
            val r = router(line(app), shape)
            assertEquals(shape, reads == KeyFixtures.Reads.PLAIN, r.plainLine(mine) != null)
            assertEquals(shape, reads != KeyFixtures.Reads.NOT, r.mentions(mine))
            assertEquals(shape, reads == KeyFixtures.Reads.OPTIONS, r.behindOptions(mine))
            val plan = KeyImport.plan(mine, r, generated(app))
            when (reads) {
                KeyFixtures.Reads.PLAIN -> {
                    assertNull(shape, plan.blocked)
                    assertEquals(shape, mine.blob, plan.onRouter?.blob)
                    assertTrue(shape, plan.writesNothing)
                }
                KeyFixtures.Reads.OPTIONS -> assertTrue("[$shape] ${plan.blocked}", plan.blocked?.en()?.contains("options") == true)
                KeyFixtures.Reads.NOT -> {
                    assertNull(shape, plan.blocked)
                    assertNull(shape, plan.onRouter)
                    assertEquals(shape, Commands.authorizeKey(mine.type, mine.blob, mine.comment), plan.add)
                    assertEquals(shape, app.blob, plan.removeOld?.blob)
                }
            }
        }
    }

    /** The well names the key by the line dropbear reads, not by a copy above it that it skips. */
    @Test
    fun `the key is named by the line dropbear reads`() {
        val r = router(line(app), "\t${mine.type} ${mine.blob} old-desk", line(mine))
        assertEquals("laptop", KeyImport.plan(mine, r, generated(app)).onRouter?.comment)
    }

    @Test
    fun `a blob is matched as a whole field, never as part of another`() {
        val r = router("ssh-ed25519 ${mine.blob}xyz other")
        assertFalse(r.mentions(mine))
    }

    @Test
    fun `the router's read is parsed into its sections`() {
        val text = listOf(
            "${Commands.SECTION} keys", line(app), "${Commands.SECTION} perms", "-rw------- 1 root root",
            "${Commands.SECTION} dropbear", "dropbear.@dropbear[0].PasswordAuth='off'",
            "${Commands.SECTION} types", KeyFixtures.HELP_DEFAULT, "${Commands.SECTION} rootpw", "0",
        ).joinToString("\n")
        val r = KeyImport.routerKeys(Parsers.sections(text))
        assertEquals(listOf(app.blob), r.keys.map { it.blob })
        assertFalse(r.passwordsAccepted)
        assertEquals(setOf(256), r.types?.ecdsaBits)
        assertEquals(false, r.rootBlank)
        assertEquals(true, KeyImport.routerKeys(mapOf("keys" to "", "rootpw" to "1")).rootBlank)
        assertNull(KeyImport.routerKeys(mapOf("keys" to "", "rootpw" to "")).rootBlank)
    }
}

class KeyImportCommandTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val blob = "AAAAC3NzaC1lZDI1NTE5AAAAIHqW2xY4zL8mN0pQ6rS7tU9vW1xY3zA5bC7dE9fG1hI2"

    /** A key that was on the router first, as a hand-written file may end: no newline after it. */
    private val laptop = "ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAABAQDx7y8z9a0b1c2d3e4f5g6h7i8j9k0l1m2n3o4p user@laptop"

    /**
     * Matched on the blob, as a whole field of a line dropbear may read: the same key under
     * another label is the same key.
     */
    @Test
    fun `adding matches the blob, quotes the line and keeps the file root's alone`() {
        val cmd = Commands.authorizeKey("ssh-ed25519", blob, "me@laptop")!!
        assertEquals(
            "mkdir -p /etc/dropbear && touch /etc/dropbear/authorized_keys && " +
                "(awk -v t='ssh-ed25519' -v b='$blob' " +
                "'\$1 ~ /^#/ || (\$1 == t && \$2 == b && \$0 != (t \" \" b) && index(\$0, t \" \" b \" \") != 1) { next } " +
                "{ for (i = 1; i <= NF; i++) if (\$i == b) seen = 1 } END { exit !seen }' " +
                "/etc/dropbear/authorized_keys || " +
                "{ [ -n \"\$(tail -c 1 /etc/dropbear/authorized_keys)\" ] && echo >> /etc/dropbear/authorized_keys; " +
                "echo 'ssh-ed25519 $blob me@laptop' >> /etc/dropbear/authorized_keys; }) && " +
                "chmod 600 /etc/dropbear/authorized_keys",
            cmd,
        )
    }

    /** The take-back matches the line the add wrote, whole: never a line that only shares its blob. */
    @Test
    fun `taking a key back matches the whole line the add wrote, quoted`() {
        assertEquals(
            "[ -f /etc/dropbear/authorized_keys ] || { echo missing; exit 1; }; " +
                "grep -vxF 'ssh-ed25519 $blob me@laptop' /etc/dropbear/authorized_keys > /etc/dropbear/authorized_keys.tmp; " +
                "rc=\$?; if [ \$rc -le 1 ]; then mv /etc/dropbear/authorized_keys.tmp /etc/dropbear/authorized_keys && " +
                "chmod 600 /etc/dropbear/authorized_keys && echo removed; " +
                "else rm -f /etc/dropbear/authorized_keys.tmp; echo \"grep failed: \$rc\"; exit 1; fi",
            Commands.takeBackKey("ssh-ed25519", blob, "me@laptop"),
        )
        assertTrue(Commands.takeBackKey("ssh-ed25519", blob, "me';reboot")!!.contains("grep -vxF 'ssh-ed25519 $blob mereboot' "))
        assertTrue(Commands.takeBackKey("ssh-ed25519", blob, "")!!.contains("grep -vxF 'ssh-ed25519 $blob' "))
        assertNull(Commands.takeBackKey("ssh-dss", blob, ""))
        assertNull(Commands.takeBackKey("ssh-ed25519", "AAAA';reboot;'", ""))
        assertNull(Commands.takeBackKey("ssh-ed25519", "$blob\nssh-rsa AAAA", ""))
    }

    @Test
    fun `taking a key back leaves every line but the one the add wrote`() {
        val mine = "ssh-ed25519 $blob me@desk"
        val back = Commands.takeBackKey("ssh-ed25519", blob, "me@desk")!!
        // Each of these carries the blob, and none is the line the add wrote.
        val kept = listOf("$laptop$mine", "#$mine", "command=\"/bin/true\" $mine", "ssh-ed25519 $blob", laptop)
        for (busybox in listOf(false, true)) {
            val sh = KeysShell(tmp.newFolder(), busybox)
            sh.file.writeText((kept + mine).joinToString("\n", postfix = "\n"))
            val ran = sh.run(back)
            assertEquals("busybox=$busybox: ${ran.stderr}", 0, ran.exitCode)
            assertEquals("busybox=$busybox", "removed", ran.stdout.trim())
            assertEquals("busybox=$busybox", kept.joinToString("\n", postfix = "\n"), sh.file.readText())
            // grep prints nothing when the line was the file's only one, and exits 1: still taken out.
            sh.file.writeText("$mine\n")
            assertEquals("busybox=$busybox", 0, sh.run(back).exitCode)
            assertEquals("busybox=$busybox", "", sh.file.readText())
        }
    }

    /**
     * A file edited by hand may end without a newline. The key must not join that last line:
     * the add would then look failed, and taking it back would take the key that was on the
     * line too.
     */
    @Test
    fun `the add puts the key on a line of its own, whatever the file ends with`() {
        val add = Commands.authorizeKey("ssh-ed25519", blob, "me@desk")!!
        val mine = "ssh-ed25519 $blob me@desk"
        for (busybox in listOf(false, true)) {
            val sh = KeysShell(tmp.newFolder(), busybox)
            for ((before, after) in listOf(
                laptop to "$laptop\n$mine\n",
                "$laptop\n" to "$laptop\n$mine\n",
                "" to "$mine\n",
                null to "$mine\n",
                "$laptop\n$mine\n" to "$laptop\n$mine\n",
            )) {
                if (before == null) sh.file.delete() else sh.file.writeText(before)
                val ran = sh.run(add)
                assertEquals("busybox=$busybox, from ${before?.length}: ${ran.stderr}", 0, ran.exitCode)
                assertEquals("busybox=$busybox", after, sh.file.readText())
            }
        }
    }

    /** The add's own check agrees with the plan: the blob as a whole field of a line dropbear reads. */
    @Test
    fun `the add skips a key that is there, but not one that is commented out`() {
        val add = Commands.authorizeKey("ssh-ed25519", blob, "me@desk")!!
        val mine = "ssh-ed25519 $blob me@desk"
        for (busybox in listOf(false, true)) {
            val sh = KeysShell(tmp.newFolder(), busybox)
            for (comment in listOf("#$mine", "# ssh-ed25519 $blob laptop", "  #command=\"/bin/true\" ssh-ed25519 $blob")) {
                sh.file.writeText("$laptop\n$comment\n")
                assertEquals("busybox=$busybox", 0, sh.run(add).exitCode)
                assertEquals("busybox=$busybox", "$laptop\n$comment\n$mine\n", sh.file.readText())
            }
            // There already, under another label or behind options: nothing is added.
            for (there in listOf("ssh-ed25519 $blob laptop", "command=\"/bin/true\" ssh-ed25519 $blob")) {
                sh.file.writeText("$there\n")
                assertEquals("busybox=$busybox", 0, sh.run(add).exitCode)
                assertEquals("busybox=$busybox", "$there\n", sh.file.readText())
            }
            // Part of a longer blob is not the blob.
            sh.file.writeText("ssh-ed25519 ${blob}xyz other\n")
            assertEquals("busybox=$busybox", 0, sh.run(add).exitCode)
            assertEquals("busybox=$busybox", "ssh-ed25519 ${blob}xyz other\n$mine\n", sh.file.readText())
        }
    }

    /**
     * The add's own check, in a real sh and in busybox's, agrees with the plan on every shape of
     * line: it adds the key unless dropbear reads a line with it, plain or behind options.
     */
    @Test
    fun `the add appends the key unless dropbear reads a line with it`() {
        val add = Commands.authorizeKey("ssh-ed25519", blob, "me@desk")!!
        val mine = "ssh-ed25519 $blob me@desk"
        for (busybox in listOf(false, true)) {
            val sh = KeysShell(tmp.newFolder(), busybox)
            for ((shape, reads) in KeyFixtures.lineShapes("ssh-ed25519", blob)) {
                sh.file.writeText("$laptop\n$shape\n")
                val ran = sh.run(add)
                assertEquals("busybox=$busybox [$shape]: ${ran.stderr}", 0, ran.exitCode)
                val after = if (reads == KeyFixtures.Reads.NOT) "$laptop\n$shape\n$mine\n" else "$laptop\n$shape\n"
                assertEquals("busybox=$busybox [$shape]", after, sh.file.readText())
            }
        }
    }

    @Test
    fun `the label is cleaned for the shell and may be empty`() {
        assertTrue(Commands.authorizeKey("ssh-ed25519", blob, "me';reboot")!!.contains("echo 'ssh-ed25519 $blob mereboot' >>"))
        assertTrue(Commands.authorizeKey("ssh-ed25519", blob, "")!!.contains("echo 'ssh-ed25519 $blob' >>"))
    }

    @Test
    fun `anything but a known type and a base64 blob is refused`() {
        assertNull(Commands.authorizeKey("ssh-dss", blob, ""))
        // The type is quoted into the awk too: nothing but a known one gets there.
        assertNull(Commands.authorizeKey("ssh-ed25519';reboot;'", blob, ""))
        assertNull(Commands.takeBackKey("ssh-ed25519';reboot;'", blob, ""))
        assertNull(Commands.authorizeKey("ssh-ed25519", "AAAA';reboot;'", ""))
        assertNull(Commands.authorizeKey("ssh-ed25519", "$blob\nssh-rsa AAAA", ""))
    }

    @Test
    fun `the read before a switch only reads`() {
        val read = Commands.KEY_IMPORT_READ
        assertTrue(read.startsWith(Commands.SSH_KEYS))
        assertTrue(read.contains("dropbearkey -h 2>&1"))
        assertTrue(read.contains("grep -c '^root::' /etc/shadow"))
        for (write in listOf(" > ", ">>", "rm ", "mv ", "uci set", "chmod", "restart", "dropbear -")) {
            assertFalse(write, read.contains(write))
        }
        assertEquals(":", Commands.KEY_PROOF)
    }

    /**
     * The keys screen's read, which the switch's starts with, in a real sh and in busybox's. A file
     * edited by hand may end without a newline, and its last line must still end before the next
     * section's marker. Otherwise that section never starts, and the key on the line reads as gone,
     * or with the marker in its label. A file that does end in one reads as it did; so do an empty
     * file and a missing one.
     */
    @Test
    fun `the keys read ends a last line with no newline before the next section`() {
        val bare = "ssh-ed25519 $blob"
        val key = AuthorizedKey("ssh-ed25519", blob, "")
        for (busybox in listOf(false, true)) {
            val sh = KeysShell(tmp.newFolder(), busybox)
            for ((before, labels) in listOf(
                "$laptop\n$bare" to listOf("user@laptop", ""),
                "$laptop\n$bare\n" to listOf("user@laptop", ""),
                "$laptop\n$bare me@desk" to listOf("user@laptop", "me@desk"),
                "$laptop\n$bare me@desk\n" to listOf("user@laptop", "me@desk"),
                "" to emptyList(),
                null to emptyList(),
            )) {
                if (before == null) sh.file.delete() else sh.file.writeText(before)
                val where = "busybox=$busybox, $labels, ends in a newline: ${before?.endsWith("\n")}"
                val sections = Parsers.sections(sh.run(Commands.SSH_KEYS).stdout)
                assertEquals(where, listOf("keys", "perms", "dropbear"), sections.keys.toList())
                assertEquals(where, before.orEmpty().removeSuffix("\n"), sections["keys"])
                // The keys screen: every key with its label, and the file's mode after them.
                assertEquals(where, labels, Parsers.authorizedKeys(sections["keys"]!!).map { it.comment })
                val mode = sections["perms"]!!.trim().lines().firstOrNull { it.isNotBlank() }?.trim()?.substringBefore(' ')
                assertEquals("$where: $mode", before != null, mode?.startsWith("-rw") == true)
                // The switch: the key on the last line, as dropbear reads it.
                val router = KeyImport.routerKeys(sections)
                assertEquals(where, labels.getOrNull(1), router.plainLine(key)?.comment)
                assertEquals(where, labels.isNotEmpty(), router.mentions(key))
            }
        }
    }
}
