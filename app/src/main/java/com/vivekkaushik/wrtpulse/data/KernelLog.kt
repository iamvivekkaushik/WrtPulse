package com.vivekkaushik.wrtpulse.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Dmesg
import com.vivekkaushik.wrtpulse.ops.DmesgMerge
import com.vivekkaushik.wrtpulse.ops.DmesgLine
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.delay

/**
 * The kernel ring buffer (`dmesg`) as a growing list of [LogLine]s, for the Logs screen's
 * Kernel buffer source. Busybox's dmesg has no follow mode, so the whole buffer is read again
 * every [INTERVAL_MS] and only what is new is added ([Dmesg.merge]). Nothing here clears the
 * buffer: the command is [Commands.DMESG], never `dmesg -c`.
 */
class KernelLog(private val session: RouterSession) {

    val logs = mutableStateListOf<LogLine>()
    var newLines by mutableIntStateOf(0)
        private set

    /** True once a read has come back, so an empty list means an empty buffer, not "reading…". */
    var loaded by mutableStateOf(false)
        private set

    /** Why the last read failed; the lines already read stay on screen. Null after a good read. */
    var error by mutableStateOf<UiText?>(null)
        private set

    /** The boot id of the read [logs] came from; a different one means the router rebooted. */
    private var bootId: String? = null

    /** Polls while called from a started lifecycle; returns only when the host key changed. */
    suspend fun run() {
        while (true) {
            try {
                refresh()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Not only SshException: opening the channel or reading it can fail with
                // JSch's or an I/O exception, and one of those must not end the polling.
                error = if (e.message != null) e.uiText() else UiText.res(R.string.logs_no_answer)
                if (e is SshException.HostKeyChanged) return
            }
            delay(INTERVAL_MS)
        }
    }

    /** One read of the buffer, merged into [logs]. */
    suspend fun refresh() {
        val r = session.exec(Commands.DMESG, timeoutMs = 20_000)
        if (!r.ok) {
            val why = r.stderr.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
            error = if (why != null) UiText.res(R.string.logs_dmesg_failed_said, "dmesg", r.exitCode, why)
            else UiText.res(R.string.logs_dmesg_failed, "dmesg", r.exitCode)
            return
        }
        error = null
        val read = Dmesg.read(r.stdout)
        val first = !loaded
        loaded = true
        val m = Dmesg.merge(logs.map { it.raw }, read.lines, bootId, read.bootId)
        bootId = read.bootId
        when (m) {
            is DmesgMerge.Replace -> {
                logs.clear()
                logs.addAll(m.lines.takeLast(MAX).map { Dmesg.parse(it).toLogLine() })
                if (!first) bump(logs.size)
            }
            is DmesgMerge.Append -> {
                if (m.lines.isEmpty()) return
                logs.addAll(m.lines.map { Dmesg.parse(it).toLogLine() })
                if (logs.size > MAX) logs.removeRange(0, logs.size - MAX)
                bump(m.lines.size)
            }
        }
    }

    private fun bump(n: Int) {
        newLines = minOf(999, newLines + n)
    }

    fun clearNewLines() {
        newLines = 0
    }

    companion object {
        /** How often the buffer is read again while it is on screen. */
        const val INTERVAL_MS = 5_000L

        /**
         * Lines kept. A router's buffer is 16–512 KB, a few hundred to a few thousand lines; this
         * keeps the boot messages of all but the largest, which is what this source is for.
         */
        const val MAX = 4_000

        /** Kernel lines carry no process, so the prefix (driver or subsystem) takes the source's place. */
        fun DmesgLine.toLogLine() = LogLine(time, LogTone.Secondary, prefix, msg, "", raw)
    }
}
