package com.vivekkaushik.wrtpulse.ops

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import java.io.ByteArrayOutputStream
import java.nio.CharBuffer
import java.util.Base64

/**
 * A private key the user already has, pasted or picked, and whether this router can take it.
 *
 * JSch does all the reading: OpenSSH keys (bcrypt-encrypted or not), PEM with or without a
 * DEK-Info header, PKCS#8 plain and encrypted, and PuTTY .ppk v2 and v3. Nothing here parses
 * key material by hand. What this adds is the app's side: which types it signs in with, which
 * types the router's dropbear was built with, and the order a switch has to happen in.
 *
 * Nothing returned from here carries private material except [Unlock.Done.pem], which the
 * caller wipes. Every reason is a fixed sentence, never an exception's message, so no message
 * the screen shows can quote the key or its passphrase back.
 */
object KeyImport {

    /** Keys are small: a 16384-bit RSA key in OpenSSH form is about 12 KB. */
    const val MAX_BYTES = 64 * 1024

    /**
     * What WrtPulse signs in with: JSch's PubkeyAcceptedAlgorithms, which offers RSA only as
     * rsa-sha2-256/512 and has no DSA or Ed448.
     */
    val SIGNS_IN_WITH = setOf(
        "ssh-ed25519", "ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384", "ecdsa-sha2-nistp521", "ssh-rsa",
    )

    enum class Format(val label: String) {
        OPENSSH("OpenSSH"), PEM("PEM"), PKCS8("PKCS#8"), PUTTY("PuTTY"), SSHCOM("SSH.com"),
        PUBLIC(""), OTHER(""),
    }

    sealed interface Read {
        /** Not a key the app can use, and why, in a sentence for the screen. */
        data class Unreadable(val reason: String) : Read

        /**
         * A key file JSch could open. [public] is null while it is encrypted in a form that
         * hides its public half too (PEM and PKCS#8); OpenSSH and PuTTY files show it in clear.
         */
        data class Key(
            val header: String,
            val size: Int,
            val format: Format,
            val encrypted: Boolean,
            /** "ssh-rsa"…, or empty while an encrypted PKCS#8 file hides even that. */
            val type: String,
            val public: AuthorizedKey?,
        ) : Read
    }

    sealed interface Unlock {
        /**
         * Decrypted and rewritten as an unencrypted OpenSSH key, the form the app keeps its own
         * key in. [pem] is the private key: the caller seals it or wipes it.
         */
        class Done(val pem: ByteArray, val public: AuthorizedKey, val bits: Int) : Unlock {
            override fun toString() = "Done(${public.type}, ${public.fingerprint})"
        }

        data class Failed(val reason: String) : Unlock
    }

    /**
     * What a paste or a picked file holds. [input] is left as it was; the caller wipes it.
     */
    fun read(input: ByteArray): Read {
        if (input.size > MAX_BYTES) {
            return Read.Unreadable(
                "That is ${input.size / 1024} KB. A private key is a few KB at most, so this isn't one."
            )
        }
        val text = normalize(input)
        try {
            if (text.isEmpty()) return Read.Unreadable("There is nothing in it.")
            val first = firstLine(text)
            val format = formatOf(first)
            when (format) {
                Format.PUBLIC -> return Read.Unreadable(
                    "That is a public key, the half that goes on the router. Use the private half: " +
                        "the file without .pub."
                )
                Format.OTHER -> return Read.Unreadable(unknownReason(text))
                else -> Unit
            }
            val kp = load(text) ?: return Read.Unreadable(cantRead(format, text))
            return try {
                val encrypted = kp.isEncrypted
                val type = kp.keyTypeString.orEmpty()
                val blob = kp.publicKeyBlob
                Read.Key(
                    header = first.take(80),
                    size = input.size,
                    format = format,
                    encrypted = encrypted,
                    type = type,
                    public = if (blob != null && type.isNotEmpty()) publicOf(type, blob, kp.publicKeyComment) else null,
                )
            } finally {
                kp.dispose()
            }
        } finally {
            text.fill(0)
        }
    }

    /**
     * Decrypts with [passphrase] when the key is encrypted, checks the halves belong together,
     * and rewrites it as an unencrypted OpenSSH key. The passphrase bytes are wiped here; the
     * caller wipes [passphrase] and [input].
     */
    fun unlock(input: ByteArray, passphrase: CharArray?): Unlock {
        val text = normalize(input)
        try {
            val format = formatOf(firstLine(text))
            val kp = load(text) ?: return Unlock.Failed(cantRead(format, text))
            try {
                if (kp.isEncrypted) {
                    if (passphrase == null || passphrase.isEmpty()) {
                        return Unlock.Failed("It is encrypted. Type its passphrase.")
                    }
                    val bytes = utf8(passphrase)
                    val opened = try {
                        kp.decrypt(bytes)
                    } catch (_: Exception) {
                        // A wrong passphrase decrypts to noise that JSch then trips over: on a
                        // .ppk a negative length, often enough.
                        false
                    } catch (_: OutOfMemoryError) {
                        // …and now and then a length it tries to allocate, as on an encrypted
                        // PEM (1 in 300 wrong passphrases on the JVM). The array was never made.
                        false
                    } finally {
                        bytes.fill(0)
                    }
                    if (!opened || kp.isEncrypted) return Unlock.Failed(wrongPassphrase(format))
                }
                val type = kp.keyTypeString.orEmpty()
                appRefuses(type)?.let { return Unlock.Failed(it) }
                val blob = kp.publicKeyBlob ?: return Unlock.Failed(cantRead(format, text))
                if (!halvesMatch(kp)) {
                    return Unlock.Failed(
                        if (format == Format.PUTTY && passphrase != null) wrongPassphrase(format)
                        else "Its private half doesn't match its public half, so it can't sign in."
                    )
                }
                val pem = writeOpenSsh(kp) ?: return Unlock.Failed(
                    "WrtPulse read it but couldn't rewrite it in the form it keeps keys in."
                )
                return Unlock.Done(pem, publicOf(type, blob, kp.publicKeyComment), bits(kp, type))
            } catch (_: Exception) {
                return Unlock.Failed(cantRead(format, text))
            } catch (_: OutOfMemoryError) {
                return Unlock.Failed(cantRead(format, text))
            } finally {
                kp.dispose()
            }
        } finally {
            text.fill(0)
        }
    }

    /** Why the app itself can't sign in with this type, or null when it can. */
    fun appRefuses(type: String): String? = when {
        type in SIGNS_IN_WITH -> null
        type == "ssh-dss" ->
            "It is a DSA key (ssh-dss). OpenSSH and dropbear stopped taking those as too weak, and " +
                "WrtPulse can't sign in with one."
        type == "ssh-ed448" -> "It is an Ed448 key. dropbear has no Ed448, and WrtPulse can't sign in with one."
        type.isEmpty() -> "WrtPulse couldn't tell what kind of key it is."
        else -> "WrtPulse can't sign in with a $type key."
    }

    // ── The router's side ──────────────────────────────────────────────────────

    /**
     * The key types a dropbear build takes, from `dropbearkey -h`. The help lists exactly the
     * types compiled in, and the ECDSA curves, from the same options that decide what the
     * server accepts at login. OpenWrt builds them per image: a small-flash image may carry
     * RSA alone, and ECDSA usually only on P-256.
     */
    data class DropbearTypes(val types: Set<String>, val ecdsaBits: Set<Int>) {

        fun takes(type: String): Boolean = when {
            type == "ssh-ed25519" -> "ed25519" in types
            type == "ssh-rsa" -> "rsa" in types
            type.startsWith("ecdsa-sha2-nistp") ->
                "ecdsa" in types && (ecdsaBits.isEmpty() || type.removePrefix("ecdsa-sha2-nistp").toIntOrNull() in ecdsaBits)
            else -> false
        }

        /** "ed25519, ecdsa P-256, rsa" — what the router does take, for the refusal. */
        val words: String
            get() = types.sorted().joinToString(", ") { t ->
                if (t == "ecdsa" && ecdsaBits.isNotEmpty()) ecdsaBits.sorted().joinToString(", ") { "ecdsa P-$it" } else t
            }
    }

    fun dropbearTypes(help: String): DropbearTypes? {
        val lines = help.lines()
        val start = lines.indexOfFirst { it.contains("Type of key to generate") }
        if (start < 0) return null
        val types = lines.drop(start + 1)
            .takeWhile { !it.trimStart().startsWith("-") }
            .map { it.trim() }
            .filter { it.matches(TYPE_WORD) }
            .toSet()
        if (types.isEmpty()) return null
        val bits = ECDSA_SIZES.find(help)?.groupValues?.get(1)
            ?.trim()?.split(Regex("\\s+"))?.mapNotNull { it.toIntOrNull() }?.toSet().orEmpty()
        return DropbearTypes(types, bits)
    }

    /** Why this router's dropbear can't take the type, or null — including when it can't be told. */
    fun routerRefuses(type: String, types: DropbearTypes?): String? {
        if (types == null || types.takes(type)) return null
        return "dropbear on this router can't use ${label(type)} keys. It takes ${types.words}."
    }

    /** "ED25519", "ECDSA P-256", "RSA" — for the tag and for sentences. */
    fun label(type: String): String = when {
        type == "ssh-ed25519" -> "Ed25519"
        type.startsWith("ecdsa-sha2-nistp") -> "ECDSA P-" + type.removePrefix("ecdsa-sha2-nistp")
        type == "ssh-rsa" -> "RSA"
        type == "ssh-dss" -> "DSA"
        type == "ssh-ed448" -> "Ed448"
        else -> type
    }

    /** The key WrtPulse signs in to this router with now. */
    data class AppKey(
        val type: String,
        val blob: String,
        /** True for the key the app generated itself; false for one the user brought earlier. */
        val generated: Boolean,
    )

    /** What the router said, read fresh before anything is decided. */
    data class RouterKeys(
        /** authorized_keys' plain lines, as the keys screen lists them: indented ones too, which dropbear skips. */
        val keys: List<AuthorizedKey>,
        /** The file as it is, for what dropbear makes of it: see [plainLine]. */
        val file: String,
        /** Whether any of dropbear's instances lets root in with a password: [passwordsAccepted]. */
        val passwordsAccepted: Boolean,
        /** Null when `dropbearkey -h` said nothing readable: the fresh login then decides. */
        val types: DropbearTypes?,
        /** Null when /etc/shadow could not be read. */
        val rootBlank: Boolean?,
    ) {
        /**
         * The key's plain line as dropbear reads one (checkpubkey_line in svr-authpubkey.c): its
         * type at the line's first byte, one space, then its blob up to a space or the line's end.
         * Null when there is none. A copy indented, or with a tab or a second space after the
         * type, is no such line: dropbear reads a type that isn't at the first byte as options and
         * finds no type after them, and after the type it wants one space, then the blob.
         */
        fun plainLine(key: AuthorizedKey): AuthorizedKey? =
            file.lineSequence().firstOrNull { plain(it, key) }
                ?.let { AuthorizedKey(key.type, key.blob, Commands.cleanComment(it.substring(lead(key).length))) }

        /**
         * Whether dropbear may read the key on some line: its blob as a whole field of any line but
         * a `#` comment or the key's plain line out of that shape, which dropbear both skip. Lines
         * with options in front count, indented or not.
         */
        fun mentions(key: AuthorizedKey): Boolean = file.lineSequence().any { reads(it, key) }

        /**
         * Whether the key is on a line dropbear may read that isn't its plain line: options in
         * front, most likely. dropbear takes the first line that matches and applies its options,
         * so a plain line for the key elsewhere in the file doesn't make it safe.
         */
        fun behindOptions(key: AuthorizedKey): Boolean = file.lineSequence().any { reads(it, key) && !plain(it, key) }

        private fun lead(key: AuthorizedKey) = "${key.type} ${key.blob}"

        private fun plain(line: String, key: AuthorizedKey): Boolean {
            val lead = lead(key)
            return line.startsWith(lead) && (line.length == lead.length || line[lead.length] == ' ')
        }

        /**
         * Any line with the blob as a whole field counts, the safe way round, but two that dropbear
         * never matches: a `#` comment, and the key's own type-then-blob line out of [plain]'s
         * shape. Anything else could be a line it reads with options in front.
         */
        private fun reads(line: String, key: AuthorizedKey): Boolean {
            val f = fields(line)
            if (key.blob !in f) return false
            return plain(line, key) || !(f[0] == key.type && f.getOrNull(1) == key.blob)
        }

        /** A line's fields; none for a blank line or a `#` comment. */
        private fun fields(line: String): List<String> {
            val t = line.trim()
            return if (t.isEmpty() || t.startsWith("#")) emptyList() else t.split(WHITESPACE)
        }
    }

    fun routerKeys(sections: Map<String, String>): RouterKeys {
        val file = sections["keys"].orEmpty()
        return RouterKeys(
            keys = Parsers.authorizedKeys(file),
            file = file,
            passwordsAccepted = passwordsAccepted(sections["dropbear"].orEmpty()),
            types = dropbearTypes(sections["types"].orEmpty()),
            rootBlank = sections["rootpw"]?.trim()?.toIntOrNull()?.let { it > 0 },
        )
    }

    /**
     * Whether any of dropbear's instances lets root in with a password, each read as the keys
     * screen reads one ([Parsers.dropbearAuth]). OpenWrt starts a dropbear per `config dropbear`
     * section, each with its own -s and -g, and the fresh login reaches whichever one listens
     * where the app connects. So only every section refusing counts as refused; one that is
     * switched off counts too, the safe way round. No section at all is dropbear's default:
     * passwords on.
     */
    fun passwordsAccepted(uciShow: String): Boolean {
        val bySection = uciShow.lineSequence()
            .mapNotNull { line -> UCI_SECTION.find(line)?.let { it.groupValues[1] to line } }
            .groupBy({ it.first }, { it.second })
        return bySection.isEmpty() ||
            bySection.values.any { Parsers.dropbearAuth(it.joinToString("\n")).passwordsAccepted }
    }

    /** What a switch to this key will do on this router, or why it won't. */
    data class Plan(
        val key: AuthorizedKey,
        /** Why it can't go ahead; nothing is written when this is set. */
        val blocked: String?,
        /** Its plain line in authorized_keys, as dropbear reads one, when it is already there. */
        val onRouter: AuthorizedKey?,
        /** The command that adds it first, when it is not on the router yet. */
        val add: String?,
        /** The app's own generated key, taken off once the new one is proved. Only when adding. */
        val removeOld: AuthorizedKey?,
        /** The key the app signs in with now, when it stays on the router. */
        val keepOld: AuthorizedKey?,
        /** Whether [keepOld] is the app's own generated key rather than one the user brought. */
        val keepOldGenerated: Boolean,
    ) {
        /** Nothing is written to the router: the key is there already. */
        val writesNothing: Boolean get() = add == null && removeOld == null
    }

    fun plan(key: AuthorizedKey, router: RouterKeys, current: AppKey?): Plan {
        // Only a line dropbear reads: an indented copy, say, lets nobody in, so the key is added.
        val onRouter = router.plainLine(key)
        val add = if (onRouter == null) Commands.authorizeKey(key.type, key.blob, key.comment) else null
        val currentRow = current?.let { c -> router.keys.firstOrNull { it.blob == c.blob } }
        val blocked = when {
            current != null && current.blob == key.blob -> "WrtPulse already signs in to this router with this key."
            appRefuses(key.type) != null -> appRefuses(key.type)
            routerRefuses(key.type, router.types) != null -> routerRefuses(key.type, router.types)
            // OpenWrt's dropbear lets root in on a blank password with no password at all
            // (the `none` method), and JSch asks for `none` first. A login would then succeed
            // whatever key it carried, so it would prove nothing.
            router.rootBlank == true && router.passwordsAccepted ->
                "root has no password on this router, so dropbear lets any login in as root and a fresh " +
                    "login can't prove this key. Set root's password first (System › Root password)."
            // dropbear uses the first line that matches, options and all, so a plain line for
            // the key elsewhere in the file doesn't help.
            router.behindOptions(key) ->
                "This key is on the router with options in front of it (like from= or command=). " +
                    "Those may stop the commands WrtPulse runs, so it won't sign in with it or add a second line."
            onRouter == null && add == null -> "WrtPulse can't write this key's line safely."
            else -> null
        }
        val removeOld = if (add != null && current?.generated == true) currentRow else null
        return Plan(
            key = key,
            blocked = blocked,
            onRouter = onRouter,
            add = add,
            removeOld = removeOld,
            keepOld = if (removeOld == null) currentRow else null,
            keepOldGenerated = current?.generated == true,
        )
    }

    // ── Internals ────────────────────────────────────────────────────────────────

    private val TYPE_WORD = Regex("[a-z0-9-]+")
    private val WHITESPACE = Regex("\\s+")

    /** The section a `uci show dropbear` line belongs to: `main`, `@dropbear[0]`. */
    private val UCI_SECTION = Regex("^dropbear\\.([^.=]+)[.=]")
    private val ECDSA_SIZES = Regex("ECDSA has sizes ([0-9 ]+)")
    private const val NL = '\n'.code.toByte()

    private fun publicOf(type: String, blob: ByteArray, comment: String?): AuthorizedKey =
        AuthorizedKey(type, Base64.getEncoder().encodeToString(blob), Commands.cleanComment(comment.orEmpty()))

    private fun load(text: ByteArray): KeyPair? {
        val copy = text.copyOf()
        return try {
            KeyPair.load(JSch(), copy, null)
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            // A damaged file can carry a length JSch tries to allocate; the array was never made.
            null
        } finally {
            copy.fill(0)
        }
    }

    /**
     * Signs a challenge with the private half and checks it with the public half. Catches a
     * wrong passphrase on a .ppk, whose MAC JSch does not check, before a login has to. A
     * check that cannot run at all is not held against the key: the fresh login still decides.
     */
    private fun halvesMatch(kp: KeyPair): Boolean = try {
        val challenge = "wrtpulse-key-check".toByteArray()
        val signature = kp.getSignature(challenge)
        if (signature == null) true else {
            val verifier = kp.verifier
            verifier.update(challenge)
            verifier.verify(signature)
        }
    } catch (_: Exception) {
        true
    }

    private fun writeOpenSsh(kp: KeyPair): ByteArray? {
        val out = WipedBuffer()
        return try {
            kp.writeOpenSSHv1PrivateKey(out, null)
            out.toByteArray().takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        } finally {
            out.wipe()
        }
    }

    /** RSA and ECDSA in bits; JSch reports Ed25519 in bytes. */
    private fun bits(kp: KeyPair, type: String): Int = when (type) {
        "ssh-ed25519" -> 256
        else -> runCatching { kp.keySize }.getOrDefault(0)
    }

    private fun utf8(chars: CharArray): ByteArray {
        val buffer = Charsets.UTF_8.encode(CharBuffer.wrap(chars))
        val out = ByteArray(buffer.remaining())
        buffer.get(out)
        if (buffer.hasArray()) buffer.array().fill(0)
        return out
    }

    private fun formatOf(first: String): Format = when {
        first.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----") -> Format.OPENSSH
        first.startsWith("-----BEGIN RSA PRIVATE KEY-----") ||
            first.startsWith("-----BEGIN EC PRIVATE KEY-----") ||
            first.startsWith("-----BEGIN DSA PRIVATE KEY-----") -> Format.PEM
        first.startsWith("-----BEGIN PRIVATE KEY-----") ||
            first.startsWith("-----BEGIN ENCRYPTED PRIVATE KEY-----") -> Format.PKCS8
        first.startsWith("PuTTY-User-Key-File-") -> Format.PUTTY
        first.startsWith("---- BEGIN SSH2 ENCRYPTED PRIVATE KEY ----") -> Format.SSHCOM
        first.startsWith("---- BEGIN SSH2 PUBLIC KEY ----") ||
            first.startsWith("-----BEGIN PUBLIC KEY-----") ||
            first.startsWith("-----BEGIN OPENSSH PUBLIC KEY-----") ||
            Commands.parsePublicKey(first) != null -> Format.PUBLIC
        else -> Format.OTHER
    }

    private fun unknownReason(text: ByteArray): String =
        if (looksFlattened(text)) FLATTENED
        else "That isn't a private key WrtPulse can read. It reads OpenSSH, PEM, PKCS#8 and PuTTY (.ppk) keys."

    private fun cantRead(format: Format, text: ByteArray): String =
        if (looksFlattened(text)) FLATTENED
        else "WrtPulse can't read this ${if (format.label.isEmpty()) "" else format.label + " "}key. It may be a " +
            "kind it doesn't sign in with, like DSA or a security-key handle (-sk), or a damaged copy."

    private fun wrongPassphrase(format: Format): String = when (format) {
        Format.PKCS8 ->
            "That passphrase didn't unlock it. If it is right, the key uses an older PKCS#8 cipher WrtPulse " +
                "can't read; `ssh-keygen -p -f <file>` rewrites it in OpenSSH form."
        else -> "That passphrase didn't unlock it."
    }

    private const val FLATTENED =
        "Its line breaks were lost on the way here, so it can't be read. Choose the file instead."

    /** A key header with the body on the same line: the paste lost its line breaks. */
    private fun looksFlattened(text: ByteArray): Boolean {
        val lines = text.count { it == NL }
        val first = firstLine(text)
        return lines <= 1 && text.size > 100 && (first.contains("BEGIN") || first.startsWith("PuTTY-User-Key-File-"))
    }

    /** The first line, as text. Only kept when it is a header a key file opens with. */
    private fun firstLine(text: ByteArray): String {
        var end = 0
        while (end < text.size && end < 200 && text[end] != NL) end++
        return String(text, 0, end, Charsets.US_ASCII)
    }

    /**
     * Line ends to \n, blanks around each line gone, blank lines at either end dropped; blank
     * lines inside stay, since an encrypted PEM needs the one after its headers. A paste from a
     * note or a mail is indented or padded often enough to matter, and JSch reads neither.
     * Works on bytes, so the copy can be wiped.
     */
    internal fun normalize(input: ByteArray): ByteArray {
        val out = ByteArray(input.size + 1)
        var n = 0
        var i = 0
        while (i < input.size) {
            var end = i
            while (end < input.size && input[end] != NL) end++
            var a = i
            var b = end
            while (a < b && blank(input[a])) a++
            while (b > a && blank(input[b - 1])) b--
            if (b > a || n > 0) {
                System.arraycopy(input, a, out, n, b - a)
                n += b - a
                out[n++] = NL
            }
            i = end + 1
        }
        while (n >= 2 && out[n - 1] == NL && out[n - 2] == NL) n--
        val result = out.copyOf(n)
        out.fill(0)
        return result
    }

    private fun blank(b: Byte): Boolean = b == ' '.code.toByte() || b == '\t'.code.toByte() || b == '\r'.code.toByte()

    /** JSch writes into an OutputStream; this one can be wiped after. */
    private class WipedBuffer : ByteArrayOutputStream(4096) {
        fun wipe() {
            buf.fill(0)
            reset()
        }
    }
}
