package com.vivekkaushik.wrtpulse.ops

import com.vivekkaushik.wrtpulse.data.SshKeyStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val APP_BLOB = "AAAAC3NzaC1lZDI1NTE5AAAAIJ8Yr7bT0kQe3Yv1KcXKxJ0mQqL5nR9wZ2aB4cD6eF7g"
private const val LAPTOP_BLOB = "AAAAC3NzaC1lZDI1NTE5AAAAIHqW2xY4zL8mN0pQ6rS7tU9vW1xY3zA5bC7dE9fG1hI2"
private const val APP_LINE = "ssh-ed25519 $APP_BLOB wrtpulse"

private val FILE = """
    # added by hand
    ssh-ed25519 $APP_BLOB wrtpulse

    ssh-ed25519 $LAPTOP_BLOB vivek@laptop
""".trimIndent()

class PublicKeyParseTest {

    @Test
    fun `a normal ed25519 line splits into type, blob and comment`() {
        val (type, blob, comment) = Commands.parsePublicKey(APP_LINE)!!
        assertEquals("ssh-ed25519", type)
        assertEquals(APP_BLOB, blob)
        assertEquals("wrtpulse", comment)
    }

    @Test
    fun `a line with no comment is still a key`() {
        assertNotNull(Commands.parsePublicKey("ssh-ed25519 $APP_BLOB"))
    }

    @Test
    fun `unknown key types are refused rather than written into the access list`() {
        assertNull(Commands.parsePublicKey("ssh-dsa $APP_BLOB old"))
        assertNull(Commands.parsePublicKey("-----BEGIN OPENSSH PRIVATE KEY-----"))
        assertNull(Commands.parsePublicKey(""))
        assertNull(Commands.parsePublicKey("ssh-ed25519"))
    }

    /** The blob reaches a shell inside single quotes, so its alphabet is the guard. */
    @Test
    fun `a blob carrying shell syntax is not a blob`() {
        assertNull(Commands.parsePublicKey("ssh-ed25519 AAAA';reboot;' x"))
        assertNull(Commands.parsePublicKey("ssh-ed25519 \$(reboot) x"))
    }

    /**
     * One line is one key. A smuggled newline would append a second entry that nobody
     * agreed to, which is the whole risk of pasting into an access list.
     */
    @Test
    fun `a line with an embedded newline is refused outright`() {
        assertNull(Commands.parsePublicKey("ssh-ed25519 $APP_BLOB me\nssh-rsa $LAPTOP_BLOB them"))
    }

    @Test
    fun `comment punctuation that would reach a shell is stripped, not rejected`() {
        val (_, _, comment) = Commands.parsePublicKey("ssh-ed25519 $APP_BLOB vivek@lap';reboot")!!
        assertEquals("vivek@lapreboot", comment)
        assertFalse(comment.contains(";"))
        assertFalse(comment.contains("'"))
    }

    @Test
    fun `safePublicKeyLine agrees with the parser`() {
        assertTrue(Commands.safePublicKeyLine(APP_LINE))
        assertFalse(Commands.safePublicKeyLine("not a key"))
    }
}

class AuthorizedKeysTest {

    @Test
    fun `comments and blank lines are skipped`() {
        assertEquals(2, Parsers.authorizedKeys(FILE).size)
    }

    @Test
    fun `the app's own key is marked when its line is known`() {
        val keys = Parsers.authorizedKeys(FILE, APP_LINE)
        assertTrue(keys.first { it.blob == APP_BLOB }.isAppKey)
        assertFalse(keys.first { it.blob == LAPTOP_BLOB }.isAppKey)
    }

    @Test
    fun `with no app line nothing is claimed as the app's`() {
        assertTrue(Parsers.authorizedKeys(FILE).none { it.isAppKey })
    }

    /** The comment is cosmetic; the blob is the key, so matching is on the blob. */
    @Test
    fun `the app key is recognised even after its label was edited on the router`() {
        val relabelled = "ssh-ed25519 $APP_BLOB renamed-by-hand"
        assertTrue(Parsers.authorizedKeys(relabelled, APP_LINE).single().isAppKey)
    }

    @Test
    fun `a duplicated key is listed once`() {
        assertEquals(1, Parsers.authorizedKeys("$APP_LINE\n$APP_LINE").size)
    }

    @Test
    fun `an empty or unreadable file is no keys, not a crash`() {
        assertTrue(Parsers.authorizedKeys("").isEmpty())
        assertTrue(Parsers.authorizedKeys("cat: can't open: No such file").isEmpty())
    }

    @Test
    fun `the short type drops the protocol noise`() {
        assertEquals("ed25519", Parsers.authorizedKeys(APP_LINE).single().shortType)
        assertEquals(
            "rsa",
            Parsers.authorizedKeys("ssh-rsa $LAPTOP_BLOB x").single().shortType,
        )
    }
}

class KeyFingerprintTest {

    /**
     * OpenSSH hashes the DECODED blob. Hashing the base64 text would produce a
     * plausible-looking fingerprint that matches nothing the user can verify.
     */
    @Test
    fun `the fingerprint is SHA256 of the decoded blob, base64 without padding`() {
        val fp = Parsers.keyFingerprint(APP_BLOB)
        assertTrue(fp.startsWith("SHA256:"))
        assertFalse(fp.endsWith("="))
        assertEquals(Parsers.keyFingerprint(APP_BLOB), fp)
    }

    /**
     * Pinned against `ssh-keygen -lf` for a real ed25519 key generated on the host. This is
     * the only test here that checks the maths against an outside authority rather than
     * against itself — the fingerprint is what a user compares by eye, so it has to agree
     * with OpenSSH character for character.
     */
    @Test
    fun `the fingerprint matches what ssh-keygen prints for the same key`() {
        assertEquals(
            "SHA256:P8PE3dQ45XQ6pxrd5LcHvoaThHtWLvS46EF2MgEMnHs",
            Parsers.keyFingerprint(
                "AAAAC3NzaC1lZDI1NTE5AAAAIKx+s5TL01rU/LCK2stsTXYr4bOvuxocVNT4n6zSzZsu"
            ),
        )
    }

    @Test
    fun `different keys fingerprint differently`() {
        assertFalse(Parsers.keyFingerprint(APP_BLOB) == Parsers.keyFingerprint(LAPTOP_BLOB))
    }

    @Test
    fun `a blob that is not base64 is named unreadable rather than throwing`() {
        assertEquals("unreadable", Parsers.keyFingerprint("!!!not base64!!!"))
    }
}

/**
 * One dropbear policy and whether root gets in with a password under it. Null is an option
 * `uci show dropbear` does not list, which OpenWrt's init script reads as on.
 */
private data class Policy(
    val passwordAuth: Boolean?,
    val rootPasswordAuth: Boolean?,
    val rootPasswordWorks: Boolean,
) {
    val auth: DropbearAuth get() = DropbearAuth(passwordAuth, rootPasswordAuth)

    /** The same policy as `uci show dropbear` prints it. */
    val uci: String get() = listOfNotNull(
        "dropbear.@dropbear[0]=dropbear",
        passwordAuth?.let { "dropbear.@dropbear[0].PasswordAuth='${if (it) "on" else "off"}'" },
        rootPasswordAuth?.let { "dropbear.@dropbear[0].RootPasswordAuth='${if (it) "on" else "off"}'" },
        "dropbear.@dropbear[0].Port='22'",
    ).joinToString("\n")

    override fun toString() = "PasswordAuth=$passwordAuth RootPasswordAuth=$rootPasswordAuth"
}

/**
 * Every on/off/unset pair. `-s` (PasswordAuth off) refuses every password and `-g`
 * (RootPasswordAuth off) refuses root's, so root's password works only when neither is off.
 */
private val POLICIES = listOf(
    Policy(passwordAuth = null, rootPasswordAuth = null, rootPasswordWorks = true),
    Policy(passwordAuth = true, rootPasswordAuth = null, rootPasswordWorks = true),
    Policy(passwordAuth = null, rootPasswordAuth = true, rootPasswordWorks = true),
    Policy(passwordAuth = true, rootPasswordAuth = true, rootPasswordWorks = true),
    Policy(passwordAuth = false, rootPasswordAuth = null, rootPasswordWorks = false),
    Policy(passwordAuth = false, rootPasswordAuth = true, rootPasswordWorks = false),
    Policy(passwordAuth = null, rootPasswordAuth = false, rootPasswordWorks = false),
    Policy(passwordAuth = true, rootPasswordAuth = false, rootPasswordWorks = false),
    Policy(passwordAuth = false, rootPasswordAuth = false, rootPasswordWorks = false),
)

class DropbearAuthTest {

    @Test
    fun `password auth on is read as on`() {
        val auth = Parsers.dropbearAuth("dropbear.@dropbear[0].PasswordAuth='on'")
        assertEquals(true, auth.passwordAuth)
        assertTrue(auth.passwordsAccepted)
    }

    @Test
    fun `both switches off means only keys get in`() {
        val auth = Parsers.dropbearAuth(
            "dropbear.@dropbear[0].PasswordAuth='off'\n" +
                "dropbear.@dropbear[0].RootPasswordAuth='off'"
        )
        assertFalse(auth.passwordsAccepted)
    }

    /**
     * PasswordAuth off starts dropbear with `-s`, which refuses every password, root's
     * included. RootPasswordAuth left unset does not reopen it. This used to read as
     * "passwords accepted", which let the last key be removed on a router root could then
     * not get back into.
     */
    @Test
    fun `PasswordAuth off alone refuses root's password`() {
        val auth = Parsers.dropbearAuth("dropbear.@dropbear[0].PasswordAuth='off'")
        assertEquals(false, auth.passwordAuth)
        assertNull(auth.rootPasswordAuth)
        assertFalse(auth.passwordsAccepted)
    }

    /**
     * RootPasswordAuth off is `-g`: other accounts may still use a password, root may not.
     * The app signs in as root, so for it this is a router that refuses passwords.
     */
    @Test
    fun `RootPasswordAuth off alone refuses root's password`() {
        val auth = Parsers.dropbearAuth("dropbear.@dropbear[0].RootPasswordAuth='off'")
        assertNull(auth.passwordAuth)
        assertEquals(false, auth.rootPasswordAuth)
        assertFalse(auth.passwordsAccepted)
    }

    /** dropbear's own default is to allow passwords, so an unset option is not "off". */
    @Test
    fun `an unset option is not read as disabled`() {
        val auth = Parsers.dropbearAuth("dropbear.@dropbear[0].Port='22'")
        assertNull(auth.passwordAuth)
        assertNull(auth.rootPasswordAuth)
        assertTrue(auth.passwordsAccepted)
    }

    /**
     * uci's bool takes five words each way, and OpenWrt's validate_data turns them all into 1
     * or 0 before dropbear's init script looks. `yes` used to read as off here.
     */
    @Test
    fun `every word uci takes for on is read as on`() {
        for (word in listOf("1", "on", "true", "yes", "enabled")) {
            val auth = Parsers.dropbearAuth(
                "dropbear.@dropbear[0].PasswordAuth='$word'\n" +
                    "dropbear.@dropbear[0].RootPasswordAuth='$word'"
            )
            assertEquals(word, true, auth.passwordAuth)
            assertEquals(word, true, auth.rootPasswordAuth)
            assertTrue(word, auth.passwordsAccepted)
        }
    }

    @Test
    fun `every word uci takes for off is read as off`() {
        for (word in listOf("0", "off", "false", "no", "disabled")) {
            val auth = Parsers.dropbearAuth("dropbear.@dropbear[0].PasswordAuth='$word'")
            assertEquals(word, false, auth.passwordAuth)
            assertFalse(word, auth.passwordsAccepted)
        }
    }

    /** validate_data skips an empty value, so dropbear falls back to its default, on. */
    @Test
    fun `an empty switch is read as unset`() {
        val auth = Parsers.dropbearAuth(
            "dropbear.@dropbear[0].PasswordAuth=''\n" +
                "dropbear.@dropbear[0].RootPasswordAuth=''"
        )
        assertNull(auth.passwordAuth)
        assertNull(auth.rootPasswordAuth)
        assertTrue(auth.passwordsAccepted)
    }

    /**
     * A value uci rejects fails validation, and that dropbear instance never starts. Off is
     * the reading that keeps the last key in place.
     */
    @Test
    fun `a value uci rejects is read as off`() {
        val auth = Parsers.dropbearAuth("dropbear.@dropbear[0].PasswordAuth='sometimes'")
        assertEquals(false, auth.passwordAuth)
        assertFalse(auth.passwordsAccepted)
    }

    @Test
    fun `every on, off and unset pair gives root's password the right answer`() {
        for (policy in POLICIES) {
            assertEquals("$policy", policy.rootPasswordWorks, policy.auth.passwordsAccepted)
        }
    }

    @Test
    fun `every pair reads the same from uci show as from the switches`() {
        for (policy in POLICIES) {
            val parsed = Parsers.dropbearAuth(policy.uci)
            assertEquals("$policy", policy.auth, parsed)
            assertEquals("$policy", policy.rootPasswordWorks, parsed.passwordsAccepted)
        }
    }
}

/** The row the app is standing on is the row it must not delete. */
class KeyRemovalGuardTest {

    private val appKey = AuthorizedKey("ssh-ed25519", APP_BLOB, "wrtpulse", isAppKey = true)
    private val other = AuthorizedKey("ssh-ed25519", LAPTOP_BLOB, "vivek@laptop")
    private val passwordsOn = DropbearAuth(passwordAuth = true)
    private val passwordsOff = DropbearAuth(passwordAuth = false, rootPasswordAuth = false)

    @Test
    fun `the key this app signs in with is never offered for deletion`() {
        assertNotNull(SshKeyStore.removalBlock(appKey, 2, passwordsOn))
        assertNotNull(SshKeyStore.removalBlock(appKey, 2, passwordsOff))
    }

    @Test
    fun `someone else's key can be removed`() {
        assertNull(SshKeyStore.removalBlock(other, 2, passwordsOn))
    }

    /** Last key plus no password auth is a locked door with the key thrown away. */
    @Test
    fun `the last key is protected when passwords are refused`() {
        assertNotNull(SshKeyStore.removalBlock(other, 1, passwordsOff))
    }

    /**
     * The lockout this guard exists for: PasswordAuth off, RootPasswordAuth never set. Root
     * cannot use a password, so the last key is the only way in.
     */
    @Test
    fun `the last key is protected when only PasswordAuth is off`() {
        val auth = Parsers.dropbearAuth("dropbear.@dropbear[0].PasswordAuth='off'")
        assertNotNull(SshKeyStore.removalBlock(other, 1, auth))
        assertNull(SshKeyStore.removalWarning(1, auth))
    }

    @Test
    fun `the last key is protected when only RootPasswordAuth is off`() {
        val auth = Parsers.dropbearAuth("dropbear.@dropbear[0].RootPasswordAuth='off'")
        assertNotNull(SshKeyStore.removalBlock(other, 1, auth))
        assertNull(SshKeyStore.removalWarning(1, auth))
    }

    @Test
    fun `the last key may go while passwords still work, with a warning`() {
        assertNull(SshKeyStore.removalBlock(other, 1, passwordsOn))
        assertNotNull(SshKeyStore.removalWarning(1, passwordsOn))
    }

    /** Switches written as words rather than on and off still leave the last key removable. */
    @Test
    fun `the last key may go when the switches say yes and enabled`() {
        val auth = Parsers.dropbearAuth(
            "dropbear.@dropbear[0].PasswordAuth='yes'\n" +
                "dropbear.@dropbear[0].RootPasswordAuth='enabled'"
        )
        assertNull(SshKeyStore.removalBlock(other, 1, auth))
        assertNotNull(SshKeyStore.removalWarning(1, auth))
    }

    @Test
    fun `removing one of several needs no warning`() {
        assertNull(SshKeyStore.removalWarning(3, passwordsOn))
    }

    /** The last key is either blocked or removable with a warning — never both, never neither. */
    @Test
    fun `under every pair the last key is blocked exactly when root's password is refused`() {
        for (policy in POLICIES) {
            val block = SshKeyStore.removalBlock(other, 1, policy.auth)
            val warning = SshKeyStore.removalWarning(1, policy.auth)
            assertEquals("block, $policy", !policy.rootPasswordWorks, block != null)
            assertEquals("warning, $policy", policy.rootPasswordWorks, warning != null)
        }
    }

    @Test
    fun `under every pair one of two keys goes without a block or a warning`() {
        for (policy in POLICIES) {
            assertNull("$policy", SshKeyStore.removalBlock(other, 2, policy.auth))
            assertNull("$policy", SshKeyStore.removalWarning(2, policy.auth))
        }
    }

    @Test
    fun `under every pair the app's own key stays blocked`() {
        for (policy in POLICIES) {
            assertNotNull("$policy", SshKeyStore.removalBlock(appKey, 1, policy.auth))
            assertNotNull("$policy", SshKeyStore.removalBlock(appKey, 2, policy.auth))
        }
    }
}

class KeyCommandTest {

    @Test
    fun `installing is idempotent rather than appending twice`() {
        val cmd = Commands.installKey(APP_LINE)
        assertTrue(cmd.contains("grep -qF"))
        assertTrue(cmd.contains("chmod 600"))
    }

    /**
     * Matched on the blob, and written through a temp file: a full disk should truncate the
     * copy, not the list of who can log in.
     */
    @Test
    fun `removal matches the blob and never rewrites the file in place`() {
        val cmd = Commands.removeKey(APP_BLOB)
        assertTrue(cmd.contains("grep -vF '$APP_BLOB'"))
        assertTrue(cmd.contains(".tmp"))
        assertTrue(cmd.contains("mv "))
        assertTrue(cmd.contains("chmod 600"))
    }

    /**
     * `grep -v` exits 1 when it prints nothing, which is what removing the ONLY key looks
     * like. Chaining the mv on && meant that case quietly left the key in place.
     */
    @Test
    fun `removing the last key is not treated as a grep failure`() {
        val cmd = Commands.removeKey(APP_BLOB)
        assertFalse(cmd.contains(".tmp && mv"))
        assertTrue(cmd.contains("-le 1"))
    }

    @Test
    fun `a missing file is reported rather than created empty`() {
        assertTrue(Commands.removeKey(APP_BLOB).contains("echo missing"))
    }

    @Test
    fun `the read carries the keys, the file mode and dropbear's policy`() {
        assertTrue(Commands.SSH_KEYS.contains(Commands.AUTHORIZED_KEYS))
        assertTrue(Commands.SSH_KEYS.contains("uci show dropbear"))
        val sections = Parsers.sections(
            "${Commands.SECTION} keys\n$APP_LINE\n${Commands.SECTION} perms\n-rw-------\n" +
                "${Commands.SECTION} dropbear\n"
        )
        assertEquals(setOf("keys", "perms", "dropbear"), sections.keys)
    }
}

class RenameKeyTest {

    @Test
    fun `a typed label is cleaned to the file's safe alphabet`() {
        assertEquals("vivek@laptop", Commands.cleanComment("  vivek@laptop  "))
        // Shell punctuation is stripped and the letters kept — the same rule a pasted key's
        // comment already follows, so nothing that could reach a shell survives.
        assertEquals("Vivek phonereboot", Commands.cleanComment("Vivek phone';reboot"))
        assertEquals("", Commands.cleanComment("***"))
        assertEquals(120, Commands.cleanComment("a".repeat(200)).length)
        // The pasted-key path and the rename path agree, so a label round-trips.
        val (_, _, comment) = Commands.parsePublicKey("ssh-ed25519 $APP_BLOB Vivek phone';reboot")!!
        assertEquals(Commands.cleanComment("Vivek phone';reboot"), comment)
    }

    @Test
    fun `the rename touches only the line with that blob and only its comment`() {
        val cmd = Commands.renameKey(APP_BLOB, "Vivek phone")
        assertTrue(cmd.contains("\$2 == b"))                       // the blob, as the second field, exactly
        assertTrue(cmd.contains("-v b='$APP_BLOB'"))
        assertTrue(cmd.contains("-v c='Vivek phone'"))
        assertTrue(cmd.contains("line = \$1 \" \" \$2"))          // type and blob written back as they were
        assertTrue(cmd.contains("{ print }"))                        // every other line passes through
        assertTrue(cmd.indexOf("> /etc/dropbear/authorized_keys.tmp") < cmd.indexOf("mv "))
        assertTrue(cmd.contains("chmod 600"))
        assertTrue(cmd.contains("echo missing"))
        assertTrue(cmd.trimEnd().endsWith("echo renamed"))
    }

    @Test
    fun `a blank label leaves the line with no trailing comment`() {
        val cmd = Commands.renameKey(APP_BLOB, "")
        assertTrue(cmd.contains("-v c=''"))
        assertTrue(cmd.contains("if (c != \"\")"))
    }
}
