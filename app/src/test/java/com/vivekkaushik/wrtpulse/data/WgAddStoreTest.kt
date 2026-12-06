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
import com.vivekkaushik.wrtpulse.ops.WgAdd
import com.vivekkaushik.wrtpulse.ops.WgAddKeys
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A router with wg0 up, as far as Add peer goes. The key folder lives in [dirs]; the private
 * key in it is the canary ([WgAddKeys.PRIV]). uci takes the stdin batch; ifup loads uci's peers
 * into wg. Every command and every stdin is recorded, and so is every stdout the store was
 * handed, so a test can say where the key went.
 */
private class WgAddRouter(override val target: SshTarget) : SshConnection {
    val execs = mutableListOf<String>()
    val stdins = mutableListOf<String>()

    /** Folder → the private key in it. */
    val dirs = mutableMapOf<String, String>()
    var keyInFolder = WgAddKeys.PRIV

    /** Named peer sections: section → options. */
    val peers = linkedMapOf<String, MutableMap<String, String>>()
    val live = mutableSetOf("kP3vXw2nY7rT1sQ9wE5uI8oP4aS6dF2gH0jK3l8d9xQ=")
    var up = true

    var batchFails = false
    var dropOnIfup = false
    var dropOnFetch = false

    /** The next delete of a key folder is lost with the link (it doesn't run). */
    var dropOnDiscard = false

    /** The fetch runs on the router, but its reply never arrives: the channel closes with no exit status. */
    var loseFetchReply = false

    /** The batch lands and commits, but the link drops before the reply does. */
    var dropAfterWrite = false

    /** Runs as ifup is sent: a router switch in the middle of Apply, say. */
    var onIfup: (() -> Unit)? = null
    var ifupLoads = true
    private var n = 0

    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override var isConnected = true

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        if (!isConnected) throw SshException.Disconnected()
        execs += command
        val dir = dirs.keys.firstOrNull { command.contains(it) }
        return when {
            command == Commands.WG_STATE -> ExecResult(state(), "", 0)
            command == Commands.wgPeerPrepare("wg0") -> {
                val d = "/tmp/wrtpulse-wg.Abc${n++}de"
                dirs[d] = keyInFolder
                val raw = Demo.wgPrepRaw(WgAddKeys.PUB).replace("/tmp/wrtpulse-wg.Dem0Ab", d).replace(Demo.WG_SERVER_KEY, WgAddKeys.SERVER_PUB)
                ExecResult(raw, "", 0)
            }
            command == Commands.wgUp("wg0") -> {
                onIfup?.invoke()
                if (dropOnIfup) {
                    isConnected = false
                    throw SshException.Disconnected()
                }
                up = true
                if (ifupLoads) peers.values.forEach { live += it.getValue("public_key") }
                ExecResult("", "", 0)
            }
            command == Commands.wgSettle("wg0") ->
                ExecResult("${Commands.SECTION} status\n{\"up\":$up,\"pending\":false,\"uptime\":1}\n" + state(), "", 0)
            dir != null && command == Commands.wgPeerDiscard(dir) -> {
                if (dropOnDiscard) {
                    dropOnDiscard = false
                    throw SshException.Timeout(command)
                }
                dirs.remove(dir)
                ExecResult("gone\n", "", 0)
            }
            dir != null && command == Commands.wgPeerFetch(dir) -> {
                if (dropOnFetch) {
                    dropOnFetch = false
                    throw SshException.Timeout(command)
                }
                if (loseFetchReply) {
                    loseFetchReply = false
                    return ExecResult("", "", -1)
                }
                ExecResult("${Commands.SECTION} key\n${dirs.getValue(dir)}\n", "", 0)
            }
            command.startsWith("rm -rf '/tmp/wrtpulse-wg.") -> ExecResult("gone\n", "", 0)
            command.startsWith("d='/tmp/wrtpulse-wg.") -> ExecResult("${Commands.SECTION} missing\n", "", 3)
            else -> ExecResult("", "unexpected: $command", 127)
        }
    }

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long): ExecResult {
        if (!isConnected) throw SshException.Disconnected()
        execs += command
        stdins += String(input)
        if (command != "uci batch && uci commit network") return ExecResult("", "unexpected: $command", 127)
        if (batchFails) return ExecResult("", "uci: Invalid argument", 1)
        String(input).lines().filter { it.isNotBlank() }.forEach { line ->
            Regex("^set network\\.(\\w+)=wireguard_wg0$").find(line)?.let { peers.getOrPut(it.groupValues[1]) { linkedMapOf() } }
            Regex("^set network\\.(\\w+)\\.(\\w+)='(.*)'$").find(line)?.let { m ->
                peers.getOrPut(m.groupValues[1]) { linkedMapOf() }[m.groupValues[2]] = m.groupValues[3]
            }
        }
        if (dropAfterWrite) {
            dropAfterWrite = false
            throw SshException.Timeout(command)
        }
        return ExecResult("", "", 0)
    }

    fun state(): String {
        val uci = Demo.wgRaw.let { com.vivekkaushik.wrtpulse.ops.Parsers.sections(it)["uci"].orEmpty() } + "\n" +
            peers.entries.joinToString("") { (s, o) ->
                "network.$s=wireguard_wg0\n" + o.entries.joinToString("") { (k, v) -> "network.$s.$k='$v'\n" }
            }
        val dump = buildList {
            if (up) {
                add("wg0\t(hidden)\t${WgAddKeys.SERVER_PUB}\t51820\toff")
                live.forEach { key ->
                    val ips = peers.values.firstOrNull { it["public_key"] == key }?.get("allowed_ips") ?: "10.8.0.2/32"
                    add("wg0\t$key\t(none)\t(none)\t$ips\t0\t0\t0\toff")
                }
            }
        }.joinToString("\n")
        return listOf(
            "now" to "1764950000", "wg" to "/usr/bin/wg", "client" to "192.168.1.34",
            "route" to "192.168.1.34 dev br-lan src 192.168.1.1", "uci" to uci, "dump" to dump,
        ).joinToString("") { (k, v) -> "${Commands.SECTION} $k\n$v\n" }
    }

    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> = emptyFlow()
    override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
    override fun close() {
        isConnected = false
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class WgAddStoreTest {

    private val target = SshTarget("192.168.1.1", identity = "home")

    private fun session(router: WgAddRouter) = RouterSession(
        target,
        object : SshClient {
            override suspend fun probeHostKey(target: SshTarget) = router.hostKey
            override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
                if (router.isConnected) router else throw SshException.Unreachable(target, null)
        },
        credentials = { SshAuth.Password("x".toCharArray()) },
        maxAttempts = 1,
    )

    private suspend fun store(router: WgAddRouter, session: RouterSession = session(router)) =
        WireGuardStore(session, settleStepMs = 1, settleTries = 3).also { it.load() }

    private suspend fun WireGuardStore.fill() {
        openAdd("wg0")
        editAdd { it.copy(name = "vivek-phone") }
    }

    /** Everything the store showed or kept, apart from the one place the key belongs. */
    private fun WireGuardStore.visible(): String = listOfNotNull(
        addStep.toString(), addOutcome?.en(), error?.en(), state.toString(),
        (addStep as? WgAddStep.Added)?.added?.let { a -> listOf(a.shown(), a.readBack.en(), a.warnings.map { it.en() }, a.fetchError?.en(), a.toString(), a.key.toString()).joinToString() },
        (addStep as? WgAddStep.Form)?.let { f -> WgAdd.formLines(f.prep, f.draft).joinToString() + WgAdd.conf(f.prep, f.draft, null) },
    ).joinToString("\n")

    private fun WgAddRouter.sent(): String = (execs + stdins).joinToString("\n")

    @Test
    fun `opening the form makes the keys on the router and brings back only the public key`() = runTest {
        val router = WgAddRouter(target)
        val s = store(router)
        s.openAdd("wg0")
        val f = s.addStep as WgAddStep.Form
        assertEquals(WgAddKeys.PUB, f.prep.publicKey)
        assertEquals(WgAddKeys.SERVER_PUB, f.prep.serverKey)
        assertEquals("10.8.0.3/32", f.draft.address)
        assertEquals("home-gw.duckdns.org", f.draft.endpoint)
        assertEquals(1, router.dirs.size)
        assertFalse(s.visible().contains(WgAddKeys.PRIV))
    }

    @Test
    fun `cancel deletes the keys on the router`() = runTest {
        val router = WgAddRouter(target)
        val s = store(router)
        s.fill()
        s.cancelAdd()
        assertNull(s.addStep)
        assertTrue(router.dirs.isEmpty())
        assertTrue(router.peers.isEmpty())
    }

    @Test
    fun `apply writes the peer on stdin, restarts wg0, re-reads, then fetches the key once and the router's copy goes`() = runTest {
        val router = WgAddRouter(target)
        val s = store(router)
        s.fill()
        assertTrue(s.applyAdd())
        val a = (s.addStep as WgAddStep.Added).added
        assertEquals(WgAddKeys.PRIV, a.key?.reveal())
        assertTrue(a.routerCopyGone)
        assertTrue(a.live)
        assertEquals(WgAddKeys.SERVER_PUB, a.serverKey)
        assertEquals(51820, a.port)
        assertEquals("read back: wg0 has 3 peers · no handshake yet", a.readBack.en())
        assertEquals(emptyList<String>(), a.warnings.map { it.en() })
        assertTrue(router.dirs.isEmpty())
        assertEquals("10.8.0.3/32", router.peers["wgpeer_vivek_phone"]?.get("allowed_ips"))
        assertEquals(WgAddKeys.PUB, router.peers["wgpeer_vivek_phone"]?.get("public_key"))
        // The order: batch, ifup, re-read, fetch.
        val order = router.execs.filter { !it.startsWith("echo ${Commands.SECTION} now") }
        assertEquals("uci batch && uci commit network", order[order.indexOfFirst { it.startsWith("uci batch") }])
        assertTrue(order.indexOf(Commands.wgUp("wg0")) < order.indexOfFirst { it.startsWith("d='/tmp/") })

        // The key: in the QR payload, nowhere else; never sent to the router; never in what is shown.
        assertTrue(a.payload()!!.contains("PrivateKey = ${WgAddKeys.PRIV}\n"))
        assertFalse(router.sent().contains(WgAddKeys.PRIV))
        assertFalse(s.visible().contains(WgAddKeys.PRIV))

        s.finishAdd()
        assertNull(s.addStep)
    }

    @Test
    fun `a down interface isn't started, and the page says so`() = runTest {
        val router = WgAddRouter(target).apply { up = false }
        val s = store(router)
        s.fill()
        assertFalse((s.addStep as WgAddStep.Form).prep.up)
        assertTrue(s.applyAdd())
        val a = (s.addStep as WgAddStep.Added).added
        assertFalse(router.execs.contains(Commands.wgUp("wg0")))
        assertNotNull(a.key)
        assertEquals("read back: wg0 has 3 peers · wg0 is down: Start it on the WireGuard page to connect", a.readBack.en())
    }

    @Test
    fun `a refused batch stays on the form, and the keys stay for Cancel`() = runTest {
        val router = WgAddRouter(target).apply { batchFails = true }
        val s = store(router)
        s.fill()
        assertFalse(s.applyAdd())
        assertTrue(s.addStep is WgAddStep.Form)
        assertTrue(s.addOutcome!!.en().contains("uci refused the batch (exit 1): uci: Invalid argument"))
        assertEquals(1, router.dirs.size)
        assertFalse(router.execs.any { it.startsWith("d='/tmp/") })
        s.cancelAdd()
        assertTrue(router.dirs.isEmpty())
    }

    @Test
    fun `wg not loading the peer is a warning, not a failure, since uci has it`() = runTest {
        val router = WgAddRouter(target).apply { ifupLoads = false }
        val s = store(router)
        s.fill()
        assertTrue(s.applyAdd())
        val a = (s.addStep as WgAddStep.Added).added
        assertFalse(a.live)
        assertTrue(a.warnings.single().en().contains("wg show doesn't list it on wg0"))
        assertNotNull(a.key)
    }

    @Test
    fun `a fetch that drops can be tried again, and the key comes once`() = runTest {
        val router = WgAddRouter(target).apply { dropOnFetch = true }
        val s = store(router)
        s.fill()
        assertTrue(s.applyAdd())
        var a = (s.addStep as WgAddStep.Added).added
        assertNull(a.key)
        assertTrue(a.canRetry)
        assertTrue(a.fetchError!!.en().startsWith("The peer is added, but the key couldn't be fetched"))
        assertNull(a.payload())
        s.retryFetch()
        a = (s.addStep as WgAddStep.Added).added
        assertEquals(WgAddKeys.PRIV, a.key?.reveal())
        assertFalse(router.sent().contains(WgAddKeys.PRIV))
    }

    /**
     * The change journal (#25) gets the add, as the review showed it, with its verdict. The new
     * peer's private key never reaches it: not on a clean add, not when the fetch drops and is
     * retried, not when the batch is refused.
     */
    @Test
    fun `the change journal lists the add and never the private key`() = runTest {
        val setups: List<(WgAddRouter) -> Unit> = listOf({}, { it.dropOnFetch = true }, { it.batchFails = true }, { it.dropOnIfup = true })
        setups.forEach { setup ->
            val router = WgAddRouter(target).apply(setup)
            val sink = ListSink()
            val session = session(router).also { it.journal = testJournal(sink) }
            val s = WireGuardStore(session, settleStepMs = 1, settleTries = 3).also { it.load() }
            s.fill()
            s.applyAdd()
            s.retryFetch()
            s.finishAdd()
            val e = sink.entries.single()
            assertEquals(JournalArea.Vpn, e.area)
            assertEquals("Add peer vivek-phone to wg0", e.title)
            assertTrue(e.diff.contains("+ network.wgpeer_vivek_phone.allowed_ips='10.8.0.3/32'"))
            assertFalse("journal carried the key: ${e.everything()}", e.everything().contains(WgAddKeys.PRIV))
        }
    }

    @Test
    fun `Done without the key deletes the router's copy`() = runTest {
        val router = WgAddRouter(target).apply { dropOnFetch = true }
        val s = store(router)
        s.fill()
        s.applyAdd()
        assertEquals(1, router.dirs.size)
        s.finishAdd()
        assertTrue(router.dirs.isEmpty())
    }

    @Test
    fun `a key that isn't the public key's private half is never shown`() = runTest {
        val router = WgAddRouter(target).apply { keyInFolder = WgAddKeys.SERVER_PRIV }
        val s = store(router)
        s.fill()
        assertTrue(s.applyAdd())
        val a = (s.addStep as WgAddStep.Added).added
        assertNull(a.key)
        assertFalse(a.canRetry)
        assertTrue(a.fetchError!!.en().contains("isn't the private half"))
        assertFalse(s.visible().contains(WgAddKeys.SERVER_PRIV))
    }

    @Test
    fun `Done deletes a wrong key's folder when its delete after the fetch was lost`() = runTest {
        val router = WgAddRouter(target).apply { keyInFolder = WgAddKeys.SERVER_PRIV; dropOnDiscard = true }
        val s = store(router)
        s.fill()
        assertTrue(s.applyAdd())
        val a = (s.addStep as WgAddStep.Added).added
        assertFalse(a.canRetry)
        assertFalse(a.routerCopyGone)
        assertEquals(1, router.dirs.size)
        s.finishAdd()
        assertTrue(router.dirs.isEmpty())
    }

    @Test
    fun `a link that goes with ifup leaves the form, and Apply again writes the same peer and fetches the key`() = runTest {
        val router = WgAddRouter(target).apply { dropOnIfup = true }
        val s = store(router)
        s.fill()
        assertFalse(s.applyAdd())
        assertTrue(s.addStep is WgAddStep.Form)
        assertTrue(s.addOutcome!!.en(), s.addOutcome!!.en().contains("Apply again"))
        // The link is back.
        router.isConnected = true
        router.dropOnIfup = false
        assertTrue(s.applyAdd())
        assertEquals(1, router.peers.size)
        assertEquals(WgAddKeys.PRIV, (s.addStep as WgAddStep.Added).added.key?.reveal())
        assertEquals(2, router.stdins.size)
        assertEquals(router.stdins[0], router.stdins[1])
    }

    @Test
    fun `an invalid form doesn't apply and sends nothing`() = runTest {
        val router = WgAddRouter(target)
        val s = store(router)
        s.openAdd("wg0")
        s.editAdd { it.copy(name = "x';reboot;'") }
        assertFalse(s.applyAdd())
        assertTrue(router.stdins.isEmpty())
    }

    @Test
    fun `a fetch whose reply is lost leaves the key on the router, and Fetch the key again gets it`() = runTest {
        val router = WgAddRouter(target).apply { loseFetchReply = true }
        val s = store(router)
        s.fill()
        assertTrue(s.applyAdd())
        var a = (s.addStep as WgAddStep.Added).added
        assertNull(a.key)
        assertTrue(a.canRetry)
        assertEquals(1, router.dirs.size)
        s.retryFetch()
        a = (s.addStep as WgAddStep.Added).added
        assertEquals(WgAddKeys.PRIV, a.key?.reveal())
        // Checked, then deleted by a second command.
        assertTrue(a.routerCopyGone)
        assertTrue(router.dirs.isEmpty())
        val fetch = router.execs.indexOfLast { it.startsWith("d='/tmp/") }
        assertTrue(router.execs.drop(fetch + 1).any { it.startsWith("rm -rf '/tmp/wrtpulse-wg.") })
    }

    @Test
    fun `a session the app let go during Apply isn't dialled again for the re-reads or the fetch`() = runTest {
        val router = WgAddRouter(target)
        val session = session(router)
        val s = store(router, session)
        s.fill()
        router.onIfup = { kotlinx.coroutines.runBlocking { session.disconnect() } }
        assertFalse(s.applyAdd())
        assertTrue(s.addOutcome!!.en(), s.addOutcome!!.en().contains("disconnected from the router"))
        val afterIfup = router.execs.drop(router.execs.indexOf(Commands.wgUp("wg0")) + 1)
        assertEquals(emptyList<String>(), afterIfup)
        assertFalse(router.isConnected)
        assertEquals(1, router.dirs.size)
    }

    @Test
    fun `a write whose reply was lost still gets its ifup once the re-read shows the batch landed`() = runTest {
        val router = WgAddRouter(target).apply { dropAfterWrite = true }
        val s = store(router)
        s.fill()
        assertTrue(s.applyAdd())
        val a = (s.addStep as WgAddStep.Added).added
        assertTrue(router.execs.contains(Commands.wgUp("wg0")))
        assertTrue(a.live)
        assertEquals("read back: wg0 has 3 peers · no handshake yet", a.readBack.en())
        assertTrue(a.warnings.single().en().startsWith("The link dropped during the write"))
        assertNotNull(a.key)
    }

    @Test
    fun `the demo's Back while the keys are made isn't undone when they are`() = runTest {
        val demo = DemoWgPeers()
        val open = launch { demo.openAdd("wg0") }
        runCurrent()
        assertTrue(demo.addStep is WgAddStep.Making)
        demo.cancelAdd()
        advanceUntilIdle()
        open.join()
        assertNull(demo.addStep)
    }

    @Test
    fun `the demo runs the whole flow on the phone`() = runTest {
        val demo = DemoWgPeers()
        demo.openAdd("wg0")
        val f = demo.addStep as WgAddStep.Form
        assertEquals("10.8.0.3/32", f.draft.address)
        demo.editAdd { it.copy(name = "vivek-phone") }
        assertTrue(demo.applyAdd())
        val a = (demo.addStep as WgAddStep.Added).added
        val key = a.key!!.reveal()
        assertEquals(f.prep.publicKey, WgAdd.publicOf(key))
        assertTrue(a.payload()!!.contains("Endpoint = home-gw.duckdns.org:51820"))
        assertEquals("read back: wg0 has 3 peers · no handshake yet", a.readBack.en())
        assertFalse(a.shown().contains(key))
        demo.finishAdd()
        assertNull(demo.addStep)
    }
}
