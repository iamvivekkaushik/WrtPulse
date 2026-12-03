package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.db.SnippetDao
import com.vivekkaushik.wrtpulse.db.SnippetEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The snippets table as the DAO's queries define it, in memory. */
private class FakeSnippetDao : SnippetDao {
    val rows = MutableStateFlow<List<SnippetEntity>>(emptyList())
    private var nextId = 1L

    override fun all(): Flow<List<SnippetEntity>> = rows

    override suspend fun insert(snippet: SnippetEntity): Long {
        val id = nextId++
        rows.value = rows.value + snippet.copy(id = id)
        return id
    }

    override suspend fun update(id: Long, title: String, command: String, routerIdentity: String?) {
        rows.value = rows.value.map {
            if (it.id == id) it.copy(title = title, command = command, routerIdentity = routerIdentity) else it
        }
    }

    override suspend fun delete(id: Long) {
        rows.value = rows.value.filterNot { it.id == id }
    }

    override suspend fun deleteForRouter(identity: String) {
        rows.value = rows.value.filterNot { it.routerIdentity == identity }
    }
}

class SnippetStoreTest {

    @Test
    fun `a new snippet is stored trimmed, for every router`() = runTest {
        val dao = FakeSnippetDao()
        val store = SnippetStore(dao)
        assertTrue(store.save(SnippetDraft(title = "  SSH bad passwords ", command = " logread -e dropbear | grep -i 'bad password'")))
        assertEquals(
            listOf(SnippetEntity(1, "SSH bad passwords", "logread -e dropbear | grep -i 'bad password'", null)),
            store.all.first(),
        )
    }

    /** A command saved to be finished by hand keeps the space it ends in, as one, for the tap. */
    @Test
    fun `a trailing space is kept as one`() = runTest {
        val dao = FakeSnippetDao()
        assertTrue(SnippetStore(dao).save(SnippetDraft(title = "Ping", command = "ping -c 4   ")))
        assertEquals("ping -c 4 ", dao.rows.value.single().command)
    }

    /** The dialog stays open on false; a database error must not be lost or crash the app. */
    @Test
    fun `a write the database refuses is a failed save`() = runTest {
        val dao = object : SnippetDao by FakeSnippetDao() {
            override suspend fun insert(snippet: SnippetEntity): Long = throw IllegalStateException("disk full")
        }
        assertFalse(SnippetStore(dao).save(SnippetDraft(title = "Up", command = "uptime")))
    }

    @Test
    fun `a cancelled save is not taken for a failed one`() = runTest {
        val dao = object : SnippetDao by FakeSnippetDao() {
            override suspend fun insert(snippet: SnippetEntity): Long = throw CancellationException("left")
        }
        val thrown = runCatching { SnippetStore(dao).save(SnippetDraft(title = "Up", command = "uptime")) }
        assertTrue(thrown.exceptionOrNull() is CancellationException)
    }

    @Test
    fun `only for this router keeps the router's identity`() = runTest {
        val dao = FakeSnippetDao()
        assertTrue(SnippetStore(dao).save(SnippetDraft(title = "Wi-Fi clients", command = "iwinfo phy1-ap0 assoclist", routerIdentity = "home-id")))
        assertEquals("home-id", dao.rows.value.single().routerIdentity)
    }

    /** The dialog folds line breaks as they are typed; the store does it again, whatever it is handed. */
    @Test
    fun `a pasted line break is never stored`() = runTest {
        val dao = FakeSnippetDao()
        assertTrue(SnippetStore(dao).save(SnippetDraft(title = "Tail\nlog", command = "logread\n| tail\r\n")))
        val row = dao.rows.value.single()
        assertEquals("logread | tail ", row.command)
        assertEquals("Tail log", row.title)
        assertFalse(row.command.any { it == '\n' || it == '\r' })
    }

    @Test
    fun `a draft that breaks a rule writes nothing`() = runTest {
        val dao = FakeSnippetDao()
        val store = SnippetStore(dao)
        assertFalse(store.save(SnippetDraft(title = "", command = "uptime")))
        assertFalse(store.save(SnippetDraft(title = "Nothing", command = " \n ")))
        assertFalse(store.save(SnippetDraft(title = "Too long", command = "echo " + "a".repeat(SnippetText.MAX_COMMAND))))
        assertTrue(dao.rows.value.isEmpty())
    }

    @Test
    fun `an edit keeps the row and can widen it to every router`() = runTest {
        val dao = FakeSnippetDao()
        val store = SnippetStore(dao)
        store.save(SnippetDraft(title = "Clients", command = "iwinfo phy1-ap0 assoclist", routerIdentity = "home-id"))
        store.save(SnippetDraft(title = "Other", command = "uptime"))
        assertTrue(store.save(SnippetDraft(id = 1, title = "Wi-Fi clients", command = "iwinfo phy0-ap0 assoclist", routerIdentity = null)))
        assertEquals(
            listOf(
                SnippetEntity(1, "Wi-Fi clients", "iwinfo phy0-ap0 assoclist", null),
                SnippetEntity(2, "Other", "uptime", null),
            ),
            dao.rows.value,
        )
    }

    @Test
    fun `delete takes one snippet`() = runTest {
        val dao = FakeSnippetDao()
        val store = SnippetStore(dao)
        store.save(SnippetDraft(title = "A", command = "uptime"))
        store.save(SnippetDraft(title = "B", command = "df -h /overlay"))
        store.delete(1)
        assertEquals(listOf("B"), dao.rows.value.map { it.title })
    }

    /** A router added again gets a fresh identity, so its old snippets could never show again. */
    @Test
    fun `forgetting a router takes its own snippets and leaves the rest`() = runTest {
        val dao = FakeSnippetDao()
        val store = SnippetStore(dao)
        store.save(SnippetDraft(title = "Everywhere", command = "uptime"))
        store.save(SnippetDraft(title = "Home", command = "iwinfo", routerIdentity = "home-id"))
        store.save(SnippetDraft(title = "Lab", command = "ip -br a", routerIdentity = "lab-id"))
        store.forgetRouter("home-id")
        assertEquals(listOf("Everywhere", "Lab"), dao.rows.value.map { it.title })
    }
}
