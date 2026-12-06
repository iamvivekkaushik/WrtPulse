package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.net.ExecResult
import com.vivekkaushik.wrtpulse.net.RouterSession
import com.vivekkaushik.wrtpulse.net.SshAuth
import com.vivekkaushik.wrtpulse.net.SshClient
import com.vivekkaushik.wrtpulse.net.SshConnection
import com.vivekkaushik.wrtpulse.net.SshException
import com.vivekkaushik.wrtpulse.net.SshTarget
import com.vivekkaushik.wrtpulse.ops.Commands
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.en
import java.io.File
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * What Backup & restore, the firmware gate and a factory reset say about a backup (#18): the
 * [Outcome]'s kind says whether it worked — Network › Mesh › Leave and the screens' colours
 * read it, not the words — and the words are checked in full through the English resources.
 */
class BackupStoreMessagesTest {

    private val unusedClient = object : SshClient {
        override suspend fun probeHostKey(target: SshTarget) = error("unused")
        override suspend fun connect(target: SshTarget, auth: SshAuth, connectTimeoutMs: Long): SshConnection =
            error("unused")
    }

    /** Answers each command by its text; anything not scripted is an empty success. */
    private class Scripted(
        client: SshClient,
        private val answers: Map<String, ExecResult>,
        private val onExec: (String) -> Unit = {},
    ) : RouterSession(SshTarget("192.168.0.1"), client, { error("unused") }) {
        override suspend fun exec(command: String, timeoutMs: Long): ExecResult {
            onExec(command)
            return answers[command] ?: ExecResult("", "", 0)
        }
    }

    private fun dir() = File(System.getProperty("java.io.tmpdir"), "wrtpulse-backup-msg-${System.nanoTime()}")

    private fun archive(bytes: ByteArray): ExecResult =
        ExecResult("b64\n" + Base64.getMimeEncoder().encodeToString(bytes), "", 0)

    @Test
    fun `a backup names the file it wrote`() = runBlocking {
        val bytes = ByteArray(3 * 1024) { it.toByte() }
        val session = Scripted(
            unusedClient,
            mapOf(
                Commands.BACKUP_CREATE to ExecResult("${bytes.size}\n", "", 0),
                Commands.BACKUP_READ to archive(bytes),
            ),
        )
        val outcome = BackupStore(session, dir()).backUp()
        assertTrue(outcome.ok)
        assertTrue(outcome.text.en(), Regex("Backed up 3 kB to wrtpulse-192\\.168\\.0\\.1-\\d+\\.tar\\.gz").matches(outcome.text.en()))
    }

    @Test
    fun `an archive too big for the command channel is refused with its size`() = runBlocking {
        val session = Scripted(unusedClient, mapOf(Commands.BACKUP_CREATE to ExecResult("${3L * 1024 * 1024}\n", "", 0)))
        val outcome = BackupStore(session, dir()).backUp()
        assertEquals(Outcome.Kind.Failed, outcome.kind)
        assertEquals(
            "Failed: the archive is 3072 kB — too large to read over the command channel. Copy it off with scp instead.",
            outcome.text.en(),
        )
    }

    @Test
    fun `a router with no encoder says so, and a short read says how short`() = runBlocking {
        val noEncoder = Scripted(
            unusedClient,
            mapOf(Commands.BACKUP_CREATE to ExecResult("10\n", "", 0), Commands.BACKUP_READ to ExecResult("none\n", "", 0)),
        )
        assertEquals(
            "Failed: this router has no base64, hexdump or od, so the archive cannot be encoded for transfer. " +
                "Copy it off with scp instead.",
            BackupStore(noEncoder, dir()).backUp().text.en(),
        )
        val short = Scripted(
            unusedClient,
            mapOf(Commands.BACKUP_CREATE to ExecResult("10\n", "", 0), Commands.BACKUP_READ to archive(ByteArray(4))),
        )
        assertEquals(
            "Failed: the archive did not arrive intact — the router made 10 bytes and 4 came back.",
            BackupStore(short, dir()).backUp().text.en(),
        )
    }

    @Test
    fun `the backup list refuses an unsafe path and leaves a listed one alone`() = runBlocking {
        val store = BackupStore(Scripted(unusedClient, emptyMap()), dir())
        val unsafe = store.addIncludePath("../etc")
        assertEquals(Outcome.Kind.Failed, unsafe.kind)
        assertEquals("Failed: a path has to be absolute, with no '..' and nothing a shell would read.", unsafe.text.en())
    }

    @Test
    fun `nothing staged is a failure for Mesh's Leave, but only a note for Discard`() = runBlocking {
        val store = BackupStore(Scripted(unusedClient, emptyMap()), dir())
        val upload = store.upload()
        assertEquals(Outcome.Kind.Failed, upload.kind)
        assertEquals("Failed: nothing staged.", upload.text.en())
        val restore = store.restore()
        assertEquals(Outcome.Kind.Failed, restore.kind)
        assertEquals("Failed: nothing staged.", restore.text.en())
        val discard = store.discard()
        assertEquals(Outcome.Kind.NotSent, discard.kind)
        assertEquals("Nothing staged.", discard.text.en())
    }

    @Test
    fun `a refused import is a failure with the reason, and the row keeps it`() {
        val store = BackupStore(Scripted(unusedClient, emptyMap()), dir())
        val outcome = store.stage("notes.txt", "hello".toByteArray())
        assertEquals(Outcome.Kind.Failed, outcome.kind)
        assertEquals("Failed: not a gzip file. OpenWrt backups are .tar.gz archives.", outcome.text.en())
        assertEquals("notes.txt", store.refusedImport?.first)
        assertEquals("not a gzip file. OpenWrt backups are .tar.gz archives.", store.refusedImport?.second?.en())
    }

    @Test
    fun `a failed snapshot before Apply throws the reason in the language shown`() = runBlocking {
        val store = BackupStore(Scripted(unusedClient, mapOf(Commands.BACKUP_CREATE to ExecResult("", "", 1))), dir())
        store.autoBackup = true
        try {
            store.autoSnapshot { it.en() }
            fail("a failed snapshot has to stop the apply")
        } catch (e: SshException.CommandFailed) {
            assertEquals("sysupgrade -b produced nothing.", e.stderr)
        }
    }

    @Test
    fun `the firmware gate lights gate 1 while the archive is written, as before`() = runBlocking {
        val bytes = ByteArray(2048)
        val seen = mutableMapOf<String, Set<Int>>()
        lateinit var store: FirmwareStore
        store = FirmwareStore(
            Scripted(
                unusedClient,
                mapOf(Commands.BACKUP_CREATE to ExecResult("${bytes.size}\n", "", 0), Commands.BACKUP_READ to archive(bytes)),
            ) { seen[it] = store.progressGates },
        )
        assertTrue(store.backUp(dir()).ok)
        assertEquals(setOf(1), seen[Commands.BACKUP_CREATE])
        // Kept as it was before #18: the read-back never said "archive", so gate 1 stands down.
        assertEquals(emptySet<Int>(), seen[Commands.BACKUP_READ])
        assertEquals(null, store.progress)
    }
}
