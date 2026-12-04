package com.vivekkaushik.wrtpulse.ops

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import org.bouncycastle.crypto.digests.SHA1Digest
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.jce.provider.BouncyCastleProvider
import com.vivekkaushik.wrtpulse.net.ExecResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.EncryptedPrivateKeyInfo
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.PBEParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Throwaway private keys, made fresh on every run, in each form a user might bring one: no key
 * file sits in the repository, however throwaway.
 *
 * OpenSSH and PEM files come from JSch's own writers; PKCS#8 from the JDK (BouncyCastle for
 * EC, whose encoding carries the public point the way OpenSSL's does); PuTTY files from
 * [ppk] below, written to PuTTY's published format. The .ppk files were not made by PuTTY.
 */
internal object KeyFixtures {

    const val PASS = "throwaway-Pass-7"

    /** One key file, and the public half it should read as. */
    class Fixture(val name: String, val bytes: ByteArray, val encrypted: Boolean, val type: String, val blob: String) {
        override fun toString() = name
    }

    // ── Keys ────────────────────────────────────────────────────────────────────

    fun jsch(type: Int, bits: Int = 0): KeyPair = KeyPair.genKeyPair(JSch(), type, bits)

    fun blob(kp: KeyPair): String = Base64.getEncoder().encodeToString(kp.publicKeyBlob)

    fun rsa(): java.security.KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    fun ed25519(): java.security.KeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    fun ec256(): java.security.KeyPair =
        KeyPairGenerator.getInstance("EC", BouncyCastleProvider()).apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()

    // ── Files ───────────────────────────────────────────────────────────────────

    fun openssh(kp: KeyPair, pass: String?): ByteArray =
        ByteArrayOutputStream().also { kp.writeOpenSSHv1PrivateKey(it, pass?.toByteArray()) }.toByteArray()

    /** PKCS#1 or SEC1 PEM; encrypted, JSch writes a DEK-Info header with DES-EDE3-CBC. */
    fun pem(kp: KeyPair, pass: String?): ByteArray =
        ByteArrayOutputStream().also { if (pass == null) kp.writePrivateKey(it) else kp.writePrivateKey(it, pass.toByteArray()) }
            .toByteArray()

    fun pkcs8(jdk: java.security.KeyPair): ByteArray = armor("PRIVATE KEY", jdk.private.encoded)

    /** PBES2: PBKDF2 with HMAC-SHA256 and AES-256-CBC, what `openssl pkcs8 -topk8 -v2 aes-256-cbc` writes. */
    fun pkcs8Encrypted(jdk: java.security.KeyPair, pass: String): ByteArray {
        val scheme = "PBEWithHmacSHA256AndAES_256"
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(scheme)
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeyFactory.getInstance(scheme).generateSecret(PBEKeySpec(pass.toCharArray())),
            PBEParameterSpec(salt, 2048, IvParameterSpec(iv)),
        )
        val body = cipher.doFinal(jdk.private.encoded)
        val params = AlgorithmParameters.getInstance("PBES2").apply { init(cipher.parameters.encoded) }
        return armor("ENCRYPTED PRIVATE KEY", EncryptedPrivateKeyInfo(params, body).encoded)
    }

    /** The SSH public blob of a JDK key: what authorized_keys and fingerprints are made of. */
    fun blob(jdk: java.security.KeyPair): String = Base64.getEncoder().encodeToString(sshParts(jdk).second)

    fun type(jdk: java.security.KeyPair): String = sshParts(jdk).first

    /**
     * A PuTTY .ppk, v2 or v3, plain or encrypted with aes256-cbc: v2 derives its key with
     * SHA-1, v3 with Argon2id. The private blob is padded to the cipher block, and the MAC
     * covers the algorithm, the encryption, the comment and both blobs, as PuTTY's do.
     */
    fun ppk(jdk: java.security.KeyPair, version: Int, pass: String?, comment: String): ByteArray {
        val (alg, public) = sshParts(jdk)
        val private = ppkPrivate(jdk)
        val encryption = if (pass != null) "aes256-cbc" else "none"
        val pw = pass?.toByteArray() ?: ByteArray(0)
        val padded = if (pass != null && private.size % 16 != 0) {
            private + MessageDigest.getInstance("SHA-1").digest(private).copyOf(16 - private.size % 16)
        } else private
        var cipherKey: ByteArray? = null
        var iv: ByteArray? = null
        val macKey: ByteArray
        val kdf = mutableListOf<String>()
        if (version == 2) {
            macKey = MessageDigest.getInstance("SHA-1").digest("putty-private-key-file-mac-key".toByteArray() + pw)
            if (pass != null) {
                val sha = MessageDigest.getInstance("SHA-1")
                cipherKey = (sha.digest(byteArrayOf(0, 0, 0, 0) + pw) + sha.digest(byteArrayOf(0, 0, 0, 1) + pw)).copyOf(32)
                iv = ByteArray(16)
            }
        } else if (pass != null) {
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val out = ByteArray(80)
            Argon2BytesGenerator().apply {
                init(
                    Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                        .withSalt(salt).withIterations(2).withMemoryAsKB(8192).withParallelism(1).build()
                )
            }.generateBytes(pw, out)
            cipherKey = out.copyOfRange(0, 32)
            iv = out.copyOfRange(32, 48)
            macKey = out.copyOfRange(48, 80)
            kdf += listOf(
                "Key-Derivation: Argon2id", "Argon2-Memory: 8192", "Argon2-Passes: 2",
                "Argon2-Parallelism: 1", "Argon2-Salt: " + salt.joinToString("") { "%02x".format(it) },
            )
        } else {
            macKey = ByteArray(0)
        }
        val mac = HMac(if (version == 2) SHA1Digest() else SHA256Digest()).run {
            init(KeyParameter(macKey))
            val data = str(alg.toByteArray()) + str(encryption.toByteArray()) + str(comment.toByteArray()) +
                str(public) + str(padded)
            update(data, 0, data.size)
            ByteArray(macSize).also { doFinal(it, 0) }
        }
        val body = if (cipherKey != null) {
            Cipher.getInstance("AES/CBC/NoPadding")
                .apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(cipherKey, "AES"), IvParameterSpec(iv)) }
                .doFinal(padded)
        } else padded
        val publicLines = lines(public)
        val privateLines = lines(body)
        return (
            listOf(
                "PuTTY-User-Key-File-$version: $alg", "Encryption: $encryption", "Comment: $comment",
                "Public-Lines: ${publicLines.size}",
            ) + publicLines + kdf + listOf("Private-Lines: ${privateLines.size}") + privateLines +
                listOf("Private-MAC: " + mac.joinToString("") { "%02x".format(it) })
            ).joinToString("\n", postfix = "\n").toByteArray()
    }

    // ── Help text from dropbear's own dropbearkey.c, as different OpenWrt builds print it ──

    /** A full build: RSA, ECDSA on all three curves, Ed25519. */
    val HELP_FULL = help(listOf("rsa", "ecdsa", "ed25519"), "256 384 521 ")

    /** OpenWrt's default: ECDSA on P-256 only. */
    val HELP_DEFAULT = help(listOf("rsa", "ecdsa", "ed25519"), "256 ")

    /** A small-flash image: RSA alone. */
    val HELP_RSA_ONLY = help(listOf("rsa"), null)

    fun help(types: List<String>, ecdsaSizes: String?): String = buildString {
        append("Usage: dropbearkey -t <type> -f <filename> [-s bits]\n")
        append("-t type\tType of key to generate. One of:\n")
        types.forEach { append("\t\t$it\n") }
        append("-f filename    Use filename for the secret key.\n")
        append("               ~/.ssh/id_dropbear is recommended for client keys.\n")
        append("-s bits\tKey size in bits, should be a multiple of 8 (optional)\n")
        if (ecdsaSizes != null) append("           ECDSA has sizes $ecdsaSizes\n")
        if ("ed25519" in types) append("           Ed25519 has a fixed size of 256 bits\n")
        append("-y\t\tJust print the publickey and fingerprint for the\n\t\tprivate key in <filename>.\n")
        append("-C\t\tSpecify the key comment (email).\n")
    }

    // ── authorized_keys lines, as dropbear's svr-authpubkey.c reads them for one key ──

    /** What dropbear makes of one line of authorized_keys, for a login with one key. */
    enum class Reads {
        /** That key, with no options: its type at the line's first byte, one space, then the blob up to the next space. */
        PLAIN,

        /** That key, with the options in front of it: whitespace skipped, one word of options, then the type. */
        OPTIONS,

        /** Never that key: a `#` line, a plain line out of that shape, or another blob. */
        NOT,
    }

    /**
     * Lines that carry [blob] in some shape, each with what dropbear makes of it for a [type] key.
     * The plan, the add's own check in a real sh and the fake router are held to this one table.
     */
    fun lineShapes(type: String, blob: String): List<Pair<String, Reads>> = listOf(
        "$type $blob laptop" to Reads.PLAIN,
        "$type $blob" to Reads.PLAIN,
        "$type $blob " to Reads.PLAIN,
        // The blob ends at the first space after it; the rest is its label.
        "$type $blob  two spaces before the label" to Reads.PLAIN,
        "command=\"/bin/true\" $type $blob" to Reads.OPTIONS,
        // Whitespace in front of options is skipped, and a tab may end them.
        "\tcommand=\"/bin/true\" $type $blob" to Reads.OPTIONS,
        "  from=\"10.0.0.0/8\",no-pty $type $blob laptop" to Reads.OPTIONS,
        "from=\"10.0.0.0/8\"\t$type $blob" to Reads.OPTIONS,
        // Not at the first byte, the type is read as options, and no type follows them.
        "\t$type $blob laptop" to Reads.NOT,
        "  $type $blob laptop" to Reads.NOT,
        // After the type, one space and nothing else.
        "$type\t$blob laptop" to Reads.NOT,
        "$type  $blob laptop" to Reads.NOT,
        // The blob runs to the next space, so a tab takes the label into it.
        "$type $blob\tlaptop" to Reads.NOT,
        "#$type $blob laptop" to Reads.NOT,
        "  # $type $blob" to Reads.NOT,
        "\t#command=\"/bin/true\" $type $blob" to Reads.NOT,
        "$type ${blob}xyz other" to Reads.NOT,
    )

    // ── Internals ──────────────────────────────────────────────────────────────

    private fun armor(label: String, der: ByteArray): ByteArray =
        ("-----BEGIN $label-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der) +
            "\n-----END $label-----\n").toByteArray()

    private fun lines(data: ByteArray): List<String> = Base64.getEncoder().encodeToString(data).chunked(64)

    private fun str(b: ByteArray): ByteArray =
        ByteArrayOutputStream().also { DataOutputStream(it).apply { writeInt(b.size); write(b) } }.toByteArray()

    private fun mpint(n: BigInteger): ByteArray = str(n.toByteArray())

    private fun unsigned(n: BigInteger, size: Int): ByteArray {
        val raw = n.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        return ByteArray(size - raw.size) + raw
    }

    private fun sshParts(jdk: java.security.KeyPair): Pair<String, ByteArray> = when (val pub = jdk.public) {
        is RSAPublicKey -> "ssh-rsa" to (str("ssh-rsa".toByteArray()) + mpint(pub.publicExponent) + mpint(pub.modulus))
        is ECPublicKey -> {
            val point = byteArrayOf(4) + unsigned(pub.w.affineX, 32) + unsigned(pub.w.affineY, 32)
            "ecdsa-sha2-nistp256" to (str("ecdsa-sha2-nistp256".toByteArray()) + str("nistp256".toByteArray()) + str(point))
        }
        else -> {
            // Ed25519: the raw key is the last 32 bytes of its X.509 encoding.
            val raw = pub.encoded.copyOfRange(pub.encoded.size - 32, pub.encoded.size)
            "ssh-ed25519" to (str("ssh-ed25519".toByteArray()) + str(raw))
        }
    }

    private fun ppkPrivate(jdk: java.security.KeyPair): ByteArray = when (val key = jdk.private) {
        is RSAPrivateCrtKey -> mpint(key.privateExponent) + mpint(key.primeP) + mpint(key.primeQ) + mpint(key.crtCoefficient)
        is ECPrivateKey -> mpint(key.s)
        else -> {
            // Ed25519: the 32-byte seed, the last 32 bytes of its PKCS#8 encoding.
            val der = key.encoded
            str(der.copyOfRange(der.size - 32, der.size))
        }
    }
}

/**
 * A real sh over a temp authorized_keys, for what only the file's bytes show, like a last line
 * with no newline. The router's paths are swapped for the temp folder's, and checked gone. With
 * [busybox], busybox's sh runs with its own applets first on PATH, as OpenWrt's does; without,
 * this machine's sh. A test that needs a shell this machine lacks is skipped.
 */
internal class KeysShell(private val dir: File, busybox: Boolean) {
    val file = File(dir, "authorized_keys")
    private val sh: List<String>
    private val path: String?

    init {
        assumeTrue("needs ${if (busybox) "busybox" else "a POSIX sh"}", File(if (busybox) BUSYBOX else "/bin/sh").canExecute())
        sh = if (busybox) listOf(BUSYBOX, "sh", "-c") else listOf("/bin/sh", "-c")
        path = if (!busybox) null else {
            val bin = File(dir, "bin").apply { mkdirs() }
            APPLETS.forEach { java.nio.file.Files.createSymbolicLink(File(bin, it).toPath(), File(BUSYBOX).toPath()) }
            bin.path + File.pathSeparator + System.getenv("PATH")
        }
    }

    fun run(command: String): ExecResult {
        val script = command.replace(Commands.AUTHORIZED_KEYS, file.path).replace("/etc/dropbear", dir.path)
        assertFalse(script, script.contains("/etc/"))
        val proc = ProcessBuilder(sh + script).directory(dir).apply { path?.let { environment()["PATH"] = it } }.start()
        val out = proc.inputStream.bufferedReader().readText()
        val err = proc.errorStream.bufferedReader().readText()
        assertTrue("sh timed out", proc.waitFor(20, TimeUnit.SECONDS))
        return ExecResult(out, err, proc.exitValue())
    }

    private companion object {
        const val BUSYBOX = "/usr/bin/busybox"
        val APPLETS = listOf("grep", "awk", "tail", "mv", "rm", "chmod", "mkdir", "touch", "cat")
    }
}
