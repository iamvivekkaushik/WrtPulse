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
import com.vivekkaushik.wrtpulse.ops.Ddns
import com.vivekkaushik.wrtpulse.ops.DdnsProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Distinctive enough that finding it anywhere means it leaked there. */
private const val CANARY = "Zq7canaryDDNStoken42"

private const val DUMP = """{"interface":[
 {"interface":"lan","up":true,"proto":"static","device":"br-lan","l3_device":"br-lan"},
 {"interface":"wan","up":true,"proto":"pppoe","device":"eth1","l3_device":"pppoe-wan","metric":0,
  "ipv4-address":[{"address":"82.44.19.7","mask":32}],
  "route":[{"target":"0.0.0.0","mask":0,"nexthop":"100.64.0.1"}]}
]}"""

/**
 * A router with ddns-scripts, as far as the page goes. uci takes the batch from stdin at once
 * (or holds it uncommitted, when the commit fails); stop and start end and start an updater per
 * enabled section, as 2.8.7's procd init script does. The read prints what the allow-listed read
 * would: passwords only as set. Every command and every stdin is recorded.
 */
private class DdnsRouter(override val target: SshTarget) : SshConnection {
    val execs = mutableListOf<String>()
    val stdins = mutableListOf<String>()
    var installed = true
    var boot = false
    var caBundle = true
    val providers = mutableSetOf("duckdns.org", "dynv6.com")

    /** section → options. A LuCI-made DuckDNS service to start with, its password the canary. */
    val uci = linkedMapOf(
        "myddns" to linkedMapOf(
            "enabled" to "1", "service_name" to "duckdns.org", "lookup_host" to "home-gw.duckdns.org",
            "domain" to "home-gw.duckdns.org", "username" to "NA", "password" to CANARY,
            "interface" to "wan", "ip_source" to "network", "ip_network" to "wan",
        ),
    )
    var uncommitted = 0
    var uptime = 50_000L
    val pids = mutableMapOf("myddns" to 4000L)
    val ips = mutableMapOf("myddns" to "82.44.19.7")
    val updates = mutableMapOf("myddns" to 40_000L)
    val log = mutableListOf<String>()

    var commitFails = false
    var startFails = false
    var updateAccepted = true
    /** The provider answers only after this many re-reads; the old updater's SIGTERM notice is logged first. */
    var slowReads = 0
    private var pending: String? = null
    var dropOnApply = false
    private var nextPid = 5000L

    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override var isConnected = true

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        if (!isConnected) throw SshException.Disconnected()
        execs += command
        uptime += 1
        return when {
            command == Commands.DDNS_STATE -> {
                pending?.let { sec -> if (slowReads-- <= 0) { updates[sec] = uptime; pending = null } }
                ExecResult(state(), "", 0)
            }
            command.startsWith("d=\$(uci -q get ddns.global.ddns_rundir)") -> updateNow(command)
            command == Commands.ddnsPlan(Ddns.PACKAGE) -> ExecResult(PLAN, "", 0)
            command == Commands.ddnsInstall(Ddns.PACKAGE) -> {
                installed = true
                ExecResult("", "", 0)
            }
            else -> ExecResult("", "unexpected: $command", 127)
        }
    }

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long): ExecResult {
        if (!isConnected) throw SshException.Disconnected()
        execs += command
        stdins += String(input)
        if (!command.startsWith("/etc/init.d/ddns stop </dev/null")) return ExecResult("", "unexpected: $command", 127)
        pids.clear()
        String(input).lines().filter { it.isNotBlank() }.forEach { line ->
            Regex("^set ddns\\.(\\w+)=service$").find(line)?.let { uci.getOrPut(it.groupValues[1]) { linkedMapOf() } }
            Regex("^set ddns\\.(\\w+)\\.(\\w+)='(.*)'$").find(line)?.let { m ->
                uci.getOrPut(m.groupValues[1]) { linkedMapOf() }[m.groupValues[2]] = m.groupValues[3]
            }
            Regex("^delete ddns\\.(\\w+)$").find(line)?.let { uci.remove(it.groupValues[1]) }
        }
        if (dropOnApply) {
            isConnected = false
            throw SshException.Disconnected()
        }
        val r = if (commitFails) {
            uncommitted = 3
            1
        } else {
            if (command.contains("&& /etc/init.d/ddns enable")) boot = true
            0
        }
        if (!startFails) uci.filter { it.value["enabled"] == "1" }.keys.forEach { pids[it] = nextPid++ }
        return ExecResult("", if (r == 0) "" else "uci: I/O error", r)
    }

    private fun updateNow(command: String): ExecResult {
        val section = Regex("start '(\\w+)'").find(command)?.groupValues?.get(1) ?: return ExecResult("", "?", 1)
        updates.remove(section)
        pids[section]?.let { old ->
            log += "Fri Dec  5 19:31:05 2026 user.notice ddns-scripts[$old]: $section: PID '$old' terminated by 'SIGTERM' at 2026-12-05 19:31"
        }
        pids[section] = nextPid++
        if (slowReads > 0) {
            pending = section
        } else if (updateAccepted) {
            updates[section] = uptime
        } else {
            log += "Fri Dec  5 19:31:07 2026 user.err ddns-scripts[${pids[section]}]: $section: IP update not accepted by DDNS Provider"
        }
        return ExecResult("", "", 0)
    }

    fun state(): String = buildString {
        fun section(name: String, body: String) = append("${Commands.SECTION} $name\n").append(body).append("\n")
        section("ddns", if (installed) "present 2.8.7-1" else "")
        section("procd", "procd")
        section("boot", if (boot) "enabled" else "")
        section("providers", providers.joinToString("\n"))
        section("tls", (if (caBundle) "ca\n" else "") + "uclient-fetch\nustream-ssl")
        section("uci", if (!installed) "" else "ddns.global=ddns\n" + uci.entries.joinToString("") { (name, opts) ->
            "ddns.$name=service\n" + opts.entries.joinToString("") { (k, v) ->
                if (k == "password" || k == "update_url") "ddns.$name.$k='${Ddns.SECRET_MARK}'\n" else "ddns.$name.$k='$v'\n"
            }
        })
        section("changes", "$uncommitted")
        section("uptime", "$uptime")
        section("now", "1764950000")
        section("run", buildString {
            ips.forEach { (s, ip) -> append("$s.ip $ip\n") }
            updates.forEach { (s, at) -> append("$s.update $at\n") }
            pids.forEach { (s, pid) -> append("$s.pid $pid alive\n") }
        })
        section("dump", DUMP)
        section("fw", "firewall.@zone[1]=zone\nfirewall.@zone[1].name='wan'\nfirewall.@zone[1].network='wan' 'wan6'")
        section("log", log.joinToString("\n"))
    }

    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> = emptyFlow()
    override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
    override fun close() {
        isConnected = false
    }

    companion object {
        val PLAN = listOf(
            "${Commands.SECTION} pm", "apk",
            "${Commands.SECTION} plan",
            "(1/2) Installing ddns-scripts-services (2.8.7-r1)",
            "(2/2) Installing ddns-scripts (2.8.7-r1)",
            "${Commands.SECTION} sizes", "ddns-scripts-services|60 KiB", "ddns-scripts|58 KiB",
            "${Commands.SECTION} df", "/dev/root  102400  20480  81920  20% /overlay",
        ).joinToString("\n")
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DdnsStoreTest {

    private val target = SshTarget("192.168.1.1", identity = "home")

    private fun session(router: DdnsRouter) = RouterSession(
        target,
        object : SshClient {
            override suspend fun probeHostKey(target: SshTarget) = router.hostKey
            override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
                if (router.isConnected) router else throw SshException.Unreachable(target, null)
        },
        credentials = { SshAuth.Password("x".toCharArray()) },
        maxAttempts = 1,
    )

    private fun TestScope.store(router: DdnsRouter) =
        DdnsStore(session(router), this, settleStepMs = 10, settleTries = 3, updateStepMs = 10, updateTries = 3)

    /** Stages a new DuckDNS service with the canary as its token. */
    private fun DdnsStore.stageDuck(host: String = "lab"): String {
        val sec = addNew(DdnsProvider.DUCKDNS)!!
        edit(sec) { it.copy(host = host, secret = CANARY) }
        return sec
    }

    @Test
    fun `the read brings back no secret and the service's state`() = runTest {
        val router = DdnsRouter(target)
        val store = store(router)
        store.load()
        val s = store.state!!
        assertFalse(s.toString().contains(CANARY))
        val svc = s.services.single()
        assertTrue(svc.passwordSet)
        assertEquals("82.44.19.7", Ddns.registered(s, svc))
        assertEquals(listOf("home-gw.duckdns.org"), store.endpointHosts())
    }

    @Test
    fun `a new service applies through stdin, and the re-read confirms it`() = runTest {
        val router = DdnsRouter(target)
        val store = store(router)
        store.load()
        val sec = store.stageDuck()
        assertEquals("duckdns", sec)
        assertEquals(emptyList<String>(), store.problems())
        assertEquals(1, store.pendingCount)
        assertTrue(store.shownOps().contains("set ddns.duckdns.password='${Ddns.MASK}'"))
        assertTrue(store.apply())
        assertTrue(store.outcome!!.message.en(), store.outcome!!.ok)
        assertTrue(store.outcome!!.message.en().contains("ddns.duckdns reads enabled '1', lookup_host 'lab.duckdns.org', password set"))
        assertEquals(emptyMap<String, Any>(), store.staged)
        assertEquals(CANARY, router.uci["duckdns"]?.get("password"))
        assertTrue(router.boot)
        assertEquals(1, router.stdins.size)
        assertTrue(router.stdins.single().contains("set ddns.duckdns.password='$CANARY'"))
        router.execs.forEach { assertFalse(it, it.contains(CANARY)) }
        assertEquals(listOf("home-gw.duckdns.org", "lab.duckdns.org"), store.endpointHosts())
    }

    /** The change journal (#25): the batch as the page shows it and the verdict; the token never. */
    @Test
    fun `the change journal lists Apply and Update now and never the token`() = runTest {
        val scenarios: List<(DdnsRouter) -> Unit> = listOf({}, { it.commitFails = true }, { it.dropOnApply = true })
        scenarios.forEach { prepare ->
            val router = DdnsRouter(target)
            val sink = ListSink()
            val session = session(router).also { it.journal = testJournal(sink) }
            val store = DdnsStore(session, this, settleStepMs = 10, settleTries = 3, updateStepMs = 10, updateTries = 3)
            store.load()
            store.stageDuck()
            store.edit("myddns") { it.copy(secret = "$CANARY-2") }
            prepare(router)
            store.apply()
            val e = sink.entries.single()
            assertEquals(JournalArea.Network, e.area)
            assertEquals(if (store.outcome!!.ok) JournalResult.Kept else JournalResult.Failed, e.result)
            assertTrue(e.everything(), e.diff.any { it.startsWith("+ ddns.duckdns.password=") })
            assertFalse(e.everything(), e.everything().contains(CANARY))
        }
        val router = DdnsRouter(target)
        val sink = ListSink()
        val store = DdnsStore(session(router).also { it.journal = testJournal(sink) }, this, settleStepMs = 10, settleTries = 3, updateStepMs = 10, updateTries = 3)
        store.load()
        store.updateNow("myddns")
        assertEquals("Dynamic DNS: update myddns now", sink.entries.single().title)
    }

    @Test
    fun `the token never shows in a command, a message, the state or a shown line`() = runTest {
        val scenarios: List<(DdnsRouter) -> Unit> = listOf(
            {},
            { it.commitFails = true },
            { it.startFails = true },
            { it.dropOnApply = true },
        )
        scenarios.forEach { prepare ->
            val router = DdnsRouter(target)
            val store = store(router)
            store.load()
            store.stageDuck()
            // A retyped token on the existing service too.
            store.edit("myddns") { it.copy(secret = "$CANARY-2") }
            prepare(router)
            store.shownOps().forEach { assertFalse(it, it.contains(CANARY)) }
            store.apply()
            listOfNotNull(store.outcome?.message?.en(), store.error?.en(), store.state?.toString()).forEach {
                assertFalse(it, it.contains(CANARY))
            }
            store.shownOps().forEach { assertFalse(it, it.contains(CANARY)) }
            router.execs.forEach { assertFalse(it, it.contains(CANARY)) }
            assertTrue(router.stdins.isEmpty() || router.stdins.single().contains(CANARY))
        }
    }

    @Test
    fun `switching a service off writes enabled alone and its updater stops`() = runTest {
        val router = DdnsRouter(target)
        val store = store(router)
        store.load()
        store.toggle("myddns")
        assertEquals(listOf("set ddns.myddns.enabled='0'"), store.shownOps())
        assertTrue(store.apply())
        assertEquals("set ddns.myddns.enabled='0'\n", router.stdins.single())
        assertNull(router.pids["myddns"])
        assertTrue(store.outcome!!.message.en().contains("no updater runs for it"))
        // Switching back to what the router has unstages.
        store.toggle("myddns")
        store.toggle("myddns")
        assertTrue(store.staged.isEmpty())
    }

    @Test
    fun `a delete takes the section out and its updater with it`() = runTest {
        val router = DdnsRouter(target)
        val store = store(router)
        store.load()
        store.remove("myddns")
        assertTrue(store.removing("myddns"))
        assertEquals(listOf("delete ddns.myddns"), store.shownOps())
        assertTrue(store.apply())
        assertFalse(router.uci.containsKey("myddns"))
        assertTrue(store.outcome!!.message.en().contains("ddns.myddns is gone"))
        // Nothing on: rc.d isn't enabled for it.
        assertFalse(router.boot)
    }

    @Test
    fun `a failed commit keeps the change staged and says so`() = runTest {
        val router = DdnsRouter(target).apply { commitFails = true }
        val store = store(router)
        store.load()
        store.toggle("myddns")
        assertFalse(store.apply())
        assertTrue(store.outcome!!.message.en(), store.outcome!!.message.en().contains("uci changes ddns still lists 3 lines"))
        assertTrue(store.outcome!!.message.en().contains("The command exited 1: uci: I/O error"))
        assertEquals(setOf("myddns"), store.staged.keys)
    }

    @Test
    fun `an updater that doesn't start is reported, the uci change kept`() = runTest {
        val router = DdnsRouter(target).apply { startFails = true }
        val store = store(router)
        store.load()
        store.stageDuck()
        assertFalse(store.apply())
        assertTrue(store.outcome!!.message.en(), store.outcome!!.message.en().contains("no updater runs for duckdns"))
        // uci holds it, so it isn't staged again.
        assertTrue(store.staged.isEmpty())
    }

    @Test
    fun `a token the shell can't carry stops Apply before anything runs`() = runTest {
        val router = DdnsRouter(target)
        val store = store(router)
        store.load()
        val sec = store.addNew(DdnsProvider.DUCKDNS)!!
        store.edit(sec) { it.copy(host = "lab", secret = "a'\$(reboot)'") }
        assertTrue(store.problems().single().en().startsWith("duckdns: The token can't hold"))
        assertFalse(store.apply())
        assertTrue(router.stdins.isEmpty())
    }

    @Test
    fun `a missing CA bundle or provider file blocks Apply until installed`() = runTest {
        val router = DdnsRouter(target).apply { caBundle = false }
        val store = store(router)
        store.load()
        val sec = store.addNew(DdnsProvider.CLOUDFLARE)!!
        store.edit(sec) { it.copy(host = "vpn.example.com", zone = "example.com", secret = "tok") }
        val p = store.problems().map { it.en() }
        assertTrue(p.toString(), p.any { it.contains("ddns-scripts-cloudflare") })
        assertTrue(p.toString(), p.any { it.contains("ca-bundle") })
        assertFalse(store.apply())
    }

    @Test
    fun `another provider moves a new section to its own name`() = runTest {
        val router = DdnsRouter(target)
        val store = store(router)
        store.load()
        val sec = store.addNew()!!
        val moved = store.setProvider(sec, DdnsProvider.DYNV6)
        assertEquals("dynv6", moved)
        assertEquals(setOf("dynv6"), store.staged.keys)
        assertEquals(DdnsProvider.DYNV6, store.draft("dynv6")?.provider)
        // An existing section keeps its provider.
        assertEquals("myddns", store.setProvider("myddns", DdnsProvider.DYNV6))
        // A new one dropped with Delete is just unstaged.
        store.remove("dynv6")
        assertTrue(store.staged.isEmpty())
    }

    @Test
    fun `update now goes by the update file the updater writes`() = runTest {
        val router = DdnsRouter(target)
        val store = store(router)
        store.load()
        assertTrue(store.updateNow("myddns"))
        assertTrue(router.execs.contains(Commands.ddnsUpdateNow("myddns")))
        assertTrue(store.updateOutcome!!.second.message.en(), store.updateOutcome!!.second.message.en().startsWith("Sent: the provider took 82.44.19.7"))
        assertNull(store.updating)
    }

    @Test
    fun `update now says what the updater logged when the provider refused`() = runTest {
        val router = DdnsRouter(target).apply { updateAccepted = false }
        val store = store(router)
        store.load()
        assertFalse(store.updateNow("myddns"))
        assertEquals("The update didn't go through: IP update not accepted by DDNS Provider", store.updateOutcome!!.second.message.en())
    }

    @Test
    fun `the old updater's SIGTERM notice isn't taken for a failed update`() = runTest {
        val router = DdnsRouter(target).apply { slowReads = 2 }
        val store = store(router)
        store.load()
        assertTrue(store.updateOutcome?.second?.message?.en(), store.updateNow("myddns"))
        assertTrue(router.log.any { "terminated by 'SIGTERM'" in it })
        assertTrue(store.updateOutcome!!.second.message.en().startsWith("Sent:"))
    }

    @Test
    fun `a fatal updater line still fails the update`() {
        assertTrue(DdnsStore.failure("ddns-scripts[5001]: myddns: No valid IP found - TERMINATE"))
        assertFalse(DdnsStore.failure("ddns-scripts[4000]: myddns: PID '4000' terminated by 'SIGTERM' at 2026-12-05 19:31"))
        assertTrue(DdnsStore.failure("ddns-scripts[5001]: myddns: IP update not accepted by DDNS Provider"))
    }

    @Test
    fun `update now isn't offered for a service that is off or being applied`() = runTest {
        val router = DdnsRouter(target)
        router.uci["myddns"]!!["enabled"] = "0"
        val store = store(router)
        store.load()
        assertFalse(store.updateNow("myddns"))
        assertTrue(router.execs.none { it == Commands.ddnsUpdateNow("myddns") })
    }

    @Test
    fun `installing ddns-scripts is confirmed by the re-read`() = runTest {
        val router = DdnsRouter(target).apply { installed = false }
        val store = store(router)
        store.load()
        assertFalse(store.state!!.installed)
        val plan = store.planInstall(Ddns.PACKAGE)
        assertNull(plan.problem)
        assertEquals(2, plan.packages.size)
        assertTrue(store.install(Ddns.PACKAGE).text.en().startsWith("Installed — ddns-scripts 2.8.7-1 is there."))
        assertTrue(store.state!!.installed)
    }
}
