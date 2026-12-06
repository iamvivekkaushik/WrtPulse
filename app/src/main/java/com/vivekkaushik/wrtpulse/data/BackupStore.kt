package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.BoardInfo
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.TarArchive
import com.vivekkaushik.wrtpulse.ops.TarEntry
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import java.io.File
import java.security.MessageDigest

/** A config archive kept on the phone, in the app's private storage. */
data class LocalBackup(
    val file: File,
    /** Which router it was pulled from, as the filename carries it — see [ConfigArchive.tag]. */
    val tag: String,
    val createdEpoch: Long,
    val bytes: Long,
    /** `option hostname` inside the archive — what the row shows, since addresses move. */
    val hostname: String? = null,
    /** `DISTRIB_RELEASE` inside the archive: which OpenWrt wrote it. */
    val release: String? = null,
) {
    val name: String get() = file.name
}

/**
 * An archive the user wants to put back. Judged on the phone before the router sees it, and
 * by the router before anything is unpacked. Immutable: every step returns a new one.
 */
data class RestoreCandidate(
    /** Where it came from — a picked file's name, or a local backup's. */
    val source: String,
    val bytes: ByteArray,
    val sha256: String,
    val entries: List<TarEntry>,
    /** `option hostname` inside etc/config/system, when the archive has one. */
    val hostname: String?,
    /** The LAN address inside etc/config/network, when the archive has one. */
    val lanAddress: String?,
    /** Set once the router has the bytes and its hash matches [sha256]. */
    val onRouter: Boolean = false,
    /** What the router's own tar found in the file; null before it looked. */
    val routerListing: List<String>? = null,
    /** tar's complaint as it printed it, or its exit code, when it could not read the file. */
    val routerRefusal: UiText? = null,
) {
    val fileCount: Int get() = entries.count { !it.isDirectory }

    /** dropbear's host key is part of a backup; restoring one from elsewhere changes it. */
    val carriesHostKey: Boolean
        get() = entries.any { it.name.startsWith("etc/dropbear/") && it.name.contains("host_key") }
}

/** [BackupStore.judge]'s answer: the opened archive, or the reason it must not be restored. */
sealed interface Judgement {
    data class Ok(val tar: TarArchive) : Judgement
    /** A clause, lower-case first: shown after "Failed: " and after "refused — ". */
    data class Refused(val why: UiText) : Judgement
}

/**
 * Backup & restore, as a set of reads with one write at the end.
 *
 * A backup is `sysupgrade -b` pulled onto the phone (see [ConfigArchive]). A restore goes
 * the other way through three gates — the phone reads the archive, the router hashes what
 * arrived, the router's own tar lists it — and only then does [restore] unpack it over / and
 * reboot. [restoreBlock] is what stands in front of that: if any gate is unmet there is no
 * button.
 */
class BackupStore(private val session: RouterSession, private val directory: File) {

    var board by mutableStateOf<BoardInfo?>(null); private set

    /** What `sysupgrade -l` says a backup carries. */
    var files by mutableStateOf<List<String>>(emptyList()); private set

    /** The user's extra paths — `/etc/sysupgrade.conf`, which "Edit list" writes. */
    var includeList by mutableStateOf<List<String>>(emptyList()); private set

    /**
     * Snapshot before every Apply. Held here so the stores' hook can read it; persisted by
     * the app in its preferences, because a store is rebuilt on every router switch.
     */
    var autoBackup by mutableStateOf(false)

    /** The safety snapshot taken just before a restore, when one was. */
    var restoreSnapshot by mutableStateOf<File?>(null); private set

    /** Free RAM in /tmp, which is where a restore archive has to sit. */
    var tmpFreeKb by mutableStateOf<Long?>(null); private set

    /** Archives on this phone, newest first — this router's and other routers' alike. */
    var local by mutableStateOf<List<LocalBackup>>(emptyList()); private set

    var candidate by mutableStateOf<RestoreCandidate?>(null); private set

    var loaded by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<UiText?>(null); private set

    /** A line describing whatever long operation is running, for the screen to show. */
    var progress by mutableStateOf<UiText?>(null); private set

    /** What `sysupgrade -r` printed, kept when it refused so the user can read why. */
    var restoreOutput by mutableStateOf<String?>(null); private set

    /** Set once the archive is unpacked and the reboot sent; the session dies after this. */
    var restoring by mutableStateOf(false); private set

    val host: String get() = session.target.host

    /** What this router's archives are filed under: its identity, not its address. */
    val tag: String get() = ConfigArchive.tag(session.target)

    /** The newest archive taken from THIS router, which is what the System row reports. */
    val lastBackup: LocalBackup? get() = local.firstOrNull { it.tag == tag }

    /** Cheap: a directory listing. Called on entry and after anything that changes it. */
    fun refreshLocal() {
        local = (directory.listFiles() ?: emptyArray())
            .mapNotNull { f ->
                ConfigArchive.parseName(f.name)?.let { (h, t) ->
                    LocalBackup(
                        file = f,
                        tag = h,
                        createdEpoch = t,
                        bytes = f.length(),
                        hostname = hostnameIn(f),
                        // Not in the archive — written beside it when the backup was taken.
                        release = ConfigArchive.releaseOf(f),
                    )
                }
            }
            .sortedByDescending { it.createdEpoch }
    }

    /**
     * The archive's own hostname and release — what each row names it by, since the address
     * it was taken from can move. A few tens of kB to unpack, so it is read on the spot.
     */
    private fun hostnameIn(file: File): String? = runCatching {
        TarArchive.open(file.readBytes())?.readText("etc/config/system")
            ?.let { Parsers.uciFileOption(it, "system", null, "hostname") }
    }.getOrNull()

    /** The last import this screen refused, shown as a row the way design 38 draws it. */
    var refusedImport by mutableStateOf<Pair<String, UiText>?>(null); private set

    suspend fun load() {
        refreshLocal()
        loading = true
        try {
            val out = session.exec(Commands.BACKUP_INFO, timeoutMs = 30_000)
            val sections = Parsers.sections(out.stdout)
            board = runCatching { Parsers.board(sections["board"].orEmpty()) }.getOrNull()
            files = Parsers.backupFileList(sections["files"].orEmpty())
            includeList = Parsers.sysupgradeConf(sections["conf"].orEmpty())
            tmpFreeKb = Parsers.overlayAvailKb(sections["tmp"].orEmpty())
            error = null
            loaded = true
        } catch (e: SshException) {
            error = UiText.res(R.string.backup_error_load, e.uiText())
        } finally {
            loading = false
        }
    }

    suspend fun backUp(): Outcome {
        busy = true
        return try {
            when (val pulled = ConfigArchive.pull(session, directory, board?.release) { progress = UiText.res(it.label) }) {
                is ConfigArchive.Pull.Done -> {
                    refreshLocal()
                    Outcome.done(ConfigArchive.backedUp(pulled.file))
                }
                is ConfigArchive.Pull.Failed -> failed(pulled.why)
            }
        } finally {
            busy = false
            progress = null
        }
    }

    /**
     * Adds a path to what a backup carries. Written on the spot — it is a text file with no
     * service behind it — with the command shown on screen, and `sysupgrade -l` re-read so
     * the file count is the router's answer, not an assumption.
     */
    suspend fun addIncludePath(path: String): Outcome {
        val clean = path.trim()
        if (!Commands.safeBackupPath(clean)) return failed(UiText.res(R.string.backup_path_unsafe))
        if (clean in includeList) return Outcome.notSent(UiText.res(R.string.backup_path_already))
        return writeIncludes(
            includeList + clean,
            UiText.res(R.string.backup_title_path_added, clean),
            UiText.res(R.string.backup_done_path_added, clean),
        )
    }

    suspend fun removeIncludePath(path: String): Outcome =
        writeIncludes(
            includeList - path,
            UiText.res(R.string.backup_title_path_removed, path),
            UiText.res(R.string.backup_done_path_removed, path),
        )

    private suspend fun writeIncludes(paths: List<String>, title: UiText, done: UiText): Outcome =
        session.journal.action(
            JournalArea.System, UiText.res(R.string.backup_journal_screen), title,
            listOf(Commands.writeSysupgradeConf(paths)),
        ) { writeIncludesRun(paths, done) }

    private suspend fun writeIncludesRun(paths: List<String>, done: UiText): Outcome {
        busy = true
        return try {
            val out = session.exec(Commands.writeSysupgradeConf(paths), timeoutMs = 30_000)
            if (!out.ok || !out.stdout.contains("written")) {
                failed(UiText.res(R.string.backup_path_not_written, Commands.SYSUPGRADE_CONF))
            } else {
                includeList = paths
                files = Parsers.backupFileList(out.stdout.substringAfter("written").trim())
                Outcome.done(done)
            }
        } catch (e: SshException) {
            failed(e)
        } finally {
            busy = false
        }
    }

    /**
     * The before-Apply hook. Pulls a fresh archive, then keeps only the newest
     * [AUTO_KEEP] for this router so the phone does not fill up. Throws on failure —
     * the stores treat that as "do not apply", which is the point.
     */
    suspend fun autoSnapshot(text: (UiText) -> String) {
        if (!autoBackup) return
        when (val pulled = ConfigArchive.pull(session, directory, board?.release) { progress = UiText.res(it.label) }) {
            is ConfigArchive.Pull.Done -> {
                refreshLocal()
                prune(local.filter { it.tag == tag }.map { it.file }, AUTO_KEEP).forEach {
                    runCatching { ConfigArchive.releaseFile(it).delete() }
                    it.delete()
                }
                refreshLocal()
                progress = null
            }
            is ConfigArchive.Pull.Failed -> {
                progress = null
                // The stores catch SshException and refuse to apply; the message is the why, in
                // the language shown (#18: [text] is the app's resolver — this store has no Context).
                throw SshException.CommandFailed("sysupgrade -b", 1, text(pulled.why))
            }
        }
    }

    fun delete(backup: LocalBackup): Outcome {
        runCatching { ConfigArchive.releaseFile(backup.file).delete() }
        val gone = backup.file.delete()
        refreshLocal()
        return if (gone) Outcome.done(UiText.res(R.string.backup_done_deleted, backup.name))
        else failed(UiText.res(R.string.backup_delete_failed, backup.name))
    }

    /** Judges bytes from anywhere on the phone. Nothing here touches the router. */
    fun stage(source: String, bytes: ByteArray): Outcome {
        val tar = when (val verdict = judge(bytes)) {
            is Judgement.Refused -> {
                // Design 38 shows a refused import as a row in the list, with the reason.
                refusedImport = source to verdict.why
                return failed(verdict.why)
            }
            is Judgement.Ok -> verdict.tar
        }
        refusedImport = null
        candidate = RestoreCandidate(
            source = source,
            bytes = bytes,
            sha256 = sha256(bytes),
            entries = tar.entries,
            hostname = tar.readText("etc/config/system")
                ?.let { Parsers.uciFileOption(it, "system", null, "hostname") },
            // `ipaddr '192.168.0.1/24'` is a legal spelling; the address alone is what a saved
            // row and a reconnect want.
            lanAddress = tar.readText("etc/config/network")
                ?.let { Parsers.uciFileOption(it, "interface", "lan", "ipaddr") }?.substringBefore('/'),
        )
        restoreOutput = null
        val count = tar.entries.count { !it.isDirectory }
        return Outcome.done(UiText.plural(R.plurals.backup_done_ready, count, count, bytes.size / 1024))
    }

    fun stageLocal(backup: LocalBackup): Outcome =
        runCatching { backup.file.readBytes() }.getOrNull()?.let { stage(backup.name, it) }
            ?: failed(UiText.res(R.string.backup_read_failed, backup.name))

    /** Forgets the candidate, and takes the copy off the router if one got there. */
    suspend fun discard(): Outcome {
        val c = candidate ?: return Outcome.notSent(UiText.res(R.string.backup_nothing_staged))
        candidate = null
        restoreOutput = null
        if (c.onRouter) runCatching { session.exec(Commands.RESTORE_CLEANUP, timeoutMs = 15_000) }
        return Outcome.done(UiText.res(R.string.backup_done_discarded, c.source))
    }

    /** Sends the archive up and has the router judge it: its hash first, then its own tar. */
    suspend fun upload(): Outcome {
        // Failed, not refused: Network › Mesh › Leave reads any failure here as "forget anyway".
        val c = candidate ?: return failed(UiText.res(R.string.backup_upload_nothing_staged))
        val needKb = c.bytes.size / 1024
        tmpFreeKb?.let { free ->
            if (needKb > free) return failed(UiText.res(R.string.backup_upload_no_room, needKb, free))
        }
        busy = true
        progress = UiText.res(R.string.backup_progress_sending, needKb)
        return try {
            val got = session.execWithInput(Commands.RESTORE_RECEIVE, c.bytes, timeoutMs = 180_000)
            val size = Parsers.byteCount(got.stdout)
            if (!got.ok || size != c.bytes.size.toLong()) {
                runCatching { session.exec(Commands.RESTORE_CLEANUP, timeoutMs = 15_000) }
                return failed(UiText.plural(R.plurals.common_received_bytes, c.bytes.size, size ?: 0, c.bytes.size))
            }
            progress = UiText.res(R.string.backup_progress_hash)
            val sha = Parsers.sha256(session.exec(Commands.RESTORE_SHA256, timeoutMs = 60_000).stdout)
            if (sha != c.sha256) {
                runCatching { session.exec(Commands.RESTORE_CLEANUP, timeoutMs = 15_000) }
                return failed(UiText.res(R.string.common_hash_mismatch))
            }
            progress = UiText.res(R.string.backup_progress_listing)
            val listed = session.exec(Commands.RESTORE_LIST, timeoutMs = 60_000)
            val listing = Parsers.tarListing(listed.stdout + "\n" + listed.stderr)
            val refusal = listing.exceptionOrNull()?.message?.let(UiText::verbatim)
                ?: if (!listed.ok) UiText.res(R.string.backup_tar_exited, listed.exitCode) else null
            candidate = c.copy(
                onRouter = true,
                routerListing = listing.getOrNull()?.takeIf { refusal == null },
                routerRefusal = refusal,
            )
            if (refusal != null) {
                failed(UiText.res(R.string.backup_upload_tar_refused))
            } else {
                val members = listing.getOrNull()?.size ?: 0
                Outcome.done(UiText.plural(R.plurals.backup_done_uploaded, members))
            }
        } catch (e: SshException) {
            failed(e)
        } finally {
            busy = false
            progress = null
        }
    }

    /** The journal entry (#25) of the restore, opened just before the unpack. */
    private var journal: JournalHandle? = null

    /** The only write: unpack over /, then reboot. Refused unless every gate is met. */
    suspend fun restore(): Outcome = restoreRun().also { outcome ->
        journal?.judge(outcome)
        journal = null
    }

    private suspend fun restoreRun(): Outcome {
        val c = candidate ?: return failed(UiText.res(R.string.backup_upload_nothing_staged))
        restoreBlock(c)?.let { return failed(it) }
        busy = true
        // Screen 39: the current config goes to the phone BEFORE anything is overwritten.
        // If that cannot be done, the restore does not run — a restore with no way back is
        // the one thing this screen promises never to do.
        progress = UiText.res(R.string.backup_progress_saving_first)
        when (val snap = ConfigArchive.pull(session, directory, board?.release) { progress = UiText.res(it.label) }) {
            is ConfigArchive.Pull.Done -> { restoreSnapshot = snap.file; refreshLocal() }
            is ConfigArchive.Pull.Failed -> {
                busy = false
                progress = null
                return failed(UiText.res(R.string.backup_restore_snapshot_failed, snap.why))
            }
        }
        progress = UiText.res(R.string.backup_progress_unpacking)
        journal = session.journal?.begin(
            JournalArea.System, UiText.res(R.string.backup_journal_screen), UiText.res(R.string.backup_title_restore, c.source),
            commands = listOf(Commands.RESTORE_APPLY, Commands.REBOOT),
        ).closeOnCancel()
        return try {
            val out = try {
                session.exec(Commands.RESTORE_APPLY, timeoutMs = 120_000)
            } catch (e: SshException) {
                return Outcome.failed(
                    UiText.res(R.string.backup_restore_lost, e.uiText()),
                    (e as? SshException.CommandFailed)?.exitCode,
                )
            }
            val text = (out.stdout.trim() + "\n" + out.stderr.trim()).trim()
            restoreOutput = text.ifBlank { null }
            if (!out.ok) {
                Outcome.failed(UiText.res(R.string.backup_restore_exited, out.exitCode), out.exitCode)
            } else {
                progress = UiText.res(R.string.backup_progress_rebooting)
                // Like the dashboard's reboot: the link can die before the reply lands. A leave
                // before it was sent is passed on, so the entry doesn't say a reboot is under way.
                runCatchingUnlessCancelled { session.exec(Commands.REBOOT, timeoutMs = 10_000) }
                restoring = true
                Outcome.done(UiText.res(R.string.backup_done_restoring))
            }
        } finally {
            busy = false
            progress = null
        }
    }

    companion object {

        /** Big enough for any config backup, small enough to hold in memory twice over. */
        const val MAX_RESTORE_BYTES = 8L * 1024 * 1024

        /** Auto-snapshots kept per router; older ones go so the phone does not fill up. */
        const val AUTO_KEEP = 5

        /**
         * The files to delete so that only the newest [keep] remain. Sorted by the time in
         * the name, not the filesystem's — the filesystem's can be wrong after a restore of
         * the phone.
         */
        fun prune(files: List<File>, keep: Int): List<File> = files
            .mapNotNull { f -> ConfigArchive.parseName(f.name)?.let { (_, t) -> t to f } }
            .sortedByDescending { it.first }
            .drop(keep)
            .map { it.second }

        /** "Failed: <why>", the one way this store says it did not get there. */
        private fun failed(why: UiText) = Outcome.failed(UiText.res(R.string.common_failed, why))

        /** A transport failure, with the router's exit code when it gave one. */
        private fun failed(e: SshException) =
            Outcome.failed(UiText.res(R.string.common_failed, e.uiText()), (e as? SshException.CommandFailed)?.exitCode)

        /** Why these bytes must not go near the router, or the opened archive. */
        fun judge(bytes: ByteArray): Judgement = when {
            bytes.isEmpty() -> Judgement.Refused(UiText.res(R.string.backup_judge_empty))
            bytes.size > MAX_RESTORE_BYTES -> Judgement.Refused(
                UiText.res(R.string.backup_judge_too_big, bytes.size / 1024 / 1024)
            )
            !TarArchive.isGzip(bytes) -> Judgement.Refused(UiText.res(R.string.backup_judge_not_gzip))
            else -> {
                val tar = TarArchive.open(bytes)
                when {
                    tar == null -> Judgement.Refused(UiText.res(R.string.backup_judge_not_tar))
                    tar.unsafePaths.isNotEmpty() -> Judgement.Refused(
                        UiText.res(R.string.backup_judge_climbs, tar.unsafePaths.first())
                    )
                    !tar.looksLikeOpenWrtConfig -> Judgement.Refused(UiText.res(R.string.backup_judge_not_openwrt))
                    else -> Judgement.Ok(tar)
                }
            }
        }

        /**
         * The first gate that is not met, or null when the restore may be offered. Ordered
         * the way the user works through them, so the screen names the next thing to do.
         */
        fun restoreBlock(candidate: RestoreCandidate?): UiText? = when {
            candidate == null -> UiText.res(R.string.backup_block_choose)
            !candidate.onRouter -> UiText.res(R.string.backup_block_send)
            candidate.routerRefusal != null -> UiText.res(R.string.backup_block_tar_refused, candidate.routerRefusal)
            candidate.routerListing.isNullOrEmpty() -> UiText.res(R.string.backup_block_tar_empty)
            else -> null
        }

        /**
         * What the user has to read before the last button. None of these block: they are
         * consequences of a choice that is legitimately theirs to make.
         */
        fun restoreWarnings(candidate: RestoreCandidate, board: BoardInfo?, currentHost: String): List<UiText> =
            buildList {
                val here = board?.hostname?.ifBlank { null }
                val there = candidate.hostname
                if (there != null && here != null && there != here) {
                    add(UiText.res(R.string.backup_warn_other_router, there, here))
                }
                val lan = candidate.lanAddress
                if (lan != null && isIpv4(currentHost) && lan != currentHost) {
                    add(UiText.res(R.string.backup_warn_lan, lan, currentHost))
                }
                if (candidate.carriesHostKey && (there == null || here == null || there != here)) {
                    add(UiText.res(R.string.backup_warn_host_key))
                }
                add(UiText.res(R.string.backup_warn_replaces))
                add(UiText.res(R.string.backup_warn_reboots))
            }

        /** "just now", "12 min ago", "3 h ago", "6 d ago" — the System row's subtitle. */
        fun ageLabel(epochSeconds: Long, nowSeconds: Long = System.currentTimeMillis() / 1000): UiText {
            val s = (nowSeconds - epochSeconds).coerceAtLeast(0)
            return when {
                s < 60 -> UiText.res(R.string.backup_age_just_now)
                s < 3_600 -> UiText.plural(R.plurals.common_age_min, (s / 60).toInt())
                s < 86_400 -> UiText.plural(R.plurals.common_age_h, (s / 3_600).toInt())
                else -> UiText.plural(R.plurals.common_age_d, (s / 86_400).toInt())
            }
        }

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        private fun isIpv4(s: String) = IPV4.matches(s)
    }
}
