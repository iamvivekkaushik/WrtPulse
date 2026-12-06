package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.text.en
import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.SessionPath
import com.vivekkaushik.wrtpulse.ops.WgAction
import com.vivekkaushik.wrtpulse.ops.WireGuard
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

private const val NOW = 1_764_700_000L
private const val PRIV = "PRIVATEkeyOFwg0PRIVATEkeyOFwg0PRIVATEkey0w0="
private const val PSK = "PRESHAREDkeyPIXELPRESHAREDkeyPIXELPRESHAR0="
private const val PUB_IF = "hG7fQ2xkV1pRzYqN0aS3dL5eW8tK9mJ2cU4vKq4TzAM="
private const val PUB_PIXEL = "kP3vXw2nY7rT1sQ9wE5uI8oP4aS6dF2gH0jK3l8d9xQ="
private const val PUB_THINK = "Zt81LmQeR4tY6uI8oP0aS2dF4gH6jK8lZ0xC2v47fKc="

/**
 * A router running WireGuard as far as the page goes. It answers the page's read from what it
 * holds now; `ifup` and `ifdown` change that only after [lag] re-reads, as netifd does in its
 * own time, and a restart leaves the old interface showing until then. Every command line is
 * recorded.
 */
private class WgRouter(override val target: SshTarget) : SshConnection {
    val execs = mutableListOf<String>()
    var wgPresent = true
    var up = true
    var uptimeS = 5_000L
    var client = "192.168.1.50"
    var route: String? = "192.168.1.50 dev br-lan src 192.168.1.1"

    /** Re-reads after an ifup or ifdown that still show the interface as it was. */
    var lag = 1

    /** ifup exits 0 and the interface never comes up; netifd says why. */
    var upFails = false
    var ifupExit = 0

    /** The connection goes with wg0 once ifdown runs, as it does for a phone that came in over it. */
    var dropOnIfdown = false

    /** The connection goes with wg0 for good once ifup takes it down. */
    var dropOnIfup = false

    var installLands = true

    /** The dump and uci as they are on the router, keys and all — as if the filter had failed. */
    var unfiltered = false

    /** wg also runs wg9, which was brought up by hand: uci has no such interface. */
    var handMade = false

    /** uci has wg0 with `option disabled '1'`. */
    var disabled = false

    /** Holds the read until a test lets it go. */
    var gate: CompletableDeferred<Unit>? = null

    private var change: (() -> Unit)? = null
    private var changeIn = 0

    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override var isConnected = true
        private set

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        if (!isConnected) throw SshException.Disconnected()
        execs += command
        return when {
            command == Commands.WG_STATE -> {
                gate?.await()
                ExecResult(state(), "", 0)
            }
            command == Commands.wgUp("wg0") -> {
                if (ifupExit != 0) return ExecResult("", "Interface wg0 not found", ifupExit)
                if (dropOnIfup) isConnected = false
                pend { if (!upFails) { up = true; uptimeS = 0 } else up = false }
                ExecResult("", "", 0)
            }
            command == Commands.wgDown("wg0") -> {
                if (dropOnIfdown) isConnected = false
                pend { up = false }
                ExecResult("", "", 0)
            }
            command == Commands.wgSettle("wg0") -> {
                tick()
                ExecResult("${Commands.SECTION} status\n${status()}\n${state()}", "", 0)
            }
            command == Commands.WG_PLAN -> ExecResult(PLAN, "", 0)
            command == Commands.WG_INSTALL -> if (installLands) {
                wgPresent = true
                ExecResult("/usr/bin/wg\n", "", 0)
            } else {
                ExecResult("", "ERROR: unable to select packages:\n  wireguard-tools (no such package)", 1)
            }
            else -> ExecResult("", "unexpected: $command", 127)
        }
    }

    private fun pend(then: () -> Unit) {
        change = then
        changeIn = lag
    }

    /** One re-read passes; once [lag] have, the change shows. Uptime counts on meanwhile. */
    private fun tick() {
        if (up) uptimeS += 1
        val c = change ?: return
        if (changeIn-- <= 0) {
            c()
            change = null
        }
    }

    private fun status(): String = when {
        change != null && up -> """{ "up": true, "pending": false, "uptime": $uptimeS }"""
        change != null -> """{ "up": false, "pending": true }"""
        up -> """{ "up": true, "pending": false, "uptime": $uptimeS, "l3_device": "wg0" }"""
        upFails -> """{ "up": false, "pending": false, "errors": [ { "subsystem": "wireguard", "code": "SETUP_FAILED" } ] }"""
        else -> """{ "up": false, "pending": false }"""
    }

    fun state(): String = buildString {
        append("${Commands.SECTION} now\n$NOW\n")
        append("${Commands.SECTION} wg\n${if (wgPresent) "/usr/bin/wg" else ""}\n")
        append("${Commands.SECTION} client\n$client\n")
        append("${Commands.SECTION} route\n${route.orEmpty()}\n")
        append("${Commands.SECTION} uci\n")
        append(
            """
            network.lan=interface
            network.lan.proto='static'
            network.wg0=interface
            network.wg0.proto='wireguard'
            network.wg0.listen_port='51820'
            network.wg0.addresses='10.8.0.1/24'
            network.@wireguard_wg0[0]=wireguard_wg0
            network.@wireguard_wg0[0].description='pixel-8'
            network.@wireguard_wg0[0].public_key='$PUB_PIXEL'
            network.@wireguard_wg0[0].allowed_ips='10.8.0.2/32'
            network.@wireguard_wg0[1]=wireguard_wg0
            network.@wireguard_wg0[1].description='old-thinkpad'
            network.@wireguard_wg0[1].public_key='$PUB_THINK'
            network.@wireguard_wg0[1].allowed_ips='10.8.0.4/32'
            """.trimIndent()
        )
        if (disabled) append("\nnetwork.wg0.disabled='1'")
        if (unfiltered) append("\nnetwork.wg0.private_key='$PRIV'\nnetwork.@wireguard_wg0[0].preshared_key='$PSK'")
        append("\n${Commands.SECTION} dump\n")
        if (up && wgPresent) {
            val priv = if (unfiltered) PRIV else Commands.WG_HIDDEN
            val psk = if (unfiltered) PSK else Commands.WG_HIDDEN
            append("wg0\t$priv\t$PUB_IF\t51820\toff\n")
            append("wg0\t$PUB_PIXEL\t$psk\t203.0.113.38:38412\t10.8.0.2/32\t${NOW - 42}\t1200000000\t148000000\toff\n")
            append("wg0\t$PUB_THINK\t(none)\t198.51.100.117:53310\t10.8.0.4/32\t${NOW - 6 * 86_400}\t3400000000\t212000000\t25\n")
        }
        if (handMade) append("wg9\t${Commands.WG_HIDDEN}\t$PUB_THINK\t51900\toff\n")
    }

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long) = ExecResult("", "", 0)
    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> = emptyFlow()
    override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
    override fun close() {
        isConnected = false
    }

    /** A fresh dial finds the router answering again. */
    fun reopen() {
        isConnected = true
    }

    companion object {
        val PLAN = listOf(
            "${Commands.SECTION} pm", "apk",
            "${Commands.SECTION} plan",
            "(1/2) Installing kmod-wireguard (6.6.73-r1)",
            "(2/2) Installing wireguard-tools (1.0.20250521-r1)",
            "${Commands.SECTION} sizes", "kmod-wireguard|57 KiB", "wireguard-tools|41 KiB",
            "${Commands.SECTION} df", "/dev/root  102400  20480  81920  20% /overlay",
        ).joinToString("\n")
    }
}

/** This phone's monotonic clock, kept on the test's own scheduler. */
private class SchedulerClocks(private val scope: TestScope) : Clocks {
    override fun elapsedMs() = scope.testScheduler.currentTime
    override fun wallMs() = NOW * 1000 + scope.testScheduler.currentTime
    override fun zone() = ZoneOffset.UTC
}

@OptIn(ExperimentalCoroutinesApi::class)
class WireGuardStoreTest {

    private val target = SshTarget("192.168.1.1", identity = "home")
    private val router = WgRouter(target)
    private var reachable = true

    /** Connections the session opened. One opened after the app let the session go is never closed. */
    private var dials = 0
    private val session = RouterSession(
        target,
        object : SshClient {
            override suspend fun probeHostKey(target: SshTarget) = router.hostKey
            override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection {
                if (!reachable) throw SshException.Unreachable(target, null)
                dials++
                return router.also { it.reopen() }
            }
        },
        { SshAuth.Password(CharArray(0)) },
    )

    private fun TestScope.store() = WireGuardStore(session, SchedulerClocks(this))

    /** The commands after the first read, which every test starts from. */
    private fun writes(): List<String> = router.execs.drop(1)

    @Test
    fun `one exact command reads interfaces, peers, the clock and the session's path`() = runTest {
        val s = store()
        s.load()
        assertEquals(listOf(Commands.WG_STATE), router.execs)
        assertTrue(s.loaded)
        val wg0 = s.state!!.interfaces.single()
        assertTrue(wg0.up)
        assertEquals(listOf("pixel-8", "old-thinkpad"), wg0.peers.map { it.name })
        assertEquals(NOW, s.state!!.routerNow)
        assertEquals(SessionPath.Elsewhere("192.168.1.50"), s.sessionPath())
        assertFalse(s.ridesOver("wg0"))
    }

    @Test
    fun `a read already in flight answers a second ask instead of stacking another`() = runTest {
        val s = store()
        router.gate = CompletableDeferred()
        launch { s.load() }
        launch { s.load() }
        runCurrent()
        router.gate!!.complete(Unit)
        runCurrent()
        assertEquals(1, router.execs.count { it == Commands.WG_STATE })
        s.load()
        assertEquals(2, router.execs.count { it == Commands.WG_STATE })
    }

    @Test
    fun `a read whose asker was cancelled doesn't hold up the next one`() = runTest {
        val s = store()
        router.gate = CompletableDeferred()
        // The hub asks, and is left while its read is still out.
        val hub = launch { s.load() }
        runCurrent()
        hub.cancel()
        // The page asks straight away, before the hub's read has even unwound.
        launch(start = CoroutineStart.UNDISPATCHED) { s.load() }
        assertEquals(2, router.execs.count { it == Commands.WG_STATE })
        router.gate!!.complete(Unit)
        runCurrent()
        assertTrue(s.loaded)
        // And a read still running keeps holding a second ask off, as before.
        router.gate = CompletableDeferred()
        launch { s.load() }
        runCurrent()
        launch { s.load() }
        runCurrent()
        assertEquals(3, router.execs.count { it == Commands.WG_STATE })
        router.gate!!.complete(Unit)
    }

    @Test
    fun `the store never holds a private or preshared key, even if the router's filter failed`() = runTest {
        router.unfiltered = true
        val s = store()
        s.load()
        val held = s.state.toString()
        assertFalse(held.contains(PRIV))
        assertFalse(held.contains(PSK))
        assertEquals(PUB_IF, s.state!!.interfaces.single().publicKey)
    }

    @Test
    fun `restart runs ifup, then re-reads until netifd and wg show agree it came back`() = runTest {
        val s = store()
        s.load()
        val o = s.act("wg0", WgAction.RESTART)
        assertEquals(WgOutcome.Tone.OK, o.tone)
        assertTrue(o.message.en(), o.message.en().startsWith("wg0 restarted: up again"))
        assertEquals(Commands.wgUp("wg0"), writes().first())
        assertTrue(writes().drop(1).all { it == Commands.wgSettle("wg0") })
        assertEquals(o, s.outcome)
        assertFalse(s.applying)
        assertNull(s.acting)
        assertTrue(s.state!!.interfaces.single().up)
    }

    @Test
    fun `a restart isn't done while the router still shows the interface from before it`() = runTest {
        // netifd takes three re-reads to get to it: until then wg0 is up with its old uptime.
        router.lag = 3
        val s = store()
        s.load()
        val o = s.act("wg0", WgAction.RESTART)
        assertEquals(WgOutcome.Tone.OK, o.tone)
        assertEquals(4, writes().count { it == Commands.wgSettle("wg0") })
    }

    @Test
    fun `stop runs ifdown and re-reads until wg0 is down and gone from wg show`() = runTest {
        router.lag = 2
        val s = store()
        s.load()
        val o = s.act("wg0", WgAction.STOP)
        assertEquals(WgOutcome.Tone.OK, o.tone)
        assertEquals("wg0 is down: ifstatus says so, and wg show no longer lists it.", o.message.en())
        assertEquals(Commands.wgDown("wg0"), writes().first())
        assertEquals(3, writes().count { it == Commands.wgSettle("wg0") })
        assertFalse(s.state!!.interfaces.single().up)
        // Down, it still shows, with uci's address and port and its peers.
        assertEquals(listOf("10.8.0.1/24"), s.state!!.interfaces.single().addresses)
        assertEquals(2, s.state!!.interfaces.single().peers.size)
    }

    @Test
    fun `start brings a down interface up and says so once wg show lists it`() = runTest {
        router.up = false
        val s = store()
        s.load()
        val o = s.act("wg0", WgAction.START)
        assertEquals(WgOutcome.Tone.OK, o.tone)
        assertEquals("wg0 is up: ifstatus says so, and wg show lists it with 2 peers.", o.message.en())
    }

    @Test
    fun `ifup that exits 0 and never brings the interface up is reported as not done, with netifd's reason`() = runTest {
        router.up = false
        router.upFails = true
        val s = store()
        s.load()
        val o = s.act("wg0", WgAction.START)
        assertEquals(WgOutcome.Tone.FAILED, o.tone)
        assertEquals("ifup exited 0, but after 10 s wg0 isn't up: ifstatus says down. netifd reports SETUP_FAILED.", o.message.en())
        // Bounded: ten re-reads, then it stops asking.
        assertEquals(10, writes().count { it == Commands.wgSettle("wg0") })
        assertFalse(s.applying)
    }

    @Test
    fun `leaving the page mid-change doesn't cut the re-reads short or lose how it ended`() = runTest {
        router.lag = 2
        val s = store()
        s.load()
        // The page's own scope asks, and the user goes Back while netifd is still on it.
        val page = launch { s.act("wg0", WgAction.STOP) }
        runCurrent()
        assertTrue(s.applying)
        page.cancel()
        advanceUntilIdle()
        assertEquals(3, writes().count { it == Commands.wgSettle("wg0") })
        assertEquals(WgOutcome.Tone.OK, s.outcome?.tone)
        assertEquals("wg0 is down: ifstatus says so, and wg show no longer lists it.", s.outcome?.message?.en())
        assertFalse(s.applying)
        assertNull(s.acting)
    }

    @Test
    fun `a session the app lets go mid-change isn't dialled again by the re-reads`() = runTest {
        router.lag = 3
        val s = store()
        s.load()
        assertEquals(1, dials)
        // Stop, then a switch to another router: the app disconnects this session while netifd is still on it.
        val page = launch { s.act("wg0", WgAction.STOP) }
        runCurrent()
        assertTrue(s.applying)
        session.disconnect()
        page.cancel()
        advanceUntilIdle()
        // No re-read dialled the old router again, so no connection is left open behind the app.
        assertEquals(1, dials)
        assertFalse(router.isConnected)
        assertEquals(listOf(Commands.wgDown("wg0")), writes())
        assertEquals(WgOutcome.Tone.FAILED, s.outcome?.tone)
        assertEquals(
            "ifdown ran, but the app disconnected from the router before the re-reads showed whether it took.",
            s.outcome?.message?.en(),
        )
        assertFalse(s.applying)
        assertNull(s.acting)
    }

    @Test
    fun `a Start that isn't done right after this app installed wireguard-tools says netifd may need a restart`() = runTest {
        router.wgPresent = false
        router.up = false
        router.upFails = true
        val s = store()
        s.load()
        assertEquals("Installed — wg is at /usr/bin/wg", s.install().text.en())
        val o = s.act("wg0", WgAction.START)
        assertEquals(WgOutcome.Tone.FAILED, o.tone)
        assertTrue(
            o.message.en(),
            o.message.en().endsWith(
                "netifd reports SETUP_FAILED. wireguard-tools was installed while netifd was running, and netifd " +
                    "loads protocol support when it starts: it may need /etc/init.d/network restart (every interface " +
                    "drops for a moment) or a reboot first."
            ),
        )
        // Without an install here, the same failure says nothing of netifd's handlers: see the test above.
    }

    @Test
    fun `an ifup that exits non-zero is a failure with what it said, and nothing is re-read`() = runTest {
        router.ifupExit = 1
        val s = store()
        s.load()
        val o = s.act("wg0", WgAction.RESTART)
        assertEquals(WgOutcome.Tone.FAILED, o.tone)
        assertEquals("ifup exited 1: Interface wg0 not found", o.message.en())
        assertEquals(listOf(Commands.wgUp("wg0")), writes())
    }

    @Test
    fun `stopping the interface this app comes in over loses the connection, as warned, and isn't a failure`() = runTest {
        router.client = "10.8.0.2"
        router.route = "10.8.0.2 dev wg0 src 10.8.0.1"
        router.dropOnIfdown = true
        val s = store()
        s.load()
        assertEquals(SessionPath.Over("wg0", "10.8.0.2"), s.sessionPath())
        assertTrue(s.ridesOver("wg0"))
        reachable = false
        val o = s.act("wg0", WgAction.STOP)
        assertEquals(WgOutcome.Tone.CUT_OFF, o.tone)
        assertTrue(o.message.en(), o.message.en().startsWith("The connection went with wg0, as warned"))
        assertFalse(s.applying)
    }

    @Test
    fun `a restart that takes this app's connection with it says so`() = runTest {
        router.client = "10.8.0.2"
        router.route = "10.8.0.2 dev wg0 src 10.8.0.1"
        router.dropOnIfup = true
        val s = store()
        s.load()
        reachable = false
        val o = s.act("wg0", WgAction.RESTART)
        assertEquals(WgOutcome.Tone.FAILED, o.tone)
        assertTrue(o.message.en(), o.message.en().contains("this app comes in over wg0, so the restart may have taken the connection with it"))
    }

    @Test
    fun `nothing runs for an interface that isn't there, isn't netifd's, or while a change is running`() = runTest {
        val s = store()
        s.load()
        assertEquals(WgOutcome.Tone.FAILED, s.act("wg9", WgAction.STOP).tone)
        assertEquals(WgOutcome.Tone.FAILED, s.act("wg0; reboot", WgAction.STOP).tone)
        assertEquals(listOf(Commands.WG_STATE), router.execs)

        // A change in flight: a second one is refused, and the page's timer stays out of the way.
        router.lag = 2
        val first = launch { s.act("wg0", WgAction.STOP) }
        runCurrent()
        assertTrue(s.applying)
        assertEquals("wg0" to WgAction.STOP, s.acting)
        assertEquals("Another change is still running.", s.act("wg0", WgAction.RESTART).message.en())
        first.join()
        assertEquals(1, router.execs.count { it.startsWith("ifdown") })
        assertEquals(0, router.execs.count { it.startsWith("ifup") })
    }

    @Test
    fun `an interface uci has can't be started while wireguard-tools is missing, so Start runs nothing`() = runTest {
        router.wgPresent = false
        val s = store()
        s.load()
        val wg0 = s.state!!.interfaces.single()
        assertFalse(wg0.up)
        assertEquals("10.8.0.1/24", wg0.addresses.single())
        val o = s.act("wg0", WgAction.START)
        assertEquals("wg0 can't come up until wireguard-tools is installed.", o.message.en())
        assertEquals(listOf(Commands.WG_STATE), router.execs)
    }

    @Test
    fun `wg show lists an interface uci doesn't have, which netifd can't manage, so nothing runs`() = runTest {
        router.handMade = true
        val s = store()
        s.load()
        val wg9 = s.state!!.interfaces.last()
        assertEquals("wg9", wg9.name)
        assertTrue(wg9.up)
        assertFalse(wg9.inUci)
        val o = s.act("wg9", WgAction.STOP)
        assertEquals("wg9 isn't in uci network, so netifd can't ifdown it.", o.message.en())
        assertEquals(listOf(Commands.WG_STATE), router.execs)
    }

    @Test
    fun `an interface disabled in uci is shown, but netifd skips it, so nothing runs for it`() = runTest {
        router.disabled = true
        router.up = false
        val s = store()
        s.load()
        val wg0 = s.state!!.interfaces.single()
        assertTrue(wg0.disabled)
        assertTrue(wg0.inUci)
        assertEquals("wg0 is disabled in uci network, so netifd can't ifup it.", s.act("wg0", WgAction.START).message.en())
        assertEquals(listOf(Commands.WG_STATE), router.execs)
        assertFalse(WireGuard.hubWarns(s.state!!))
    }

    @Test
    fun `an interface disabled in uci that netifd still runs can be stopped, but not restarted`() = runTest {
        // disabled '1' was committed with no reload since, so netifd still runs wg0.
        router.disabled = true
        val s = store()
        s.load()
        val wg0 = s.state!!.interfaces.single()
        assertTrue(wg0.up)
        assertTrue(wg0.disabled)
        // ifup reloads netifd's config first, and the reload leaves wg0 out: a Restart would only take it down.
        assertEquals(
            "wg0 is disabled in uci network: ifup first reloads netifd's config, which leaves wg0 out, so wg0 " +
                "would go down and stay down.",
            s.act("wg0", WgAction.RESTART).message.en(),
        )
        assertEquals(listOf(Commands.WG_STATE), router.execs)
        // ifdown reloads nothing, and still reaches the interface netifd runs.
        val o = s.act("wg0", WgAction.STOP)
        assertEquals(WgOutcome.Tone.OK, o.tone)
        assertEquals("wg0 is down: ifstatus says so, and wg show no longer lists it.", o.message.en())
        assertEquals(Commands.wgDown("wg0"), writes().first())
        // Down now, it is as any disabled interface: nothing starts it, and the hub stays calm.
        assertFalse(s.state!!.interfaces.single().up)
        assertEquals("wg0 is disabled in uci network, so netifd can't ifup it.", s.act("wg0", WgAction.START).message.en())
        assertEquals(1, writes().count { it.startsWith("ifdown") })
        assertEquals(0, writes().count { it.startsWith("ifup") })
        assertFalse(WireGuard.hubWarns(s.state!!))
    }

    @Test
    fun `the install plan is the consent plan, and an install is done only once wg is on the router`() = runTest {
        router.wgPresent = false
        val s = store()
        s.load()
        assertFalse(s.state!!.wgInstalled)
        val plan = s.planInstall()
        assertNull(plan.problem)
        assertEquals(listOf("kmod-wireguard", "wireguard-tools"), plan.packages.map { it.first })
        assertEquals(81_920L, plan.availKb)
        assertEquals("Installed — wg is at /usr/bin/wg", s.install().text.en())
        assertEquals(listOf(Commands.WG_STATE, Commands.WG_PLAN, Commands.WG_INSTALL, Commands.WG_STATE), router.execs)
        assertTrue(s.state!!.wgInstalled)
    }

    @Test
    fun `an install that leaves no wg behind is a failure, with the package manager's words`() = runTest {
        router.wgPresent = false
        router.installLands = false
        val s = store()
        s.load()
        assertEquals("Failed: ERROR: unable to select packages: wireguard-tools (no such package)", s.install().text.en())
        assertFalse(s.state!!.wgInstalled)
        assertFalse(s.applying)
    }
}
