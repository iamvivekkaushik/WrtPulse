package com.vivekkaushik.wrtpulse.db

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.vivekkaushik.wrtpulse.net.SshTarget
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * One saved router. The password is never stored as text — [credential] is an
 * AES-GCM blob sealed by a Keystore key, opened only after the biometric gate.
 */
@Entity(tableName = "routers", indices = [Index(value = ["identity"], unique = true)])
data class RouterEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,          // display name: hostname, else model, else host
    val host: String,
    val port: Int,
    val username: String,
    val model: String,
    val summary: String,       // "OpenWrt 24.10 · r28xxx · MediaTek …"
    val credential: ByteArray?,
    val lastSeenEpoch: Long,
    val privateKey: ByteArray? = null,  // sealed OpenSSH PEM; when set, key auth replaces the password
    /**
     * What host keys are pinned to — see [SshTarget.identity]. Rows saved before this column
     * existed carry "host:port", the scope their pins were already stored under.
     */
    @ColumnInfo(defaultValue = "") val identity: String = "$host:$port",
    /** Set on a mesh node: the identity of the primary it belongs to. */
    val meshPrimary: String? = null,
    /** "wired" or "wireless" — how a node reaches its primary. */
    val meshBackhaul: String? = null,
    /** The archive taken just before this router became a node, which Leave mesh restores. */
    val meshSnapshot: String? = null,
    /** The MAC of a node's mesh point, so the primary's peer list can name it. */
    val meshMac: String? = null,
    /** On a primary: the sealed [com.vivekkaushik.wrtpulse.ops.MeshProfile] nodes are built from. */
    val meshProfile: ByteArray? = null,
    /**
     * The section the list files this router under — "Home", "Office" — or null for none. A
     * mesh node without one sits with its primary. Not `group`: that is a word SQL keeps.
     */
    val groupName: String? = null,
) {
    val isMeshNode: Boolean get() = meshPrimary != null
    /** The connection this row describes, carrying its identity so its own pins apply. */
    val sshTarget: SshTarget get() = SshTarget(host, port, username, identity)

    /**
     * Compared field by field, with content equality for the sealed blobs.
     *
     * Both easy answers are wrong here. Generated data-class equality compares the
     * ByteArrays by IDENTITY, so two reads of the same row never match. Comparing by `id`
     * alone — what this used to do — fails the other way: a renamed row compares EQUAL to
     * its old self, so `collectAsState`'s structural equality sees no change and Compose
     * never recomposes. A rename then wrote to the database and appeared to do nothing.
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RouterEntity) return false
        return id == other.id &&
            name == other.name &&
            host == other.host &&
            port == other.port &&
            username == other.username &&
            model == other.model &&
            summary == other.summary &&
            lastSeenEpoch == other.lastSeenEpoch &&
            identity == other.identity &&
            meshPrimary == other.meshPrimary &&
            meshBackhaul == other.meshBackhaul &&
            meshSnapshot == other.meshSnapshot &&
            meshMac == other.meshMac &&
            groupName == other.groupName &&
            credential.contentEquals(other.credential) &&
            privateKey.contentEquals(other.privateKey) &&
            meshProfile.contentEquals(other.meshProfile)
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + host.hashCode()
        result = 31 * result + port
        result = 31 * result + username.hashCode()
        result = 31 * result + model.hashCode()
        result = 31 * result + summary.hashCode()
        result = 31 * result + lastSeenEpoch.hashCode()
        result = 31 * result + identity.hashCode()
        result = 31 * result + (credential?.contentHashCode() ?: 0)
        result = 31 * result + (privateKey?.contentHashCode() ?: 0)
        result = 31 * result + (meshPrimary?.hashCode() ?: 0)
        result = 31 * result + (meshBackhaul?.hashCode() ?: 0)
        result = 31 * result + (meshSnapshot?.hashCode() ?: 0)
        result = 31 * result + (meshMac?.hashCode() ?: 0)
        result = 31 * result + (meshProfile?.contentHashCode() ?: 0)
        result = 31 * result + (groupName?.hashCode() ?: 0)
        return result
    }

    companion object {
        /** A fresh identity for a router being added. Opaque; never shown. */
        fun newIdentity(): String = UUID.randomUUID().toString()
    }
}

/** A user-chosen display name for a client, keyed by MAC. Local to the app. */
@Entity(tableName = "client_names")
data class ClientName(
    @PrimaryKey val mac: String,
    val name: String,
)

@Dao
interface ClientNameDao {
    @Query("SELECT * FROM client_names")
    fun all(): Flow<List<ClientName>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(name: ClientName)

    @Query("DELETE FROM client_names WHERE mac = :mac")
    suspend fun delete(mac: String)
}

/**
 * A terminal snippet the user saved: one line, inserted at the prompt from the drawer. Kept
 * on this phone, never on the router.
 */
@Entity(tableName = "snippets")
data class SnippetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val command: String,
    /**
     * The one router this is offered on, by [RouterEntity.identity] — the key host-key pins
     * and mesh rows use too, so it survives a rename or a new address. Null offers it on
     * every router.
     */
    val routerIdentity: String? = null,
)

@Dao
interface SnippetDao {
    /** Oldest first, so a new snippet lands at the end of the list, next to New snippet. */
    @Query("SELECT * FROM snippets ORDER BY id")
    fun all(): Flow<List<SnippetEntity>>

    @Insert
    suspend fun insert(snippet: SnippetEntity): Long

    @Query("UPDATE snippets SET title = :title, command = :command, routerIdentity = :routerIdentity WHERE id = :id")
    suspend fun update(id: Long, title: String, command: String, routerIdentity: String?)

    @Query("DELETE FROM snippets WHERE id = :id")
    suspend fun delete(id: Long)

    /** A forgotten router's own snippets go with it; the ones for every router stay. */
    @Query("DELETE FROM snippets WHERE routerIdentity = :identity")
    suspend fun deleteForRouter(identity: String)
}

/**
 * One entry of System › Change journal (#25), masked before it gets here. On this phone only;
 * [JournalDao.add] keeps the newest [com.vivekkaushik.wrtpulse.data.Journal.CAP] per router.
 * [diff] and [commands] are JSON arrays of lines.
 */
@Entity(tableName = "journal")
data class JournalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** [RouterEntity.identity], as snippets key on it. */
    val router: String,
    val epochMs: Long,
    val area: String,
    val title: String,
    val screen: String,
    val result: String,
    val why: String?,
    val exitCode: Int?,
    val readBack: String?,
    val rollback: String?,
    val diff: String,
    val commands: String,
)

@Dao
interface JournalDao {
    /** Newest first. */
    @Query("SELECT * FROM journal WHERE router = :router ORDER BY epochMs DESC, id DESC")
    fun forRouter(router: String): Flow<List<JournalEntity>>

    @Insert
    suspend fun insert(entry: JournalEntity): Long

    /** Everything past the newest [keep] of one router. */
    @Query(
        "DELETE FROM journal WHERE router = :router AND id NOT IN " +
            "(SELECT id FROM journal WHERE router = :router ORDER BY epochMs DESC, id DESC LIMIT :keep)"
    )
    suspend fun trim(router: String, keep: Int)

    /** The insert and the cap together, so the table never holds more than [keep] for a router. */
    @Transaction
    suspend fun add(entry: JournalEntity, keep: Int) {
        insert(entry)
        trim(entry.router, keep)
    }

    /** A forgotten router's journal goes with it. */
    @Query("DELETE FROM journal WHERE router = :router")
    suspend fun deleteForRouter(router: String)
}

/**
 * A device the background alerts (#17) have seen on a router, by MAC. The new-device alert
 * fires for a MAC not in this set; the first check fills it without alerting. On this phone only.
 */
@Entity(tableName = "known_macs", primaryKeys = ["router", "mac"])
data class KnownMacEntity(
    /** [RouterEntity.identity], as snippets and the journal key on it. */
    val router: String,
    val mac: String,
    val firstSeenMs: Long,
)

@Dao
interface KnownMacDao {
    @Query("SELECT mac FROM known_macs WHERE router = :router")
    suspend fun macs(router: String): List<String>

    /** Already known stays as it was, first-seen time included. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addAll(macs: List<KnownMacEntity>)

    /** A forgotten router's devices go with it. */
    @Query("DELETE FROM known_macs WHERE router = :router")
    suspend fun deleteForRouter(router: String)
}

@Dao
interface RouterDao {
    @Query("SELECT * FROM routers ORDER BY lastSeenEpoch DESC")
    fun all(): Flow<List<RouterEntity>>

    /** Every saved router, once — what the background check walks. */
    @Query("SELECT * FROM routers")
    suspend fun list(): List<RouterEntity>

    @Query("SELECT COUNT(*) FROM routers")
    suspend fun count(): Int

    @Query("SELECT * FROM routers WHERE identity = :identity LIMIT 1")
    suspend fun byIdentity(identity: String): RouterEntity?

    /**
     * Every row that knocks on this address as this user. More than one is legitimate — two
     * networks, two routers, both at 192.168.1.1 — which is why this is a list and not a
     * lookup: the caller tells them apart by host key, not by address.
     */
    @Query("SELECT * FROM routers WHERE host = :host AND port = :port AND username = :username")
    suspend fun atAddress(host: String, port: Int, username: String): List<RouterEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(router: RouterEntity): Long

    /** What connecting to a saved router refreshes. Its address and credential are never written back. */
    @Query("UPDATE routers SET model = :model, summary = :summary, lastSeenEpoch = :epoch WHERE id = :id")
    suspend fun touch(id: Long, model: String, summary: String, epoch: Long)

    @Query("UPDATE routers SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    /**
     * The router answers somewhere else now — after a LAN subnet change, the saved entry has
     * to follow it or the list points at an address nothing is on.
     */
    @Query("UPDATE routers SET host = :host, port = :port WHERE id = :id")
    suspend fun rehost(id: Long, host: String, port: Int)

    @Query("DELETE FROM routers WHERE id = :id")
    suspend fun delete(id: Long)

    /** The nodes of one primary, by its identity. */
    @Query("SELECT * FROM routers WHERE meshPrimary = :primary ORDER BY name")
    suspend fun nodesOf(primary: String): List<RouterEntity>

    /** Marks a row as a node of [primary]; nulls across the board make it a plain router again. */
    @Query(
        "UPDATE routers SET meshPrimary = :primary, meshBackhaul = :backhaul, " +
            "meshSnapshot = :snapshot, meshMac = :mac WHERE id = :id"
    )
    suspend fun setMesh(id: Long, primary: String?, backhaul: String?, snapshot: String?, mac: String?)

    /** The profile a primary's nodes are built from; null forgets it. */
    @Query("UPDATE routers SET meshProfile = :profile WHERE id = :id")
    suspend fun setMeshProfile(id: Long, profile: ByteArray?)

    /** A node that joined with a freshly installed key keeps it, password gone. */
    @Query("UPDATE routers SET privateKey = :privateKey, credential = NULL WHERE id = :id")
    suspend fun setPrivateKey(id: Long, privateKey: ByteArray)

    /**
     * A password-auth router's root password changed and a fresh login proved the new one.
     * Only the sealed password moves, and only on a row that signs in with a password: a row
     * with a key keeps signing in with its key. Targeted rather than an upsert so nothing the
     * app keeps about the row (mesh, group) can be written back stale.
     */
    @Query("UPDATE routers SET credential = :credential WHERE id = :id AND privateKey IS NULL")
    suspend fun setCredential(id: Long, credential: ByteArray): Int

    /** Files the row under a list section; null takes it out of any. */
    @Query("UPDATE routers SET groupName = :group WHERE id = :id")
    suspend fun setGroup(id: Long, group: String?)
}

@Database(
    entities = [RouterEntity::class, ClientName::class, SnippetEntity::class, JournalEntity::class, KnownMacEntity::class],
    version = 10,
    exportSchema = false,
)
abstract class WrtDb : RoomDatabase() {
    abstract fun routers(): RouterDao
    abstract fun clientNames(): ClientNameDao
    abstract fun snippets(): SnippetDao
    abstract fun journal(): JournalDao
    abstract fun knownMacs(): KnownMacDao

    companion object {
        /**
         * The snippets table exactly as Room creates it on a fresh install — copied from the
         * generated `WrtDb_Impl`. Room checks the table against the entity when it opens an
         * upgraded database, so any difference here (column order, a NOT NULL, the key) would
         * crash every upgrade. `MigrationSqlTest` holds the two together.
         */
        internal const val CREATE_SNIPPETS =
            "CREATE TABLE IF NOT EXISTS `snippets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`title` TEXT NOT NULL, `command` TEXT NOT NULL, `routerIdentity` TEXT)"

        /** The change journal's table exactly as Room creates it; `MigrationSqlTest` holds the two together. */
        internal const val CREATE_JOURNAL =
            "CREATE TABLE IF NOT EXISTS `journal` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`router` TEXT NOT NULL, `epochMs` INTEGER NOT NULL, `area` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                "`screen` TEXT NOT NULL, `result` TEXT NOT NULL, `why` TEXT, `exitCode` INTEGER, `readBack` TEXT, " +
                "`rollback` TEXT, `diff` TEXT NOT NULL, `commands` TEXT NOT NULL)"

        /** The alerts' known devices; `MigrationSqlTest` holds this to the table Room generates. */
        internal const val CREATE_KNOWN_MACS =
            "CREATE TABLE IF NOT EXISTS `known_macs` (`router` TEXT NOT NULL, `mac` TEXT NOT NULL, " +
                "`firstSeenMs` INTEGER NOT NULL, PRIMARY KEY(`router`, `mac`))"

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE routers ADD COLUMN privateKey BLOB")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS client_names (" +
                        "mac TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL)"
                )
            }
        }

        /**
         * Existing rows take "host:port" as their identity — the scope their host keys were
         * pinned under all along — so nobody re-confirms a fingerprint after the upgrade.
         */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE routers ADD COLUMN identity TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE routers SET identity = host || ':' || port WHERE identity = ''")
            }
        }

        /** Mesh membership and the primary's profile: five nullable columns, no backfill. */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE routers ADD COLUMN meshPrimary TEXT")
                db.execSQL("ALTER TABLE routers ADD COLUMN meshBackhaul TEXT")
                db.execSQL("ALTER TABLE routers ADD COLUMN meshSnapshot TEXT")
                db.execSQL("ALTER TABLE routers ADD COLUMN meshMac TEXT")
                db.execSQL("ALTER TABLE routers ADD COLUMN meshProfile BLOB")
            }
        }

        /**
         * Identity is what tells two saved routers apart — the session, the host-key pins and
         * the mesh rows all key on it — so two rows sharing one is two routers the app cannot
         * tell apart: both light up as connected, and a write meant for one lands on the other.
         * The index makes that impossible from here on; first, any duplicates that already
         * exist get a fresh identity, the row seen most recently keeping the old one (and its
         * pins). The others confirm a fingerprint once more when next opened.
         */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "UPDATE routers SET identity = lower(hex(randomblob(16))) WHERE id IN (" +
                        "SELECT r.id FROM routers r WHERE EXISTS (SELECT 1 FROM routers o " +
                        "WHERE o.identity = r.identity AND o.id != r.id AND " +
                        "(o.lastSeenEpoch > r.lastSeenEpoch OR (o.lastSeenEpoch = r.lastSeenEpoch AND o.id < r.id))))"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_routers_identity ON routers(identity)")
            }
        }

        /** One nullable column: a saved router's list section. Rows without one look as before. */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE routers ADD COLUMN groupName TEXT")
            }
        }

        /** Terminal snippets: one new table, nothing else touched. */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(CREATE_SNIPPETS)
            }
        }

        /** The change journal: one new table, nothing else touched. */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(CREATE_JOURNAL)
            }
        }

        /** Background alerts' known devices: one new table, nothing else touched. */
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(CREATE_KNOWN_MACS)
            }
        }

        fun build(context: Context): WrtDb =
            Room.databaseBuilder(context, WrtDb::class.java, "wrtpulse.db")
                .addMigrations(
                    MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7,
                    MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10,
                )
                .build()
    }
}
