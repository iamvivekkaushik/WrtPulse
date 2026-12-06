package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.HostKey
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshShell
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.ops.Ddns
import com.vivekkaushik.wrtpulse.ops.WgAdd
import com.vivekkaushik.wrtpulse.ops.WgAddKeys
import com.vivekkaushik.wrtpulse.ops.WgPrivateKey
import com.vivekkaushik.wrtpulse.ui.screens.JournalDays
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/** Where a test's journal entries land: in order, at once. */
internal class ListSink : JournalSink {
    val entries = mutableListOf<JournalEntry>()
    override suspend fun add(entry: JournalEntry) {
        entries += entry
    }
}

/** A journal whose inserts run at once, on the caller's thread, into [sink]. */
internal fun testJournal(sink: ListSink, router: String = "home"): Journal =
    Journal(router, sink, CoroutineScope(Dispatchers.Unconfined), clock = { 1_764_950_000_000L })

/** Every text field of an entry, as stored, Copy and Share included. */
internal fun JournalEntry.everything(): String =
    listOf(title, screen, why, readBack, rollback, diff.joinToString("\n"), commands.joinToString("\n"), asText("Today 20:12:04"), toString())
        .joinToString("\n") { it ?: "" }

/** A direct-begin apply cancelled before its verdict (a tab tap cancels the screen's scope). */
class JournalCancelTest {

    @Test
    fun `an entry left open by a cancelled apply is closed as left, and a later finish cannot relabel it`() = runBlocking {
        val sink = ListSink()
        val journal = testJournal(sink)
        var handle: JournalHandle? = null
        val job = launch {
            handle = journal.begin(JournalArea.Network, "Network", "Switch", commands = listOf("x")).closeOnCancel()
            awaitCancellation()
        }
        yield()
        job.cancelAndJoin()
        val e = sink.entries.single()
        assertEquals(JournalResult.Failed, e.result)
        assertEquals(LEFT_BEFORE_ANSWER, e.why)
        assertNull(e.exitCode)
        // Another task's finish on the stale handle (a store field) writes nothing.
        handle!!.failed("adblock isn't installed.")
        assertEquals(1, sink.entries.size)
    }

    @Test
    fun `a cancelled apply that armed a rollback records what was armed when it was left`() = runBlocking {
        val sink = ListSink()
        val journal = testJournal(sink)
        var armed = "armed 90 s · not confirmed; the router's watcher puts the old config back"
        val job = launch {
            journal.begin(JournalArea.Network, "Network", "Routes", commands = listOf("x")).closeOnCancel { armed }
            awaitCancellation()
        }
        yield()
        job.cancelAndJoin()
        val e = sink.entries.single()
        assertEquals(LEFT_BEFORE_ANSWER, e.why)
        assertEquals("armed 90 s · not confirmed; the router's watcher puts the old config back", e.rollback)
        // Read when the cancel lands, not when the handler is armed.
        armed = "armed 90 s · disarmed"
        val sink2 = ListSink()
        val j2 = testJournal(sink2)
        launch {
            j2.begin(JournalArea.Network, "Network", "Routes", commands = listOf("x")).closeOnCancel { armed }
            awaitCancellation()
        }.also { yield() }.cancelAndJoin()
        assertEquals("armed 90 s · disarmed", sink2.entries.single().rollback)
    }

    @Test
    fun `an entry closed before the cancel keeps its verdict, and one never cancelled is not touched`() = runBlocking {
        val sink = ListSink()
        val journal = testJournal(sink)
        val job = launch {
            journal.begin(JournalArea.Network, "Network", "Kept", commands = listOf("x")).closeOnCancel()!!.kept(readBack = "ok")
            awaitCancellation()
        }
        yield()
        job.cancelAndJoin()
        launch { journal.begin(JournalArea.Network, "Network", "Open", commands = listOf("x")).closeOnCancel() }.join()
        assertEquals(listOf(JournalResult.Kept), sink.entries.map { it.result })
    }
}

class JournalMaskTest {

    private fun stored(
        diff: List<String> = emptyList(),
        commands: List<String> = emptyList(),
        why: String? = null,
        title: String = "t",
        secrets: List<String> = emptyList(),
    ): JournalEntry {
        val sink = ListSink()
        testJournal(sink).begin(JournalArea.System, "s", title, diff, commands, secrets).failed(why)
        return sink.entries.single()
    }

    @Test
    fun `a Wi-Fi key is masked in the uci batch, the diff and the commit, with or without its value known`() {
        val key = "it's-a S3cret;\$(reboot)"
        val batch = Commands.uciBatch(
            listOf(
                "set wireless.default_radio0.ssid='Casa'",
                "set wireless.default_radio0.key='${Commands.escapeValue(key)}'",
                "set wireless.@wifi-iface[1].key='${Commands.escapeValue(key)}2'",
            ),
            "wireless", "wifi reload",
        )
        val diff = listOf(
            "- default_radio0.key='${WifiStore.mask("old-passphrase")}'",
            "+ default_radio0.key='${WifiStore.mask(key)}'",
        )
        for (secrets in listOf(emptyList(), listOf(key))) {
            val e = stored(diff, listOf(batch), why = "`$batch` exited 1: uci: Invalid argument", secrets = secrets)
            val all = e.everything()
            assertFalse(all, all.contains("S3cret"))
            assertFalse(all, all.contains("old-passphrase"))
            assertFalse(all, all.contains("ld-passphras"))
            // What isn't secret stays readable.
            assertTrue(all.contains("set wireless.default_radio0.ssid='Casa'"))
            assertTrue(all.contains("default_radio0.key='${JournalMask.MASK}'"))
        }
    }

    @Test
    fun `a Wi-Fi key shown as a config file or a uci show line is masked`() {
        val e = stored(
            commands = listOf(
                "config wifi-iface 'guest'\n\toption key 'Guest-Pa55'\n\tlist key 'Other-Pa55'",
                "wireless.guest.sae_password=\"Sae-Pa55\"",
                "wireless.guest.psk=Bare-Pa55",
            ),
        )
        listOf("Guest-Pa55", "Other-Pa55", "Sae-Pa55", "Bare-Pa55").forEach { assertFalse(it, e.everything().contains(it)) }
    }

    @Test
    fun `a PPPoE password is masked`() {
        val e = stored(
            diff = listOf("- network.wan.password='••••••••'", "+ network.wan.password='p•••••d'"),
            commands = listOf(Commands.uciBatch(listOf("set network.wan.password='p@ss w0rd'"), "network", "ifup wan")),
            secrets = listOf("p@ss w0rd"),
        )
        assertFalse(e.everything().contains("p@ss w0rd"))
        assertFalse(e.everything().contains("w0rd"))
    }

    @Test
    fun `a DDNS token and an update URL carrying one are masked, even in the raw stdin batch`() {
        val token = "Zq7canaryDDNStoken42"
        val ops = listOf(
            "set ddns.duck=service",
            "set ddns.duck.service_name='duckdns.org'",
            "set ddns.duck.lookup_host='lab.duckdns.org'",
            "set ddns.duck.password='$token'",
            "set ddns.custom.update_url='https://dyn.example.com/update?host=[DOMAIN]&token=$token&ip=[IP]'",
            "set ddns.custom.username='vivek'",
        )
        // The shown lines, as the store hands them over, and the stdin batch as if it ever got in.
        val shown = Commands.ddnsApplyShown(ops, enable = true)
        val raw = String(Commands.ddnsBatch(ops))
        for (secrets in listOf(emptyList(), listOf(token))) {
            val e = stored(JournalTitles.batch(Ddns.shown(ops)), shown + raw, why = "Couldn't apply: Timed out: $raw", secrets = secrets)
            assertFalse(e.everything(), e.everything().contains(token))
            assertTrue(e.everything().contains("ddns.custom.username='vivek'"))
        }
        // A URL that is the whole value, and one in a curl line.
        val url = stored(commands = listOf("curl -u vivek:$token 'https://vivek:$token@dyn.example.com/nic/update?password=$token'"))
        assertFalse(url.everything(), url.everything().contains(token))
    }

    @Test
    fun `WireGuard private and preshared keys are masked in uci, wg and config shapes`() {
        val prep = WgAdd.prep(Demo.wgPrepRaw(WgAddKeys.PUB), Demo.wg.interfaces.first { it.name == "wg0" })!!
        val conf = WgAdd.conf(prep, WgAdd.blank(prep), WgPrivateKey(WgAddKeys.PRIV))
        assertTrue("the fixture has the key in it", conf.contains(WgAddKeys.PRIV))
        val e = stored(
            commands = listOf(
                conf + "PresharedKey = ${WgAddKeys.SERVER_PRIV}\n",
                "set network.wg0.private_key='${WgAddKeys.PRIV}'",
                "set network.peer1.preshared_key='${WgAddKeys.SERVER_PRIV}'",
                "wg set wg0 private-key ${WgAddKeys.PRIV}",
            ),
        )
        assertFalse(e.everything().contains(WgAddKeys.PRIV))
        assertFalse(e.everything().contains(WgAddKeys.SERVER_PRIV))
    }

    @Test
    fun `SSH key blobs and PEM private keys are masked, their type and comment kept`() {
        val blob = "AAAAC3NzaC1lZDI1NTE5AAAAIGb0rXc9Kq2LzPm8vTn4Rw1JbYx7Hf3sUe6dAo5iNtQz"
        val pem = "-----BEGIN OPENSSH PRIVATE KEY-----\nb3BlbnNzaC1rZXktdjEAAAAABG5vbmUAAAAEbm9uZQ\nQyNTUxOQAAACBm9K1x\n-----END OPENSSH PRIVATE KEY-----"
        val e = stored(
            commands = listOf(Commands.installKey("ssh-ed25519 $blob vivek@laptop"), Commands.removeKey(blob), pem, "-----BEGIN RSA PRIVATE KEY-----\nMIIEow cut off"),
        )
        val all = e.everything()
        assertFalse(all, all.contains(blob))
        assertFalse(all, all.contains("b3BlbnNzaC1rZXktdjEAAAAABG5vbmUAAAAEbm9uZQ"))
        assertFalse(all, all.contains("MIIEow"))
        assertTrue(all, all.contains("vivek@laptop"))
        assertTrue(all, all.contains("ssh-ed25519"))
    }

    @Test
    fun `a known secret is masked in quoted and escaped forms, and a short one is left alone`() {
        val e = stored(title = "pass is O'Brien-42", why = "said 'O'\\''Brien-42'", secrets = listOf("O'Brien-42", "ab"))
        assertFalse(e.everything().contains("Brien-42"))
        assertTrue(e.title.startsWith("pass is"))
    }

    @Test
    fun `a long script after an unclosed quote is masked without overflowing the stack`() {
        val e = stored(commands = listOf("uci set wireless.x.key='" + "abc def; ".repeat(50_000)))
        assertTrue(e.commands.single().startsWith("uci set wireless.x.key='${JournalMask.MASK}'"))
    }

    @Test
    fun `even a pathological entry never throws into the apply, nor stores the secret`() {
        val e = stored(commands = listOf("set wireless.x.key='" + "S3cr'\\''et ".repeat(40_000)))
        assertFalse(e.everything().contains("S3cr"))
    }

    @Test
    fun `long commands and long lists are capped`() {
        val e = stored(commands = List(500) { "x".repeat(10_000) })
        assertEquals(JournalMask.MAX_LINES + 1, e.commands.size)
        assertTrue(e.commands.first().length < JournalMask.MAX_LINE + 60)
    }
}

class JournalHandleTest {

    @Test
    fun `the first outcome wins`() {
        val sink = ListSink()
        val h = testJournal(sink).begin(JournalArea.Firewall, "Network › Firewall & security", "t")
        h.kept(readBack = "re-read")
        h.failed("late")
        h.rolledBack("later")
        assertEquals(1, sink.entries.size)
        assertEquals(JournalResult.Kept, sink.entries.single().result)
        assertEquals(0, sink.entries.single().exitCode)
        assertEquals("home", sink.entries.single().router)
        assertEquals(1_764_950_000_000L, sink.entries.single().epochMs)
    }

    @Test
    fun `a handle never closed makes no entry, and nothing-sent messages are discarded`() {
        val sink = ListSink()
        testJournal(sink).begin(JournalArea.System, "s", "never sent")
        testJournal(sink).begin(JournalArea.System, "s", "busy").judge("Failed: another change is still running.")
        testJournal(sink).begin(JournalArea.System, "s", "snap").judge("The snapshot before Apply failed, so nothing was applied: x")
        assertTrue(sink.entries.isEmpty())
    }

    @Test
    fun `the exit code is read from the store's message`() {
        assertEquals(1, JournalHandle.exitIn("`uci batch` exited 1: uci: Invalid argument"))
        assertEquals(255, JournalHandle.exitIn("Failed: download failed (exit 255)"))
        assertEquals(3, JournalHandle.exitIn("fw4 check failed (exit 3)."))
        assertNull(JournalHandle.exitIn("Connection lost"))
        val sink = ListSink()
        testJournal(sink).begin(JournalArea.System, "s", "t").failed("`uci batch` exited 4: no")
        assertEquals(4, sink.entries.single().exitCode)
    }

    @Test
    fun `an action is judged by its message, and a throw is a failure passed on`() = runBlocking {
        val sink = ListSink()
        val j = testJournal(sink)
        assertEquals("Installed foo", j.action(JournalArea.System, "System › Packages", "Install foo", listOf("opkg install foo")) { "Installed foo" })
        assertEquals("Failed: x", j.action(JournalArea.System, "s", "t", listOf("c")) { "Failed: x" })
        val thrown = runCatching { j.action(JournalArea.System, "s", "boom", listOf("c")) { error("boom") } }
        assertTrue(thrown.isFailure)
        assertEquals(listOf(JournalResult.Kept, JournalResult.Failed, JournalResult.Failed), sink.entries.map { it.result })
        assertEquals("Installed foo", sink.entries[0].readBack)
        // No journal (demo, tests): the action runs alone.
        assertEquals("ok", (null as Journal?).action(JournalArea.System, "s", "t", listOf("c")) { "ok" })
    }

    @Test
    fun `the row's line says size and exit for a kept change, why for the others`() {
        val kept = JournalEntry(router = "r", epochMs = 0, area = JournalArea.Firewall, title = "t", screen = "s", result = JournalResult.Kept,
            exitCode = 0, diff = listOf("+ a", "+ b", "- c"))
        assertEquals("3 ops · exit 0", kept.meta)
        val failed = kept.copy(result = JournalResult.Failed, exitCode = 255, why = "download failed")
        assertEquals("exit 255 · download failed", failed.meta)
        val back = kept.copy(result = JournalResult.RolledBack, why = "no reply in 15 s · put back")
        assertEquals("no reply in 15 s · put back", back.meta)
    }

    @Test
    fun `entries round-trip through the table's columns`() {
        val e = JournalEntry(
            id = 7, router = "home", epochMs = 42, area = JournalArea.Vpn, title = "Add peer phone", screen = "Network › VPN",
            result = JournalResult.RolledBack, why = "w", exitCode = null, readBack = "r", rollback = "armed 15 s",
            diff = listOf("+ a='1'", "- b"), commands = listOf("uci commit network", "line\nwith \"quotes\""),
        )
        assertEquals(e, e.toEntity().toEntry())
    }
}

class JournalTitlesTest {

    @Test
    fun `one option reads as old to new`() {
        assertEquals("radio0.channel 6 → 11", JournalTitles.of("Wireless", listOf("- wireless.radio0.channel='6'", "+ wireless.radio0.channel='11'")))
        // The Wi-Fi sheet's paths come without their config name, and keep all they have.
        assertEquals("radio0.channel 6 → 11", JournalTitles.of("Wireless", listOf("- radio0.channel='6'", "+ radio0.channel='11'")))
        assertEquals("wan.proto set to pppoe", JournalTitles.of("WAN", listOf("+ network.wan.proto='pppoe'")))
        assertEquals("wan6 removed", JournalTitles.of("WAN", listOf("- network.wan6")))
    }

    @Test
    fun `a secret option is named, never quoted`() {
        val t = JournalTitles.of("Wireless", listOf("- wireless.guest.key='••'", "+ wireless.guest.key='hunter22'"))
        assertEquals("guest.key changed", t)
    }

    @Test
    fun `a new section, and several changes`() {
        assertEquals(
            "Added firewall.block_printer (3 lines)",
            JournalTitles.of("Firewall", listOf("+ firewall.block_printer=rule", "+ firewall.block_printer.src='lan'", "+ firewall.block_printer.target='REJECT'")),
        )
        assertEquals("Firewall · 3 changes", JournalTitles.of("Firewall", listOf("- firewall.a.x='1'", "+ firewall.a.x='2'", "- firewall.b")))
    }

    @Test
    fun `uci batch lines become diff lines`() {
        assertEquals(
            listOf("+ network.p=wireguard_wg0", "+ network.p.allowed_ips='10.8.0.3/32'", "- network.old", "+ dhcp.lan.dhcp_option += '6,1.1.1.1'"),
            JournalTitles.batch(listOf("set network.p=wireguard_wg0", "set network.p.allowed_ips='10.8.0.3/32'", "delete network.old", "add_list dhcp.lan.dhcp_option='6,1.1.1.1'")),
        )
    }
}

class JournalDaysTest {

    @Test
    fun `days read as today, yesterday, then the weekday`() {
        val today = LocalDate.of(2026, 12, 2)
        assertEquals("TODAY · 2 DEC", JournalDays.label(today, today))
        assertEquals("YESTERDAY · 1 DEC", JournalDays.label(today.minusDays(1), today))
        assertEquals("MON · 30 NOV", JournalDays.label(LocalDate.of(2026, 11, 30), today))
    }

    @Test
    fun `entries group by day, newest first`() {
        val zone = ZoneOffset.UTC
        fun at(d: Int, h: Int) = LocalDateTime.of(2026, 12, d, h, 0).toInstant(zone).toEpochMilli()
        fun e(id: Long, ms: Long) = JournalEntry(id, "r", ms, JournalArea.System, "t$id", "s", JournalResult.Kept)
        val groups = JournalDays.group(listOf(e(1, at(1, 21)), e(2, at(2, 19)), e(3, at(2, 20))), zone, LocalDate.of(2026, 12, 2))
        assertEquals(listOf("TODAY · 2 DEC", "YESTERDAY · 1 DEC"), groups.map { it.first })
        assertEquals(listOf(3L, 2L), groups[0].second.map { it.id })
        assertEquals("Today 20:00:00", JournalDays.stamp(at(2, 20), zone, LocalDate.of(2026, 12, 2)))
    }

    @Test
    fun `the demo journal has every result and masks its key`() {
        val demo = Demo.journal(1_764_950_000_000L)
        assertEquals(JournalResult.entries.toSet(), demo.map { it.result }.toSet())
        demo.forEach { assertEquals(it, JournalMask.entry(it)) }
    }
}

/**
 * A router that answers every read with nothing and the Wi-Fi batch with [batch]: what a store
 * apply sends, end to end through [RouterSession], with the journal on.
 */
private class QuietRouter(
    override val target: SshTarget,
    val batch: ExecResult,
    /** The batch never answers: the apply waits in it until cancelled. */
    val hang: Boolean = false,
) : SshConnection {
    override val hostKey = HostKey("ssh-ed25519", "AAAA", "SHA256:x")
    override val isConnected = true
    var batchSent = false
    override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
        if (!command.contains("uci batch")) return ExecResult("", "", 0)
        batchSent = true
        if (hang) awaitCancellation()
        return batch
    }
    override suspend fun execWithInput(command: String, input: ByteArray, timeoutMs: Long) = exec(command, timeoutMs)
    override suspend fun ping(): Long = 1
    override fun stream(command: String): Flow<String> = emptyFlow()
    override suspend fun openShell(cols: Int, rows: Int): SshShell = error("unused")
    override fun close() {}
}

class JournalStoreTest {

    private fun session(router: QuietRouter) = RouterSession(
        router.target,
        object : SshClient {
            override suspend fun probeHostKey(target: SshTarget) = router.hostKey
            override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection = router
        },
        credentials = { SshAuth.Password("x".toCharArray()) },
        maxAttempts = 1,
    )

    /**
     * A new Wi-Fi password through WifiStore.apply: kept, and refused with uci echoing the batch
     * line back in its error. The key is in neither entry.
     */
    @Test
    fun `a Wi-Fi key change is journaled without the key, kept or refused`() = runBlocking {
        val key = "Zq7canary'WifiKey42"
        val refusal = ExecResult("", "uci: Parse error near set wireless.default_radio0.key='${Commands.escapeValue(key)}'", 1)
        for (batch in listOf(ExecResult("", "", 0), refusal)) {
            val sink = ListSink()
            val target = SshTarget("192.168.1.1", identity = "home")
            val store = WifiStore(session(QuietRouter(target, batch)).also { it.journal = testJournal(sink) })
            store.stage("default_radio0", "key", "old-Passphrase-1", key)
            store.apply()
            val e = sink.entries.single()
            assertEquals(JournalArea.Wireless, e.area)
            assertEquals("default_radio0.key changed", e.title)
            assertEquals(if (batch.ok) JournalResult.Kept else JournalResult.Failed, e.result)
            if (!batch.ok) assertEquals(1, e.exitCode)
            assertFalse(e.everything(), e.everything().contains("WifiKey42"))
            assertFalse(e.everything(), e.everything().contains("Passphrase-1"))
        }
    }

    /**
     * The screen that started an Apply goes while the batch is out (a tab tap cancels its
     * scope): the store's `catch (e: SshException)` doesn't see the cancel, and the entry is
     * closed as left instead of dropped.
     */
    @Test
    fun `an Apply cancelled while the router has the batch is journaled as left`() = runBlocking {
        val sink = ListSink()
        val router = QuietRouter(SshTarget("192.168.1.1", identity = "home"), ExecResult("", "", 0), hang = true)
        val store = WifiStore(session(router).also { it.journal = testJournal(sink) })
        store.stage("radio0", "channel", "6", "11")
        val job = launch { store.apply() }
        while (!router.batchSent) yield()
        job.cancelAndJoin()
        val e = sink.entries.single()
        assertEquals(JournalResult.Failed, e.result)
        assertEquals(LEFT_BEFORE_ANSWER, e.why)
        assertNull(e.exitCode)
    }

    /**
     * The screen goes while the pre-apply snapshot runs ("Snapshot before every Apply"): no
     * batch was sent, so there is no "may still have landed" entry, and no entry at all.
     */
    @Test
    fun `an Apply cancelled during its snapshot, before the batch, writes no entry`() = runBlocking {
        val sink = ListSink()
        val router = QuietRouter(SshTarget("192.168.1.1", identity = "home"), ExecResult("", "", 0))
        val store = WifiStore(session(router).also { it.journal = testJournal(sink) })
        var snapshotting = false
        store.beforeApply = { snapshotting = true; awaitCancellation() }
        store.stage("radio0", "channel", "6", "11")
        val job = launch { store.apply() }
        while (!snapshotting) yield()
        job.cancelAndJoin()
        assertFalse(router.batchSent)
        assertEquals(emptyList<JournalEntry>(), sink.entries)
    }

    /** A demo or test session has no journal, and an apply runs as before. */
    @Test
    fun `a session without a journal applies as before`() = runBlocking {
        val store = WifiStore(session(QuietRouter(SshTarget("192.168.1.1"), ExecResult("", "", 0))))
        store.stage("radio0", "channel", "6", "11")
        assertTrue(store.apply())
    }
}
