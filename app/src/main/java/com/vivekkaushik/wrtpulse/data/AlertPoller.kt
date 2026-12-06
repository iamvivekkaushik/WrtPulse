package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Alerts
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.DialOutcome
import com.vivekkaushik.wrtpulse.ops.Parsers
import com.vivekkaushik.wrtpulse.ops.RouterSnapshot
import com.vivekkaushik.wrtpulse.ops.UpgradeCheck
import kotlinx.coroutines.CancellationException

/** One background check's result: how the dial went, and owut's verdict when it was asked. */
data class Polled(val outcome: DialOutcome, val firmware: UpgradeCheck? = null, val firmwareAsked: Boolean = false)

/**
 * One short, read-only SSH session to a saved router (#17), separate from the one the app
 * drives: open, run [Commands.ALERT_POLL] (and owut's check once a day), hang up. The home-
 * screen widget (#22) is meant to refresh through this same call and draw its
 * [RouterSnapshot].
 *
 * The host key is checked inside the key exchange, before any credential is sent
 * ([com.vivekkaushik.wrtpulse.net.JschSshClient]): a changed key ends the dial as
 * [DialOutcome.KeyChanged] and a key type with no pin as [DialOutcome.NotPinned]. Nothing here
 * ever pins or trusts a key. Nothing here writes to the router, so nothing is journaled (#25).
 */
class AlertPoller(private val client: SshClient) {

    /**
     * [auth] is the router's sealed sign-in, opened by the caller; null when it has none.
     * [firmwareDue] decides, from what the poll read, whether owut's check runs too.
     */
    suspend fun poll(
        target: SshTarget,
        auth: (() -> SshAuth)?,
        previous: RouterSnapshot?,
        nowMs: () -> Long,
        firmwareDue: (RouterSnapshot) -> Boolean = { false },
    ): Polled {
        if (auth == null) return Polled(DialOutcome.NoCredential)
        // Two dials at most, short ones: a router on the phone's own network answers in well
        // under a second, and a worker should not sit on a dead address.
        val session = RouterSession(target, client, { auth() }, maxAttempts = 2, connectTimeoutMs = CONNECT_TIMEOUT_MS)
        return try {
            val out = session.exec(Commands.ALERT_POLL, timeoutMs = POLL_TIMEOUT_MS)
            val read = Alerts.snapshot(out.stdout, nowMs(), previous)
            val asked = firmwareDue(read.snapshot)
            val fw = if (asked) {
                runCatching {
                    val r = session.exec(Commands.UPGRADE_CHECK, timeoutMs = FIRMWARE_TIMEOUT_MS)
                    Parsers.upgradeCheck(r.stdout + "\n" + r.stderr)
                }.getOrNull()
            } else null
            Polled(DialOutcome.Answered(read), fw, asked)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SshException.HostKeyChanged) {
            Polled(DialOutcome.KeyChanged(e.presented.sha256Fingerprint))
        } catch (_: SshException.UnknownHostKey) {
            Polled(DialOutcome.NotPinned)
        } catch (_: SshException.AuthFailed) {
            Polled(DialOutcome.AuthRejected)
        } catch (e: SshException) {
            Polled(DialOutcome.Silent(e.message ?: "no answer"))
        } catch (e: Exception) {
            // Anything else the transport throws (a socket error JSch did not wrap) is still no answer.
            Polled(DialOutcome.Silent(e.message ?: e.javaClass.simpleName))
        } finally {
            runCatching { session.disconnect() }
        }
    }

    companion object {
        const val CONNECT_TIMEOUT_MS = 8_000L
        const val POLL_TIMEOUT_MS = 20_000L
        /** owut asks the upgrade server, which can be slow; the worker still has minutes. */
        const val FIRMWARE_TIMEOUT_MS = 120_000L
    }
}
