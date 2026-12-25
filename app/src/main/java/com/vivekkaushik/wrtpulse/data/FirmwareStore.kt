package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.BoardInfo
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.FirmwareStatus
import com.vivekkaushik.wrtpulse.ops.ImageCheck
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.UpgradeCheck
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import java.io.File

/**
 * The firmware upgrade path, as a set of gates rather than a wizard.
 *
 * Everything up to and including `sysupgrade -T` is a read: the app asks the upgrade server
 * what it would build, pulls the config archive off the router, fetches the image and lets
 * sysupgrade itself judge whether the file belongs on this device. Only [flash] writes, and
 * [flashBlock] is what stands in front of it — if any gate is unmet there is no button.
 */
class FirmwareStore(private val session: RouterSession) {

    var status by mutableStateOf(FirmwareStatus()); private set
    var board by mutableStateOf<BoardInfo?>(null); private set
    var check by mutableStateOf<UpgradeCheck?>(null); private set

    /** owut's own reasoning, fetched only when its verdict is not the safe one. */
    var checkDetail by mutableStateOf<String?>(null); private set

    var image by mutableStateOf<ImageCheck?>(null); private set

    /** Where the config archive landed on the phone, once it is off the router. */
    var backupFile by mutableStateOf<File?>(null); private set
    var backupWaived by mutableStateOf(false); private set

    /** Keeping settings is the default because wiping them also moves the router. */
    var keepSettings by mutableStateOf(true)

    var loaded by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<UiText?>(null); private set

    /** The running step's line, and the gates it lights. */
    private var line by mutableStateOf<Pair<UiText, Set<Int>>?>(null)

    /** A line describing whatever long operation is running, for the screen to show. */
    val progress: UiText? get() = line?.first

    /**
     * Which gates (1–3) the running step shows as RUNNING. Before #18 the screen read this off
     * the line's English words ("archive", "server", "ownload", "Sending"); each step now says
     * it, with the same answers — including two the words gave by accident and #18 kept:
     * gate 1 runs only while the archive is written, not while it is read back, and the
     * build-and-download step lights gate 2 as well as gate 3.
     */
    val progressGates: Set<Int> get() = line?.second.orEmpty()

    private fun say(text: UiText, vararg gates: Int) {
        line = text to gates.toSet()
    }

    private fun sayArchive(step: ConfigArchive.Step) {
        if (step == ConfigArchive.Step.Writing) say(UiText.res(step.label), 1) else say(UiText.res(step.label))
    }

    // ---- gate 3's progress bar (design screen 40) ----

    /** owut's own last line while it builds and fetches — shown as written. */
    var downloadLine by mutableStateOf<String?>(null); private set

    /** 0..1 when owut said enough to know; null means indeterminate, never a guess. */
    var downloadFraction by mutableStateOf<Float?>(null); private set

    /** done to total in bytes, when the line carried both. */
    var downloadBytes by mutableStateOf<Pair<Long, Long>?>(null); private set

    /** Set once sysupgrade has been launched; the session is expected to die after this. */
    var flashing by mutableStateOf(false); private set

    /**
     * Packages the user installed that the default image does not carry — what a plain
     * flash loses. Read alongside the upgrade check, because owut is what knows.
     */
    var userPackages by mutableStateOf<List<String>>(emptyList()); private set

    // ---- the reboot watch: screen 42 ----

    /** What was running when the flash was sent, for the before → after line. */
    var beforeBoard by mutableStateOf<BoardInfo?>(null); private set

    /** What answered when the router came back; null until it has. */
    var afterBoard by mutableStateOf<BoardInfo?>(null); private set

    /** One line per connection attempt, oldest first, the way screen 42 draws the log. */
    val watchLog = mutableStateListOf<UiText>()
    var watchElapsedS by mutableIntStateOf(0); private set

    /** How the watch ended: null while running, else one of the [WatchEnd] states. */
    var watchEnd by mutableStateOf<WatchEnd?>(null); private set

    /** Result of the post-flash reinstall, when one was run. */
    var reinstallOutput by mutableStateOf<String?>(null); private set

    val backupDone: Boolean get() = backupFile != null

    /** The address this session reaches the router on — what a wipe would move. */
    val host: String get() = session.target.host

    suspend fun load() {
        loading = true
        try {
            val out = session.exec(Commands.FIRMWARE, timeoutMs = 30_000)
            if (out.exitCode == -1) throw SshException.Disconnected()
            val sections = Parsers.sections(out.stdout)
            board = Parsers.board(sections["board"].orEmpty())
            status = Parsers.firmwareStatus(sections)
            // An image staged by an earlier visit is still an image; adopt it, but it has to
            // pass the dry run again before anything can be done with it.
            val staged = status.images.lastOrNull()
            if (image == null && staged != null) {
                image = ImageCheck(path = staged.first, sizeBytes = staged.second)
            }
            error = null
            loaded = true
        } catch (e: SshException) {
            error = UiText.res(R.string.firmware_error_load, e.uiText())
        } finally {
            loading = false
        }
    }

    /**
     * Asks the upgrade server what it would build. When its verdict is not the safe one the
     * verbose run follows, because "not safe" without the reason is not actionable.
     */
    suspend fun runCheck(): Outcome {
        if (status.tool != "owut") return failed(UiText.res(R.string.firmware_no_owut))
        busy = true
        say(UiText.res(R.string.firmware_progress_asking), 2)
        return try {
            val out = session.exec(Commands.UPGRADE_CHECK, timeoutMs = 180_000)
            val parsed = Parsers.upgradeCheck(out.stdout + "\n" + out.stderr)
            check = parsed
            // The names behind "N modified default packages": what a plain flash would lose.
            say(UiText.res(R.string.firmware_progress_packages))
            userPackages = runCatching {
                Parsers.userPackages(session.exec(Commands.USER_PACKAGES, timeoutMs = 120_000).stdout)
            }.getOrDefault(emptyList())
            checkDetail = if (!parsed.safe) {
                say(UiText.res(R.string.firmware_progress_why))
                runCatching {
                    session.exec(Commands.UPGRADE_CHECK_VERBOSE, timeoutMs = 180_000).stdout.trim()
                }.getOrNull()
            } else null
            error = null
            when {
                parsed.fields.isEmpty() -> failed(UiText.res(R.string.firmware_check_unreadable))
                // Not a failure: owut answered, and its answer is "no" — shown in its own words above.
                !parsed.safe -> Outcome.done(UiText.res(R.string.firmware_check_unsafe))
                // No newer release, but packages have moved — the server would rebuild THIS
                // version with current ones. Calling that "upgrade available" misreads it.
                parsed.sameVersion && parsed.hasWork ->
                    Outcome.done(
                        parsed.outdatedPackages?.let { UiText.plural(R.plurals.firmware_check_rebuild_outdated, it) }
                            ?: UiText.res(R.string.firmware_check_rebuild)
                    )
                parsed.hasWork -> Outcome.done(UiText.res(R.string.firmware_check_upgrade))
                else -> Outcome.done(UiText.res(R.string.firmware_check_current))
            }
        } catch (e: SshException) {
            failed(e)
        } finally {
            busy = false
            line = null
        }
    }

    /**
     * Pulls the config archive off the router and onto the phone — see [ConfigArchive] for
     * how. Here it is a gate: the flash is not offered until this has happened or been
     * waived out loud.
     */
    suspend fun backUp(directory: File): Outcome {
        busy = true
        return try {
            when (val pulled = ConfigArchive.pull(session, directory, board?.release, ::sayArchive)) {
                is ConfigArchive.Pull.Done -> {
                    backupFile = pulled.file
                    backupWaived = false
                    Outcome.done(ConfigArchive.backedUp(pulled.file))
                }
                is ConfigArchive.Pull.Failed -> failed(pulled.why)
            }
        } finally {
            busy = false
            line = null
        }
    }

    fun waiveBackup() {
        backupWaived = true
    }

    /**
     * Has the server build the image, then download and verify it — owut does all three
     * under `download`. What lands in /tmp is then re-read from the router rather than
     * guessed at from owut's output.
     */
    suspend fun downloadWithTool(): Outcome {
        if (status.tool != "owut") return failed(UiText.res(R.string.firmware_no_owut))
        // No point building an image owut has already said it would not stand behind.
        if (check?.safe == false) {
            return failed(UiText.res(R.string.firmware_download_unsafe))
        }
        busy = true
        say(UiText.res(R.string.firmware_progress_building), 2, 3)
        downloadLine = null
        downloadFraction = null
        downloadBytes = null
        return try {
            // Streamed rather than run to completion: a build-and-download takes minutes, and
            // a screen with a progress bar on it has to have something to put in the bar.
            // The exit code is lost this way, so what lands in /tmp is the verdict — which is
            // re-read below either way.
            val collected = StringBuilder()
            runCatching {
                session.streamLines(Commands.UPGRADE_DOWNLOAD).collect { line ->
                    collected.append(line).append('\n')
                    if (line.isNotBlank()) downloadLine = line.trim()
                    Parsers.downloadProgress(line)?.let { (fraction, bytes) ->
                        downloadFraction = fraction
                        bytes?.let { downloadBytes = it }
                    }
                }
            }
            load()
            // owut says where it put the file; trust that over the directory listing, and
            // fall back to whatever is staged only when it didn't say.
            val text = collected.toString().trim()
            val stated = Parsers.savedImagePath(text)?.takeIf { Commands.safeImagePath(it) }
            val staged = stated?.let { path ->
                path to (status.images.firstOrNull { it.first == path }?.second ?: 0L)
            } ?: status.images.lastOrNull()
            if (staged == null) {
                // owut's own last line, as it wrote it.
                val why = text.lines().lastOrNull { it.isNotBlank() }?.let { UiText.verbatim(it) }
                    ?: UiText.res(R.string.firmware_download_no_image)
                failed(why)
            } else {
                image = ImageCheck(path = staged.first, sizeBytes = staged.second.takeIf { it > 0 })
                val name = staged.first.substringAfterLast('/')
                Outcome.done(
                    staged.second.takeIf { it > 0 }
                        ?.let { UiText.res(R.string.firmware_done_downloaded_size, name, it / 1024 / 1024) }
                        ?: UiText.res(R.string.firmware_done_downloaded, name)
                )
            }
        } catch (e: SshException) {
            failed(e)
        } finally {
            busy = false
            line = null
            downloadFraction = null
        }
    }

    /** The path for a router with no upgrade tool: an image the user points at by URL. */
    suspend fun downloadFromUrl(url: String, expectedSha: String?): Outcome {
        if (!Commands.safeImageUrl(url)) return failed(UiText.res(R.string.firmware_url_bad))
        if (expectedSha != null && !Commands.safeSha256(expectedSha)) {
            return failed(UiText.res(R.string.firmware_sha_bad))
        }
        // Ask what it weighs before filling /tmp with a partial copy. A router without curl
        // cannot answer, and an unknown size is not treated as a reason to refuse.
        val advertised = runCatching {
            Parsers.byteCount(session.exec(Commands.urlContentLength(url), timeoutMs = 60_000).stdout)
        }.getOrNull()
        tooSmallToHold(advertised)?.let { return failed(it) }
        busy = true
        say(UiText.res(R.string.firmware_progress_downloading), 3)
        return try {
            val out = session.exec(Commands.downloadImage(url), timeoutMs = 900_000)
            val size = Parsers.byteCount(out.stdout)
            if (!out.ok || size == null || size <= 0) {
                failed(UiText.res(R.string.firmware_download_nothing))
            } else {
                say(UiText.res(R.string.firmware_progress_hashing))
                val sha = Parsers.sha256(
                    session.exec(Commands.imageSha256(Commands.MANUAL_IMAGE), timeoutMs = 120_000).stdout
                )
                if (expectedSha != null && !expectedSha.equals(sha, ignoreCase = true)) {
                    image = null
                    failed(UiText.res(R.string.firmware_sha_mismatch, sha.orEmpty()))
                } else {
                    image = ImageCheck(Commands.MANUAL_IMAGE, size, sha)
                    load()
                    Outcome.done(UiText.res(R.string.firmware_done_downloaded_mb, size / 1024 / 1024))
                }
            }
        } catch (e: SshException) {
            failed(e)
        } finally {
            busy = false
            line = null
        }
    }

    /**
     * An image picked on the phone, pushed to the router over stdin the way a restore
     * archive is. Judged by size before it goes — /tmp is RAM — and by `sysupgrade -T`
     * after, which is the check that knows whether it belongs on this board.
     */
    suspend fun uploadLocalImage(name: String, bytes: ByteArray): Outcome {
        if (!looksLikeImage(name)) {
            return failed(UiText.res(R.string.firmware_not_image, name))
        }
        if (bytes.isEmpty()) return failed(UiText.res(R.string.backup_judge_empty))
        tooSmallToHold(bytes.size.toLong())?.let { return failed(it) }
        busy = true
        say(UiText.res(R.string.firmware_progress_sending, bytes.size / 1024 / 1024), 3)
        return try {
            val got = session.execWithInput(Commands.LOCAL_IMAGE_RECEIVE, bytes, timeoutMs = 600_000)
            val size = Parsers.byteCount(got.stdout)
            if (!got.ok || size != bytes.size.toLong()) {
                runCatching { session.exec(Commands.discardImage(Commands.MANUAL_IMAGE), timeoutMs = 15_000) }
                return failed(UiText.plural(R.plurals.common_received_bytes, bytes.size, size ?: 0, bytes.size))
            }
            say(UiText.res(R.string.firmware_progress_hashing))
            val sha = Parsers.sha256(
                session.exec(Commands.imageSha256(Commands.MANUAL_IMAGE), timeoutMs = 120_000).stdout
            )
            if (sha != BackupStore.sha256(bytes)) {
                runCatching { session.exec(Commands.discardImage(Commands.MANUAL_IMAGE), timeoutMs = 15_000) }
                return failed(UiText.res(R.string.common_hash_mismatch))
            }
            image = ImageCheck(Commands.MANUAL_IMAGE, bytes.size.toLong(), sha)
            load()
            Outcome.done(UiText.res(R.string.firmware_done_uploaded, name, bytes.size / 1024 / 1024))
        } catch (e: SshException) {
            failed(e)
        } finally {
            busy = false
            line = null
        }
    }

    /** Removes the downloaded image from the router's RAM. */
    suspend fun discardImage(): Outcome {
        val target = image ?: return Outcome.notSent(UiText.res(R.string.firmware_nothing_to_discard))
        if (!Commands.safeImagePath(target.path)) return failed(UiText.res(R.string.firmware_path_unsupported))
        busy = true
        return try {
            session.exec(Commands.discardImage(target.path), timeoutMs = 30_000)
            image = null
            load()
            Outcome.done(UiText.res(R.string.backup_done_discarded, target.path.substringAfterLast('/')))
        } catch (e: SshException) {
            failed(e)
        } finally {
            busy = false
        }
    }

    /**
     * sysupgrade's own verdict on the file. Run even when owut has already verified the
     * download, because this is the check that reads the image's metadata and refuses one
     * built for a different device.
     */
    suspend fun dryRun(): Outcome {
        val target = image ?: return failed(UiText.res(R.string.firmware_nothing_downloaded))
        if (!Commands.safeImagePath(target.path)) return failed(UiText.res(R.string.firmware_path_unsupported))
        busy = true
        say(UiText.res(R.string.firmware_progress_testing))
        return try {
            val out = session.exec(Commands.imageTest(target.path), timeoutMs = 120_000)
            val text = (out.stdout.trim() + "\n" + out.stderr.trim()).trim()
            image = target.copy(testPassed = out.ok, testOutput = text)
            if (out.ok) Outcome.done(UiText.res(R.string.firmware_done_accepted))
            else Outcome.failed(UiText.res(R.string.common_failed, UiText.res(R.string.firmware_test_refused)), out.exitCode)
        } catch (e: SshException) {
            failed(e)
        } finally {
            busy = false
            line = null
        }
    }

    /**
     * The only write here. Detached on the router like the reboot command, because
     * sysupgrade takes the connection down with it — losing the link is the expected
     * outcome, not a failure to report.
     */
    suspend fun flash(): Outcome {
        val target = image ?: return failed(UiText.res(R.string.firmware_nothing_downloaded))
        flashBlock(backupDone, backupWaived, image, check?.safe)?.let { return failed(it) }
        val name = target.path.substringAfterLast('/')
        return session.journal.action(
            JournalArea.System, UiText.res(R.string.firmware_journal_screen),
            UiText.res(if (keepSettings) R.string.firmware_title_flash_kept else R.string.firmware_title_flash_wiped, name),
            listOf(Commands.flash(target.path, keepSettings)),
        ) { flashRun(target.path) }
    }

    private suspend fun flashRun(path: String): Outcome {
        busy = true
        beforeBoard = board
        watchLog.clear()
        watchEnd = null
        afterBoard = null
        return try {
            session.exec(Commands.flash(path, keepSettings), timeoutMs = 20_000)
            flashing = true
            Outcome.done(UiText.res(R.string.firmware_done_flashing))
        } catch (e: SshException) {
            if (e is SshException.Disconnected || e is SshException.Timeout) {
                flashing = true
                Outcome.done(UiText.res(R.string.firmware_done_flashing))
            } else {
                failed(e)
            }
        } finally {
            busy = false
        }
    }

    /**
     * Waits for the router to come back, then says what came back.
     *
     * Retries the connection until [BoardInfo] answers, logging each attempt with the
     * elapsed time, and gives up after [WATCH_LIMIT_S] without calling that a failure — the
     * router may still be flashing, and the one thing never to do then is power it off.
     * A changed or unknown host key ends the watch: that is the wiped-settings case, and the
     * router-list first-contact flow is where it continues.
     */
    suspend fun watchReboot() {
        if (watchEnd != null || !flashing) return
        val started = System.currentTimeMillis()
        // Nothing answers for the first while — sysupgrade is writing flash — so the first
        // attempt waits rather than burning a connect timeout on a router mid-write.
        delay(WATCH_FIRST_WAIT_MS)
        while (watchEnd == null) {
            val elapsed = ((System.currentTimeMillis() - started) / 1000).toInt()
            watchElapsedS = elapsed
            val host = session.target.host
            try {
                val out = session.exec(Commands.BOARD, timeoutMs = 8_000)
                val came = Parsers.board(out.stdout)
                afterBoard = came
                watchLog += watchLine(System.currentTimeMillis() / 1000, host, elapsed, answered = true)
                watchEnd = if (came.revision.isNotEmpty() && came.revision == beforeBoard?.revision) {
                    WatchEnd.Unchanged
                } else {
                    WatchEnd.Back
                }
                runCatching { load() }
                return
            } catch (e: SshException.HostKeyChanged) {
                watchLog += watchLine(System.currentTimeMillis() / 1000, host, elapsed, answered = true)
                watchEnd = WatchEnd.NewKey
                return
            } catch (e: SshException.UnknownHostKey) {
                watchLog += watchLine(System.currentTimeMillis() / 1000, host, elapsed, answered = true)
                watchEnd = WatchEnd.NewKey
                return
            } catch (e: SshException) {
                watchLog += watchLine(System.currentTimeMillis() / 1000, host, elapsed, answered = false)
                if (watchLog.size > WATCH_LOG_LINES) watchLog.removeAt(0)
            }
            if ((System.currentTimeMillis() - started) / 1000 >= WATCH_LIMIT_S) {
                watchEnd = WatchEnd.GaveUp
                return
            }
            delay(WATCH_INTERVAL_MS)
        }
    }

    /** Puts the user's packages back on the new image. Only offered once the router is back. */
    suspend fun reinstallPackages(): Outcome {
        if (userPackages.isEmpty()) return Outcome.notSent(UiText.res(R.string.firmware_nothing_to_reinstall))
        return session.journal.action(
            JournalArea.System, UiText.res(R.string.firmware_journal_screen),
            UiText.plural(R.plurals.firmware_title_reinstall, userPackages.size),
            listOf(Commands.reinstall(userPackages)),
        ) { reinstallRun() }
    }

    private suspend fun reinstallRun(): Outcome {
        busy = true
        say(UiText.plural(R.plurals.firmware_progress_reinstalling, userPackages.size))
        return try {
            val out = session.exec(Commands.reinstall(userPackages), timeoutMs = 600_000)
            val text = (out.stdout.trim() + "\n" + out.stderr.trim()).trim()
            reinstallOutput = text.ifBlank { null }
            // Package names, joined the way the router lists them.
            if (out.ok) Outcome.done(UiText.res(R.string.firmware_done_reinstalled, userPackages.joinToString(", ")))
            else Outcome.failed(UiText.res(R.string.firmware_reinstall_exited, out.exitCode), out.exitCode)
        } catch (e: SshException) {
            failed(e)
        } finally {
            busy = false
            line = null
        }
    }

    /** Non-null when the image cannot fit in the router's RAM, which is where it must go. */
    private fun tooSmallToHold(sizeBytes: Long? = null): UiText? {
        val free = status.tmpFreeKb ?: return null
        val needKb = (sizeBytes ?: return null) / 1024
        return if (needKb > free) UiText.res(R.string.firmware_no_room, needKb / 1024, free / 1024) else null
    }

    companion object {

        /** The transfer lives in [ConfigArchive]; these stay so the gate reads as one thing. */
        fun decodeHex(text: String): ByteArray? = ConfigArchive.decodeHex(text)

        const val MAX_BACKUP_BYTES = ConfigArchive.MAX_BACKUP_BYTES

        /** "Failed: <why>", the one way this store says it did not get there. */
        private fun failed(why: UiText) = Outcome.failed(UiText.res(R.string.common_failed, why))

        /** A transport failure, with the router's exit code when it gave one. */
        private fun failed(e: SshException) =
            Outcome.failed(UiText.res(R.string.common_failed, e.uiText()), (e as? SshException.CommandFailed)?.exitCode)

        /** How long to keep trying before saying "still no answer" — not "failed". */
        const val WATCH_LIMIT_S = 600
        const val WATCH_INTERVAL_MS = 10_000L
        const val WATCH_FIRST_WAIT_MS = 20_000L
        const val WATCH_LOG_LINES = 40

        /** "14:22:31 connecting to 192.168.0.1 — no answer · 23 s", the log line screen 42 draws. */
        fun watchLine(nowEpochS: Long, host: String, elapsedS: Int, answered: Boolean): UiText {
            val t = java.time.Instant.ofEpochSecond(nowEpochS).atZone(java.time.ZoneId.systemDefault())
            val clock = "%02d:%02d:%02d".format(t.hour, t.minute, t.second)
            return UiText.res(if (answered) R.string.firmware_watch_answered else R.string.firmware_watch_no_answer, clock, host, elapsedS)
        }

        /** "0:43", the elapsed counter. */
        fun elapsedLabel(seconds: Int): String = "%d:%02d".format(seconds / 60, seconds % 60)

        /** The file types sysupgrade takes. Anything else is refused before it is even sent. */
        fun looksLikeImage(name: String): Boolean {
            val lower = name.lowercase()
            return lower.endsWith(".bin") || lower.endsWith(".itb") ||
                lower.endsWith(".img") || lower.endsWith(".img.gz")
        }

        /**
         * The first gate that is not met, or null when the flash may be offered.
         *
         * Ordered the way the user works through them so the screen always names the next
         * thing to do rather than the last thing missing.
         */
        fun flashBlock(
            backupDone: Boolean,
            backupWaived: Boolean,
            image: ImageCheck?,
            checkSafe: Boolean?,
        ): UiText? = when {
            !backupDone && !backupWaived -> UiText.res(R.string.firmware_block_backup)
            image == null -> UiText.res(R.string.firmware_block_no_image)
            checkSafe == false -> UiText.res(R.string.firmware_block_unsafe)
            image.testPassed == null -> UiText.res(R.string.firmware_block_untested)
            image.testPassed == false -> UiText.res(R.string.firmware_block_refused)
            else -> null
        }

        /**
         * What the user has to read before the last button. None of these block: they are
         * consequences of a choice that is legitimately theirs to make.
         */
        fun flashWarnings(
            keepSettings: Boolean,
            check: UpgradeCheck?,
            lanAddress: String?,
            backupName: String? = null,
        ): List<FlashNotice> =
            buildList {
                fun caution(text: UiText) = add(FlashNotice(text, NoticeKind.Caution))
                // The design leads with the two unavoidable risks, then the caveats, and ends
                // on the one reassuring line — so the eye lands on red before it lands on green.
                add(FlashNotice(UiText.res(R.string.firmware_warn_offline), NoticeKind.Downtime))
                add(FlashNotice(UiText.res(R.string.firmware_warn_power), NoticeKind.Power))
                if (backupName == null) {
                    caution(UiText.res(R.string.firmware_warn_no_backup))
                }
                if (!keepSettings) {
                    caution(
                        lanAddress?.let { UiText.res(R.string.firmware_warn_wipe_lan_saved, it) }
                            ?: UiText.res(R.string.firmware_warn_wipe_lan)
                    )
                    caution(UiText.res(R.string.firmware_warn_wipe_host_key))
                } else {
                    caution(UiText.res(R.string.firmware_warn_keep))
                }
                if (check?.sameVersion == true) {
                    caution(UiText.res(R.string.firmware_warn_same_version))
                }
                (check?.missingPackages ?: 0).takeIf { it > 0 }?.let {
                    caution(UiText.plural(R.plurals.firmware_warn_missing, it))
                }
                caution(UiText.res(R.string.firmware_warn_wifi))
                backupName?.let {
                    add(FlashNotice(UiText.res(R.string.firmware_warn_backup_saved, it), NoticeKind.Reassurance))
                }
            }
    }
}

/**
 * What a red-zone line is. The design gives each kind its own glyph and colour so the
 * severity reads before the sentence does: red for what the flash costs you outright,
 * amber for what you should weigh, green for the one line that is good news.
 */
enum class NoticeKind { Downtime, Power, Caution, Reassurance }

/** One line of the flash confirmation, with the kind that picks its icon. */
data class FlashNotice(val text: UiText, val kind: NoticeKind)

/** How the reboot watch finished. */
enum class WatchEnd {
    /** The router answered with a different revision — the upgrade landed. */
    Back,
    /** The router answered with the SAME revision. Said in red, not as success. */
    Unchanged,
    /** It answered with a key the app does not know: settings were wiped; continue from the router list. */
    NewKey,
    /** Nothing answered inside the limit. The router may still be flashing. */
    GaveUp,
}
