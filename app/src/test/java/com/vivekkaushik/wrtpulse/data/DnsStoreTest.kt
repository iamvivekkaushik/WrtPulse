package com.vivekkaushik.wrtpulse.data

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
import com.vivekkaushik.wrtpulse.ops.Dns
import com.vivekkaushik.wrtpulse.ops.DnsMode
import com.vivekkaushik.wrtpulse.ops.DnsPreset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import com.vivekkaushik.wrtpulse.text.UiText
import com.vivekkaushik.wrtpulse.text.en
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A router for the DNS page: netifd writing the resolv file from each uplink's peerdns and dns,
 * dnsmasq's options, and https-dns-proxy doing to them what its init script does — start backs
 * up `server`/`noresolv` and points dnsmasq at each instance's listener, stop puts them back.
 * uci takes the batch from stdin. A lookup answers when dnsmasq has someone to ask.
 */
private class DnsRouter(override val target: SshTarget) : SshConnection {
    val execs = mutableListOf<String>()
    val stdins = mutableListOf<String>()

    class Iface(val proto: String, var peerdns: String? = null, val dns: MutableList<String> = mutableListOf(), val isp: List<String> = emptyList())

    val ifaces = linkedMapOf(
        "wan" to Iface("pppoe", isp = listOf("194.168.4.100", "194.168.8.100")),
        "wan6" to Iface("dhcpv6", isp = listOf("2a02:8000::1")),
    )

    var noresolv: String? = null
    val server = mutableListOf<String>()
    val dohServer = mutableListOf<String>()
    var backupServer: MutableList<String>? = null
    var backupNoresolv: String? = null

    var installed = false
    var running = false
    var boot = false

    /** section → (resolver_url, bootstrap_dns, listen_port) */
    val instances = linkedMapOf<String, Triple<String, String, String>>()

    var commitFails = false

    /** Uncommitted dhcp lines left from the shell, which no Apply here commits. */
    var strayDhcp = 0

    /** Names that don't exist: nslookup answers NXDOMAIN for them. */
    val nxdomain = mutableSetOf<String>()

    /** netifd hasn't rewritten the resolv file for this many reads after a reload. */
    var resolvLag = 0
    private var resolvSeen: List<String>? = null

    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override var isConnected = true

    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        if (!isConnected) throw SshException.Disconnected()
        execs += command
        return when {
            command == Commands.DNS_STATE -> ExecResult(state(), "", 0)
            command.contains("nslookup '") -> lookup(command)
            command == Commands.dnsPlan(Dns.DOH_PACKAGE) -> ExecResult(PLAN, "", 0)
            command == Commands.dnsInstall(Dns.DOH_PACKAGE) -> {
                installed = true
                instances["cfg026a8b"] = Triple("https://cloudflare-dns.com/dns-query", "1.1.1.1,1.0.0.1", "5053")
                instances["cfg036a8b"] = Triple("https://dns.google/dns-query", "8.8.8.8,8.8.4.4", "5054")
                // OpenWrt's postinst: enable and start.
                boot = true
                start()
                ExecResult("", "", 0)
            }
            command.contains("https-dns-proxy") && command.endsWith("exit \$r") -> run(command, "")
            else -> ExecResult("", "unexpected: $command", 127)
        }
    }

    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long): ExecResult {
        if (!isConnected) throw SshException.Disconnected()
        execs += command
        stdins += String(input)
        return run(command, String(input))
    }

    private fun run(command: String, batch: String): ExecResult {
        if (!command.endsWith("exit \$r")) return ExecResult("", "unexpected: $command", 127)
        if (command.contains("${Commands.DOH_INIT} stop")) stop()
        if (command.contains("${Commands.DOH_INIT} disable")) boot = false
        var r = 0
        if (command.contains("uci batch")) {
            batch.lines().filter { it.isNotBlank() }.forEach { line -> applyLine(line) }
            if (commitFails) r = 1
        }
        if (r == 0 && command.contains("${Commands.DOH_INIT} enable")) boot = true
        if (r == 0 && command.contains("${Commands.DOH_INIT} start")) start()
        if (command.contains("network reload")) resolvSeen = null
        return ExecResult("", if (r == 0) "" else "uci: I/O error", r)
    }

    private fun applyLine(line: String) {
        Regex("^set network\\.(\\w+)\\.peerdns='(\\d)'$").find(line)?.let { ifaces[it.groupValues[1]]!!.peerdns = it.groupValues[2]; return }
        Regex("^delete network\\.(\\w+)\\.peerdns$").find(line)?.let { ifaces[it.groupValues[1]]!!.peerdns = null; return }
        Regex("^delete network\\.(\\w+)\\.dns$").find(line)?.let { ifaces[it.groupValues[1]]!!.dns.clear(); return }
        Regex("^add_list network\\.(\\w+)\\.dns='(.+)'$").find(line)?.let { ifaces[it.groupValues[1]]!!.dns += it.groupValues[2]; return }
        Regex("^set https-dns-proxy\\.(\\w+)\\.(resolver_url|bootstrap_dns)='(.+)'$").find(line)?.let { m ->
            val (sec, opt, v) = m.destructured
            val old = instances[sec]!!
            instances[sec] = if (opt == "resolver_url") old.copy(first = v) else old.copy(second = v)
            return
        }
        Regex("^delete https-dns-proxy\\.(\\w+)$").find(line)?.let { instances.remove(it.groupValues[1]); return }
        error("unhandled line $line")
    }

    /** The init script's start: backup once, noresolv, a server per instance. */
    private fun start() {
        if (!installed) return
        if (backupNoresolv == null) {
            backupNoresolv = noresolv ?: "-1"
            noresolv = "1"
        }
        if (backupServer == null) {
            backupServer = server.toMutableList()
            server.removeAll { !it.contains('/') && !it.contains('#') }
        }
        instances.values.forEach { (_, _, port) ->
            val e = "127.0.0.1#$port"
            if (e !in server) server += e
            if (e !in dohServer) dohServer += e
        }
        running = true
    }

    /** The init script's stop: put dnsmasq back. */
    private fun stop() {
        running = false
        backupNoresolv?.let { noresolv = if (it == "-1") null else it }
        backupNoresolv = null
        backupServer?.let { b ->
            dohServer.forEach { server.remove(it) }
            dohServer.clear()
            b.forEach { if (it !in server) server += it }
        }
        backupServer = null
    }

    private fun resolvNow(): List<String> = buildList {
        ifaces.forEach { (name, i) ->
            val list = (if (i.peerdns != "0") i.isp else emptyList()) + i.dns
            if (list.isNotEmpty()) {
                add("# Interface $name")
                list.forEach { add("nameserver $it") }
            }
        }
    }

    private fun resolvRead(): List<String> {
        val now = resolvNow()
        val seen = resolvSeen
        if (seen == null && resolvLag > 0) {
            resolvLag--
            return previous ?: now
        }
        resolvSeen = now
        previous = now
        return now
    }

    private var previous: List<String>? = null

    fun upstreams(): List<String> =
        if (noresolv == "1") server.filter { !it.startsWith("/") }
        else server.filter { !it.startsWith("/") } + resolvNow().filter { it.startsWith("nameserver") }

    private fun lookup(command: String): ExecResult {
        val name = Regex("nslookup '([^']+)'").find(command)!!.groupValues[1]
        val up = upstreams()
        val proxyDead = up.any { it.startsWith("127.0.0.1#") } && !running
        val out = if (up.isEmpty() || proxyDead) ";; connection timed out; no servers could be reached"
        else if (name in nxdomain) "Server:\t\t127.0.0.1\nAddress:\t127.0.0.1:53\n\n** server can't find $name: NXDOMAIN\n"
        else "Server:\t\t127.0.0.1\nAddress:\t127.0.0.1:53\n\nNon-authoritative answer:\nName:\t$name\nAddress: 64.226.122.113\n"
        return ExecResult(
            listOf("t0" to "1000.10", "out" to out, "t1" to "1000.41", "rc" to "0")
                .joinToString("") { (n, b) -> "${Commands.SECTION} $n\n$b\n" },
            "", 0,
        )
    }

    fun state(): String = buildString {
        fun section(name: String, body: String) = append("${Commands.SECTION} $name\n").append(body).append("\n")
        fun q(list: List<String>) = list.joinToString(" ") { "'$it'" }
        section("pkg", if (installed) "present 2026.05.06-r1" else "")
        section("pids", if (running) instances.keys.mapIndexed { i, _ -> 2200 + i }.joinToString(" ") else "")
        section("boot", if (boot) "enabled" else "")
        section("hdp", if (!installed) "" else buildString {
            append("https-dns-proxy.config=main\nhttps-dns-proxy.config.dnsmasq_config_update='*'\nhttps-dns-proxy.config.force_dns='1'\n")
            instances.forEach { (sec, v) ->
                append("https-dns-proxy.$sec=https-dns-proxy\n")
                append("https-dns-proxy.$sec.resolver_url='${v.first}'\n")
                append("https-dns-proxy.$sec.bootstrap_dns='${v.second}'\n")
                append("https-dns-proxy.$sec.listen_port='${v.third}'\n")
            }
        })
        section("net", buildString {
            append("network.lan=interface\nnetwork.lan.proto='static'\n")
            ifaces.forEach { (name, i) ->
                append("network.$name=interface\nnetwork.$name.proto='${i.proto}'\n")
                i.peerdns?.let { append("network.$name.peerdns='$it'\n") }
                if (i.dns.isNotEmpty()) append("network.$name.dns=${q(i.dns)}\n")
            }
        })
        section("dhcp", buildString {
            append("dhcp.cfg01411c=dnsmasq\n")
            noresolv?.let { append("dhcp.cfg01411c.noresolv='$it'\n") }
            if (server.isNotEmpty()) append("dhcp.cfg01411c.server=${q(server)}\n")
            if (dohServer.isNotEmpty()) append("dhcp.cfg01411c.doh_server=${q(dohServer)}\n")
            backupServer?.let { append("dhcp.cfg01411c.doh_backup_server=${if (it.isEmpty()) "''" else q(it)}\n") }
            backupNoresolv?.let { append("dhcp.cfg01411c.doh_backup_noresolv='$it'\n") }
        })
        section("resolv", "# file /tmp/resolv.conf.d/resolv.conf.auto\n" + resolvRead().joinToString("\n"))
        section("changes", "network ${if (commitFails) 3 else 0}\nhttps-dns-proxy 0\ndhcp $strayDhcp")
        section("dump", DUMP)
        section("fw", "firewall.cfg03dc81=zone\nfirewall.cfg03dc81.name='wan'\nfirewall.cfg03dc81.network='wan' 'wan6'")
    }

    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> = emptyFlow()
    override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
    override fun close() {
        isConnected = false
    }

    companion object {
        const val DUMP = """{"interface":[
 {"interface":"lan","up":true,"proto":"static","l3_device":"br-lan","ipv4-address":[{"address":"192.168.1.1","mask":24}]},
 {"interface":"wan","up":true,"proto":"pppoe","l3_device":"pppoe-wan","ipv4-address":[{"address":"82.44.19.7","mask":32}],
  "route":[{"target":"0.0.0.0","mask":0,"nexthop":"100.64.0.1"}]},
 {"interface":"wan6","up":true,"proto":"dhcpv6","l3_device":"pppoe-wan"}
]}"""

        val PLAN = listOf(
            "${Commands.SECTION} pm", "opkg",
            "${Commands.SECTION} plan",
            "Installing https-dns-proxy (2026.05.06-r1) to root...",
            "${Commands.SECTION} sizes", "https-dns-proxy|40960 B",
            "${Commands.SECTION} df", "/dev/root  102400  20480  81920  20% /overlay",
        ).joinToString("\n")
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DnsStoreTest {

    private val target = SshTarget("192.168.1.1", identity = "home")

    private fun session(router: DnsRouter) = RouterSession(
        target,
        object : SshClient {
            override suspend fun probeHostKey(target: SshTarget) = router.hostKey
            override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
                if (router.isConnected) router else throw SshException.Unreachable(target, null)
        },
        credentials = { SshAuth.Password("x".toCharArray()) },
        maxAttempts = 1,
    )

    private fun TestScope.store(router: DnsRouter) = DnsStore(session(router), this, settleStepMs = 10, settleTries = 3)

    @Test
    fun `ISP to Quad9 applies through stdin, re-reads and looks up`() = runTest {
        val router = DnsRouter(target)
        val store = store(router)
        store.load()
        assertEquals(DnsMode.ISP, store.draft()!!.mode)
        store.pickPreset(DnsPreset.QUAD9)
        assertEquals(4, store.pendingCount)
        assertEquals(emptyList<UiText>(), store.problems())
        assertTrue(store.apply())
        assertTrue(store.outcome!!.message.en(), store.outcome!!.ok)
        assertTrue(store.outcome!!.message.en(), store.outcome!!.message.en().contains("dnsmasq asks 9.9.9.9, 149.112.112.112"))
        assertTrue(store.outcome!!.message.en(), store.outcome!!.message.en().contains("the router answered 64.226.122.113"))
        assertNull(store.staged)
        assertEquals("0", router.ifaces["wan"]!!.peerdns)
        assertEquals(listOf("9.9.9.9", "149.112.112.112"), router.ifaces["wan"]!!.dns)
        assertEquals("0", router.ifaces["wan6"]!!.peerdns)
        assertEquals(1, router.stdins.size)
        assertTrue(router.execs.any { it.contains("uci commit network") && it.contains("network reload") })
        assertEquals(DnsMode.CUSTOM, Dns.savedMode(store.state!!))
    }

    @Test
    fun `the re-read waits for netifd to rewrite the resolv file`() = runTest {
        val router = DnsRouter(target)
        val store = store(router)
        store.load()
        store.pickPreset(DnsPreset.CLOUDFLARE)
        router.resolvLag = 1
        assertTrue(store.apply())
        assertTrue(store.outcome!!.ok)
    }

    @Test
    fun `a failed commit keeps the draft and says so`() = runTest {
        val router = DnsRouter(target)
        val store = store(router)
        store.load()
        store.pickPreset(DnsPreset.QUAD9)
        router.commitFails = true
        assertFalse(store.apply())
        assertFalse(store.outcome!!.ok)
        assertTrue(store.outcome!!.message.en(), store.outcome!!.message.en().contains("uncommitted"))
        assertTrue(store.outcome!!.message.en(), store.outcome!!.message.en().contains("exited 1"))
    }

    @Test
    fun `install says the proxy is already running, and DNS over HTTPS with Quad9 then applies`() = runTest {
        val router = DnsRouter(target)
        val store = store(router)
        store.load()
        assertEquals(1, Dns.problems(store.state!!, store.draft()!!.copy(mode = DnsMode.DOH, doh = DnsPreset.QUAD9)).size)
        assertTrue(store.planInstall().problem == null)
        val installed = store.install()
        assertTrue(installed.ok)
        val said = installed.text.en()
        assertTrue(said, said.startsWith("Installed") && said.contains("already running"))
        // The postinst start has pointed dnsmasq at Cloudflare and Google.
        assertEquals(DnsMode.DOH, store.draft()!!.mode)
        assertEquals(listOf("127.0.0.1#5053", "127.0.0.1#5054"), router.server)

        store.pickPreset(DnsPreset.QUAD9)
        assertTrue(store.steps()!!.stopDoh && store.steps()!!.startDoh)
        assertTrue(store.apply())
        assertTrue(store.outcome!!.message.en(), store.outcome!!.ok)
        assertEquals(listOf("cfg026a8b"), router.instances.keys.toList())
        assertEquals("https://dns.quad9.net/dns-query", router.instances["cfg026a8b"]!!.first)
        // The stop took Google's listener out before the start put Quad9's in.
        assertEquals(listOf("127.0.0.1#5053"), router.server)
        assertEquals("1", router.noresolv)
        assertTrue(router.running && router.boot)
        assertEquals("over HTTPS · Quad9", Dns.hubSummary(store.state!!).en())
    }

    @Test
    fun `DNS over HTTPS picked before its package is still staged after the install`() = runTest {
        val router = DnsRouter(target)
        val store = store(router)
        store.load()
        store.setMode(DnsMode.DOH)
        assertEquals(1, store.problems().size)
        val installed = store.install()
        assertTrue(installed.ok)
        assertEquals(DnsPreset.CLOUDFLARE, store.staged!!.doh)
        assertEquals(emptyList<UiText>(), store.problems())
    }

    @Test
    fun `switching back from DNS over HTTPS leaves dnsmasq as it was and answering`() = runTest {
        val router = DnsRouter(target)
        router.server += "/lan/"
        val store = store(router)
        store.load()
        store.install()
        assertEquals("1", router.noresolv)
        store.setMode(DnsMode.ISP)
        val steps = store.steps()!!
        assertTrue(steps.stopDoh && steps.disableDoh)
        assertTrue(store.apply())
        assertTrue(store.outcome!!.message.en(), store.outcome!!.ok)
        assertNull(router.noresolv)
        assertEquals(listOf("/lan/"), router.server)
        assertTrue(router.dohServer.isEmpty())
        assertNull(router.backupServer)
        assertFalse(router.running || router.boot)
        assertEquals(DnsMode.ISP, Dns.savedMode(store.state!!))
        assertTrue(store.outcome!!.message.en(), store.outcome!!.message.en().contains("https-dns-proxy is stopped and disabled"))
        router.stdins.forEach { assertFalse(it, it.contains("dhcp")) }
        router.execs.forEach { assertFalse(it, it.contains("uci set dhcp") || it.contains("set dhcp.")) }
    }

    @Test
    fun `DNS over HTTPS to Custom stops the proxy before the uplinks change`() = runTest {
        val router = DnsRouter(target)
        val store = store(router)
        store.load()
        store.install()
        store.setMode(DnsMode.CUSTOM)
        store.edit { it.copy(primary = "9.9.9.9", secondary = "") }
        assertTrue(store.apply())
        assertTrue(store.outcome!!.message.en(), store.outcome!!.ok)
        assertFalse(router.running)
        assertNull(router.noresolv)
        assertEquals(listOf("9.9.9.9"), router.ifaces["wan"]!!.dns)
    }

    @Test
    fun `the lookup test refuses what the gate refuses and runs a name`() = runTest {
        val router = DnsRouter(target)
        val store = store(router)
        store.load()
        store.lookupName = "; reboot"
        assertEquals("A target can't contain spaces.", store.lookupProblem()?.en())
        assertNull(store.startLookup())
        store.lookupName = "1.1.1.1"
        assertEquals("Type a name to look up, not an address.", store.lookupProblem()?.en())
        assertNull(store.startLookup())
        store.lookupName = "example.org"
        store.startLookup()
        advanceUntilIdle()
        assertTrue(store.lookup!!.ok)
        assertEquals("example.org", store.lookup!!.name)
        assertTrue(router.execs.any { it.contains("nslookup 'example.org' 127.0.0.1") })
        router.execs.forEach { assertFalse(it, it.contains("reboot")) }
    }

    @Test
    fun `a configured proxy that was stopped is started from the health card's Start`() = runTest {
        val router = DnsRouter(target)
        val store = store(router)
        store.load()
        store.install()
        store.pickPreset(DnsPreset.QUAD9)
        assertTrue(store.apply())
        // Someone ran its init script's stop; it stays enabled at boot.
        router.running = false
        store.load()
        assertEquals(DnsMode.DOH, Dns.savedMode(store.state!!))
        assertEquals(store.draft(), Dns.saved(store.state!!))
        assertTrue(Dns.startPending(store.state!!))
        assertNull(store.staged)
        store.stageStart()
        val steps = store.steps()!!
        assertTrue(steps.startDoh)
        assertTrue(steps.ops.isEmpty())
        assertTrue(store.apply())
        assertTrue(store.outcome!!.message.en(), store.outcome!!.ok)
        assertTrue(router.running && router.boot)
        // Running and enabled: nothing to start, and Start stages nothing.
        assertFalse(Dns.startPending(store.state!!))
        store.stageStart()
        assertNull(store.staged)
        // Picking the selected mode again still stages the start too.
        router.running = false
        store.load()
        store.setMode(DnsMode.DOH)
        assertTrue(store.steps()!!.startDoh)
    }

    @Test
    fun `Apply's result doesn't hang on the name typed for Run test`() = runTest {
        val router = DnsRouter(target)
        router.nxdomain += "printer.home"
        val store = store(router)
        store.load()
        store.lookupName = "printer.home"
        store.pickPreset(DnsPreset.QUAD9)
        assertTrue(store.apply())
        assertTrue(store.outcome!!.message.en(), store.outcome!!.ok)
        assertEquals(DnsStore.DEFAULT_NAME, store.lookup!!.name)
        // Run test still asks for the typed name.
        store.startLookup()
        advanceUntilIdle()
        assertEquals("printer.home", store.lookup!!.name)
        assertFalse(store.lookup!!.ok)
    }

    @Test
    fun `a dhcp line left uncommitted from the shell doesn't fail an Apply that commits only network`() = runTest {
        val router = DnsRouter(target).apply { strayDhcp = 1 }
        val store = store(router)
        store.load()
        assertEquals(1, store.state!!.uncommitted)
        store.pickPreset(DnsPreset.QUAD9)
        assertEquals(setOf("network"), store.steps()!!.commits)
        assertTrue(store.apply())
        assertTrue(store.outcome!!.message.en(), store.outcome!!.ok)
    }

    @Test
    fun `an edit back to the router's values unstages`() = runTest {
        val router = DnsRouter(target)
        val store = store(router)
        store.load()
        store.setMode(DnsMode.CUSTOM)
        assertTrue(store.staged != null)
        store.setMode(DnsMode.ISP)
        assertNull(store.staged)
        assertEquals(0, store.pendingCount)
    }
}
