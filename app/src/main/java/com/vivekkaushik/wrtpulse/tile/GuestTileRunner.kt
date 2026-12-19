package com.vivekkaushik.wrtpulse.tile

import android.content.Context
import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.data.AlertNet
import com.vivekkaushik.wrtpulse.data.AlertPoller
import com.vivekkaushik.wrtpulse.data.AlertStore
import com.vivekkaushik.wrtpulse.data.GuestStore
import com.vivekkaushik.wrtpulse.data.Journal
import com.vivekkaushik.wrtpulse.data.JournalArea
import com.vivekkaushik.wrtpulse.data.JournalTitles
import com.vivekkaushik.wrtpulse.data.NetworkKind
import com.vivekkaushik.wrtpulse.data.RoomJournalSink
import com.vivekkaushik.wrtpulse.data.closeOnCancel
import com.vivekkaushik.wrtpulse.db.RouterEntity
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.net.WrtRuntime
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.GuestTile
import com.vivekkaushik.wrtpulse.ops.GuestTileReason
import com.vivekkaushik.wrtpulse.ops.GuestTileState
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.exitCode
import com.vivekkaushik.wrtpulse.text.resolve
import com.vivekkaushik.wrtpulse.text.uiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Runs the short SSH read or toggle for the Guest Wi-Fi Quick Settings tile (#31), using the
 * same connect timeout, credentials, and host-key rules as [AlertPoller]: a changed key or an
 * unpinned key type stops the dial inside key exchange before any credential is sent.
 */
class GuestTileClient(
    private val client: SshClient,
    private val readbackDelayMs: Long = READBACK_DELAY_MS,
) {

    suspend fun read(target: SshTarget, auth: (() -> SshAuth)?): GuestTileState {
        if (auth == null) return GuestTileState.Unavailable(GuestTileReason.NoCredential)
        val session = newSession(target, auth)
        return try {
            val out = session.exec(GuestStore.READ_COMMAND, timeoutMs = AlertPoller.POLL_TIMEOUT_MS)
            stateFromRead(out.stdout)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            mapError(e)
        } finally {
            runCatching { session.disconnect() }
        }
    }

    suspend fun toggle(
        target: SshTarget,
        auth: (() -> SshAuth)?,
        on: Boolean,
        journal: Journal? = null,
    ): GuestTileState {
        if (auth == null) return GuestTileState.Unavailable(GuestTileReason.NoCredential)
        val session = newSession(target, auth).apply { this.journal = journal }
        return try {
            val before = GuestStore.parseRead(
                session.exec(GuestStore.READ_COMMAND, timeoutMs = AlertPoller.POLL_TIMEOUT_MS).stdout,
                NetworkKind.GUEST,
            ).existing ?: return GuestTileState.Unavailable(GuestTileReason.NoGuest)

            if (before.enabled == on) {
                return if (before.enabled) GuestTileState.On(before.ssid) else GuestTileState.Off(before.ssid)
            }

            val ops = GuestTile.toggleOps(before.apSections, on)
            val title = UiText.res(if (on) R.string.guest_title_on else R.string.guest_title_off)
            val done = UiText.res(if (on) R.string.guest_done_on else R.string.guest_done_off)
            val entry = session.journal?.begin(
                JournalArea.Wireless,
                UiText.res(R.string.tile_journal_screen),
                title,
                JournalTitles.batch(ops),
                listOf("uci commit wireless && wifi reload"),
            ).closeOnCancel()

            var linkDropped = false
            try {
                session.exec(Commands.uciBatch(ops, listOf("wireless"), "wifi reload"), timeoutMs = TOGGLE_TIMEOUT_MS)
                    .requireOk("uci batch")
            } catch (e: SshException.Disconnected) {
                linkDropped = true
            } catch (e: SshException.Timeout) {
                linkDropped = true
            } catch (e: SshException) {
                entry?.failed(e.uiText(), exitCode = e.exitCode())
                return mapError(e)
            }

            val after = readBack(session, retryOnDrop = true)
            if (after == null) {
                if (linkDropped) {
                    val dropped = UiText.res(R.string.common_sentences_2, done, UiText.res(R.string.guest_notice_link_dropped))
                    entry?.kept(readBack = dropped, rollback = UiText.res(R.string.common_rollback_none), exitCode = null)
                } else {
                    entry?.failed(UiText.res(R.string.tile_reason_unreachable), exitCode = null)
                }
                return GuestTileState.Unavailable(GuestTileReason.Unreachable)
            }
            val result = stateFromRead(after)
            val readText = when (result) {
                is GuestTileState.On -> UiText.res(R.string.guest_done_on)
                is GuestTileState.Off -> UiText.res(R.string.guest_done_off)
                else -> done
            }
            entry?.kept(readBack = readText, rollback = UiText.res(R.string.common_rollback_none))
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            mapError(e)
        } finally {
            runCatching { session.disconnect() }
        }
    }

    private suspend fun readBack(session: RouterSession, retryOnDrop: Boolean): String? =
        try {
            session.exec(GuestStore.READ_COMMAND, timeoutMs = AlertPoller.POLL_TIMEOUT_MS).stdout
        } catch (e: CancellationException) {
            throw e
        } catch (e: SshException.Disconnected) {
            if (!retryOnDrop) null else retryRead(session)
        } catch (e: SshException.Timeout) {
            if (!retryOnDrop) null else retryRead(session)
        } catch (_: Exception) {
            null
        }

    private suspend fun retryRead(session: RouterSession): String? {
        if (readbackDelayMs > 0) delay(readbackDelayMs)
        return try {
            session.exec(GuestStore.READ_COMMAND, timeoutMs = AlertPoller.POLL_TIMEOUT_MS).stdout
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun newSession(target: SshTarget, auth: () -> SshAuth) = RouterSession(
        target = target,
        client = client,
        credentials = { auth() },
        maxAttempts = 2,
        connectTimeoutMs = AlertPoller.CONNECT_TIMEOUT_MS,
    )

    private fun stateFromRead(stdout: String): GuestTileState {
        val net = GuestStore.parseRead(stdout, NetworkKind.GUEST).existing
            ?: return GuestTileState.Unavailable(GuestTileReason.NoGuest)
        return if (net.enabled) GuestTileState.On(net.ssid) else GuestTileState.Off(net.ssid)
    }

    private fun mapError(e: Throwable): GuestTileState = when (e) {
        is SshException.HostKeyChanged -> GuestTileState.Unavailable(GuestTileReason.KeyChanged)
        is SshException.UnknownHostKey -> GuestTileState.Unavailable(GuestTileReason.NotPinned)
        is SshException.AuthFailed -> GuestTileState.Unavailable(GuestTileReason.AuthRefused)
        else -> GuestTileState.Unavailable(GuestTileReason.Unreachable)
    }

    companion object {
        const val TOGGLE_TIMEOUT_MS = 30_000L
        const val READBACK_DELAY_MS = 2_000L
    }
}

/** Android wiring for [GuestTileClient]: loads the saved router row, credentials, and journal. */
object GuestTileRunner {

    suspend fun read(context: Context, identity: String, fromShadeOpen: Boolean): GuestTileState {
        val app = context.applicationContext
        WrtRuntime.init(app)
        val row = WrtRuntime.db.routers().byIdentity(identity) ?: run {
            GuestTileStore.of(app).forgetRouter(identity)
            return GuestTileState.Unset
        }
        if (fromShadeOpen) {
            val net = AlertNet.view(app)
            val anyNetwork = AlertStore.of(app).settings(identity).anyNetwork
            if (!GuestTile.shouldRefreshOnListen(net, anyNetwork)) {
                return GuestTileState.Unavailable(GuestTileReason.OffWifi)
            }
        }
        return GuestTileClient(WrtRuntime.client).read(row.sshTarget, auth(row))
    }

    suspend fun toggle(context: Context, identity: String, on: Boolean): GuestTileState {
        val app = context.applicationContext
        WrtRuntime.init(app)
        val row = WrtRuntime.db.routers().byIdentity(identity) ?: run {
            GuestTileStore.of(app).forgetRouter(identity)
            return GuestTileState.Unset
        }
        val sink = RoomJournalSink(WrtRuntime.db.journal())
        val journal = Journal(
            row.sshTarget.pinScope, sink, WrtRuntime.io,
            text = { it.resolve(app.resources) },
        )
        return GuestTileClient(WrtRuntime.client).toggle(row.sshTarget, auth(row), on, journal)
    }

    /** Same credential opening order as [com.vivekkaushik.wrtpulse.data.AlertRunner]: key first, then password. */
    private fun auth(row: RouterEntity): (() -> SshAuth)? {
        val keyPem = runCatching { row.privateKey?.let { WrtRuntime.vault.open(it) } }.getOrNull()
        val secret = runCatching { row.credential?.let { WrtRuntime.vault.open(it) } }.getOrNull()
        return when {
            keyPem != null -> ({ SshAuth.PrivateKey(keyPem.copyOf()) })
            secret != null -> ({ SshAuth.Password(String(secret, Charsets.UTF_8).toCharArray()) })
            else -> null
        }
    }
}
