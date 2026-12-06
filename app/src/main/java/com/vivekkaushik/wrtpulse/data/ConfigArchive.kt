package com.vivekkaushik.wrtpulse.data

import androidx.annotation.StringRes
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import java.io.File
import java.util.Base64

/**
 * The router's config archive, on its way to the phone.
 *
 * `sysupgrade -b` writes it to the router's RAM; it comes back base64 (or hex) over the exec
 * channel rather than over SFTP — a config backup is tens of kilobytes, and a backup that only
 * exists on the device about to be reflashed is not a backup at all. Shared by the firmware
 * gate and the backup screen, so there is exactly one way an archive is pulled and named.
 */
object ConfigArchive {

    sealed interface Pull {
        data class Done(val file: File) : Pull
        /** A clause, lower-case first, for a store to put after "Failed: " or into a sentence of its own. */
        data class Failed(val why: UiText) : Pull
    }

    /**
     * Where a pull is. Typed rather than words, because the firmware gate lights its first step
     * only while the archive is being written (#18 kept that as it was).
     */
    enum class Step(@param:StringRes val label: Int) {
        Writing(R.string.backup_progress_writing),
        Reading(R.string.backup_progress_reading),
    }

    /** "Backed up 24 kB to wrtpulse-….tar.gz": what every screen that takes a backup says after one. */
    fun backedUp(file: File): UiText = UiText.res(R.string.backup_done_backed_up, file.length() / 1024, file.name)

    /** The exec channel buffers the whole reply, so an unreasonable archive is refused. */
    const val MAX_BACKUP_BYTES = 2L * 1024 * 1024

    private val NAME = Regex("^wrtpulse-(.+)-(\\d{9,11})\\.tar\\.gz$")

    /**
     * The OpenWrt version an archive was taken from, alongside it.
     *
     * A sysupgrade backup carries `/etc/config`, `/etc/dropbear` and friends — it does NOT
     * carry `/etc/openwrt_release`, so the version cannot be read back out of the file. The
     * app knows it at capture time, so it writes it down then; archives taken before this
     * simply have none, which is the truth about them.
     */
    fun releaseFile(archive: File): File = File(archive.parentFile, archive.name + ".release")

    fun releaseOf(archive: File): String? =
        releaseFile(archive).takeIf { it.isFile }?.let { runCatching { it.readText().trim() }.getOrNull() }
            ?.ifBlank { null }

    suspend fun pull(
        session: RouterSession,
        directory: File,
        /** What `ubus call system board` said when this was taken, if the caller knows. */
        release: String? = null,
        onProgress: (Step) -> Unit = {},
    ): Pull = try {
        onProgress(Step.Writing)
        val made = session.exec(Commands.BACKUP_CREATE, timeoutMs = 120_000)
        val size = Parsers.byteCount(made.stdout)
        when {
            !made.ok || size == null || size <= 0 ->
                Pull.Failed(UiText.res(R.string.backup_pull_empty))
            size > MAX_BACKUP_BYTES ->
                Pull.Failed(UiText.res(R.string.backup_pull_too_large, size / 1024))
            else -> {
                onProgress(Step.Reading)
                val encoded = session.exec(Commands.BACKUP_READ, timeoutMs = 180_000)
                val bytes = decodeArchive(encoded.stdout)
                if (encoded.stdout.trim() == "none" || encoded.stdout.isBlank()) {
                    Pull.Failed(UiText.res(R.string.backup_pull_no_encoder))
                } else if (bytes == null || bytes.size.toLong() != size) {
                    Pull.Failed(UiText.plural(R.plurals.backup_pull_not_intact, size.toInt(), size, bytes?.size ?: 0))
                } else {
                    directory.mkdirs()
                    val file = File(directory, fileName(tag(session.target)))
                    file.writeBytes(bytes)
                    release?.takeIf { it.isNotBlank() }
                        ?.let { runCatching { releaseFile(file).writeText(it) } }
                    runCatching { session.exec(Commands.BACKUP_CLEANUP, timeoutMs = 15_000) }
                    Pull.Done(file)
                }
            }
        }
    } catch (e: SshException) {
        Pull.Failed(if (e.message == null) UiText.res(R.string.backup_pull_connection_lost) else e.uiText())
    }

    /** The host as a filename can carry it. */
    fun safeHost(host: String): String = host.replace(Regex("[^A-Za-z0-9.-]"), "_")

    /**
     * Which router an archive is filed under: the saved router's identity, so two routers
     * that share an address keep separate backups. A router saved before identities existed
     * carries "host:port" as its identity and its archives were named by host alone, so it
     * keeps that name and finds what it already took.
     */
    fun tag(target: SshTarget): String {
        val identity = target.identity ?: return safeHost(target.host)
        // A legacy identity is the address the row had when identities arrived, "host:port",
        // and its archives are named by that host. The row can move — a subnet change, a mesh
        // join — and the identity stays, so the name comes from the identity, not the address.
        LEGACY.matchEntire(identity)?.let { return safeHost(it.groupValues[1]) }
        return safeHost(identity)
    }

    private val LEGACY = Regex("^([A-Za-z0-9.\\-]+):(\\d+)$")

    /** `wrtpulse-<tag>-<epoch>.tar.gz`, [tag] being what [tag] returns. */
    fun fileName(tag: String, epochSeconds: Long = System.currentTimeMillis() / 1000): String =
        "wrtpulse-${safeHost(tag)}-$epochSeconds.tar.gz"

    /** The tag and time out of a name [fileName] made; null for any other file. */
    fun parseName(name: String): Pair<String, Long>? {
        val m = NAME.matchEntire(name) ?: return null
        val epoch = m.groupValues[2].toLongOrNull() ?: return null
        return m.groupValues[1] to epoch
    }

    /**
     * The archive as [Commands.BACKUP_READ] sent it. Its first line names the encoding,
     * because which one the router could offer is not knowable in advance.
     */
    fun decodeArchive(text: String): ByteArray? {
        val body = text.trim()
        val marker = body.lineSequence().firstOrNull()?.trim()
        val payload = body.substringAfter('\n', "")
        return when (marker) {
            // base64 arrives wrapped at 76 columns, so the MIME decoder — the strict one
            // rejects the newlines outright.
            "b64" -> runCatching { Base64.getMimeDecoder().decode(payload.trim()) }.getOrNull()
            "hex" -> decodeHex(payload)
            else -> null
        }
    }

    /**
     * `od -An -tx1` output, once the spaces and newlines are gone. Rejects anything that is
     * not a whole number of hex bytes rather than returning a half-decoded archive — a
     * corrupt backup that looks like a backup is worse than none.
     */
    fun decodeHex(text: String): ByteArray? {
        val clean = text.filterNot { it.isWhitespace() }
        if (clean.isEmpty() || clean.length % 2 != 0) return null
        if (!clean.all { it.isDigit() || it in "abcdefABCDEF" }) return null
        return ByteArray(clean.length / 2) { i ->
            ((Character.digit(clean[i * 2], 16) shl 4) or
                Character.digit(clean[i * 2 + 1], 16)).toByte()
        }
    }
}
