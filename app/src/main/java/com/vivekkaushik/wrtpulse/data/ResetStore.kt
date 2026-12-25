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
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import java.io.File

/** One value in a loss line. The design sets values in mono and the verdict in bold. */
sealed interface LossText {
    data class Plain(val text: UiText) : LossText
    data class Mono(val text: String) : LossText
    data class Strong(val text: UiText) : LossText
}

/**
 * One line of what a reset erases, as one sentence (#18): [pattern]'s `%1$s` slots take [args]
 * in order, each set as its kind says. With no [args], [pattern] is the whole line.
 */
data class LossLine(val pattern: UiText, val args: List<LossText> = emptyList())

/**
 * A factory reset, which is the one action in the app with nothing behind it.
 *
 * `firstboot` erases /overlay, so there is no dry run to offer and no rollback to arm — the
 * only honest thing left is to say exactly what is about to go, read from the config itself
 * rather than described in general terms. Everything here is a read except [reset].
 */
class ResetStore(private val session: RouterSession, private val directory: File) {

    var board by mutableStateOf<BoardInfo?>(null); private set
    var summary by mutableStateOf<Parsers.ResetSummary?>(null); private set

    /** Where the safety copy landed on the phone, once it is off the router. */
    var backupFile by mutableStateOf<File?>(null); private set

    /** How many files that copy carries, as `sysupgrade -l` counted them. */
    var backupFiles by mutableStateOf<Int?>(null); private set

    var loaded by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<UiText?>(null); private set
    /** [ConfigArchive]'s step while [backUp] runs (#18: typed with batch 9's archive). */
    var progress by mutableStateOf<UiText?>(null); private set

    /** Set once firstboot is away. The session is expected to die after this. */
    var resetting by mutableStateOf(false); private set

    /** What the screen names before it lets the hold arm. */
    val losses: List<LossLine> get() = losses(summary)

    suspend fun load() {
        if (loading) return
        loading = true
        try {
            val out = session.exec(
                "echo ${Commands.SECTION} board; ${Commands.BOARD}; " +
                    "echo ${Commands.SECTION} files; ${Commands.BACKUP_LIST}; " +
                    Commands.RESET_SUMMARY,
                timeoutMs = 60_000,
            )
            if (out.exitCode == -1) throw SshException.Disconnected()
            val parts = Parsers.sections(out.stdout)
            board = Parsers.board(parts["board"].orEmpty())
            summary = Parsers.resetSummary(parts)
            backupFiles = Parsers.backupFileList(parts["files"].orEmpty()).size.takeIf { it > 0 }
            error = null
            loaded = true
        } catch (e: SshException) {
            error = UiText.res(R.string.reset_error_read, e.uiText())
        } finally {
            loading = false
        }
    }

    /**
     * Pulls the config onto the phone first. Not a gate — the user may reset without one —
     * but the screen says which of the two they are doing.
     */
    suspend fun backUp(): Outcome {
        busy = true
        return try {
            when (val pulled = ConfigArchive.pull(session, directory, board?.release) { progress = UiText.res(it.label) }) {
                is ConfigArchive.Pull.Done -> {
                    backupFile = pulled.file
                    Outcome.done(ConfigArchive.backedUp(pulled.file))
                }
                is ConfigArchive.Pull.Failed -> Outcome.failed(UiText.res(R.string.common_failed, pulled.why))
            }
        } finally {
            busy = false
            progress = null
        }
    }

    /**
     * `firstboot -y && reboot`.
     *
     * Detached, so the reboot killing the link is not read as a failure. There is no
     * confirming re-read afterwards: the router that comes back has a different host key
     * and a different address, which is the router list's problem, not this screen's.
     */
    suspend fun reset(): Outcome = session.journal.action(
        JournalArea.System, UiText.res(R.string.reset_journal_screen), UiText.res(R.string.reset_title), listOf(Commands.FACTORY_RESET),
    ) { resetRun() }

    private suspend fun resetRun(): Outcome {
        busy = true
        return try {
            session.exec(Commands.FACTORY_RESET, timeoutMs = 20_000)
            resetting = true
            Outcome.done(UiText.res(R.string.reset_started))
        } catch (e: SshException) {
            // The link dying IS the expected outcome, so a dropped session is not a failure.
            resetting = true
            Outcome.done(UiText.res(R.string.reset_started_dropped))
        } finally {
            busy = false
        }
    }

    companion object {

        /** Where a reset puts the router, and what the app has to be told to expect. */
        const val DEFAULT_ADDRESS = "192.168.1.1"

        /**
         * What the reset erases, as the design's four lines.
         *
         * A line the router has nothing behind is left out rather than shown as zero: an
         * empty count reads as reassurance, and the point of the list is the opposite.
         */
        fun losses(summary: Parsers.ResetSummary?): List<LossLine> = buildList {
            val s = summary ?: return@buildList
            if (s.ssids.isNotEmpty()) {
                add(
                    LossLine(
                        UiText.res(R.string.reset_loss_wifi),
                        listOf(LossText.Mono(s.ssids.joinToString(" · ")), LossText.Strong(UiText.res(R.string.reset_loss_disabled))),
                    )
                )
            }
            val counts = buildList {
                if (s.wanProto == "pppoe") add(UiText.res(R.string.reset_loss_pppoe))
                if (s.forwards > 0) add(UiText.plural(R.plurals.reset_loss_forwards, s.forwards))
                if (s.rules > 0) add(UiText.plural(R.plurals.reset_loss_rules, s.rules))
                if (s.reservations > 0) add(UiText.plural(R.plurals.reset_loss_reservations, s.reservations))
            }.reduceOrNull { a, b -> UiText.res(R.string.common_list_comma, a, b) }
            val moves = s.lanAddress != null && s.lanAddress != DEFAULT_ADDRESS
            when {
                moves && counts != null -> add(
                    LossLine(
                        UiText.res(R.string.reset_loss_lan_and),
                        listOf(LossText.Mono(s.lanAddress!!), LossText.Mono(DEFAULT_ADDRESS), LossText.Plain(counts)),
                    )
                )
                moves -> add(LossLine(UiText.res(R.string.reset_loss_lan), listOf(LossText.Mono(s.lanAddress!!), LossText.Mono(DEFAULT_ADDRESS))))
                counts != null -> add(LossLine(counts))
            }
            // Always: there is no router without these, so there is nothing to check first.
            add(LossLine(UiText.res(R.string.reset_loss_credentials)))
            if (s.packages.isNotEmpty()) {
                val n = s.packages.size
                add(
                    LossLine(
                        UiText.plural(R.plurals.reset_loss_packages, n),
                        listOf(LossText.Plain(UiText.verbatim(n.toString())), LossText.Mono(s.packages.joinToString(", "))),
                    )
                )
            }
        }
    }
}
