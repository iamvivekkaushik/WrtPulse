package com.vivekkaushik.wrtpulse.db

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * The 7→8 migration has to create the snippets table exactly as Room would on a fresh
 * install: Room checks the table against the entity when it opens an upgraded database, and
 * a mismatch crashes every upgrade. There is no room-testing here to run the migration, so
 * this reads the statement Room generated for the entity (KSP writes `WrtDb_Impl` before
 * the unit tests compile) and holds the migration's copy to it. Change the entity without
 * the migration and this fails.
 */
class MigrationSqlTest {

    private fun generatedImpl(): File {
        val roots = listOf(File("build/generated/ksp"), File("app/build/generated/ksp"))
        // The variant under test was just generated, so it is the newest copy on disk.
        return roots.filter { it.isDirectory }
            .flatMap { root -> root.walkTopDown().filter { it.name == "WrtDb_Impl.kt" }.toList() }
            .maxByOrNull { it.lastModified() }
            ?: run { fail("No generated WrtDb_Impl.kt under build/generated/ksp — did KSP run?"); error("") }
    }

    @Test
    fun `the migration creates the snippets table the way Room does`() {
        val impl = generatedImpl().readText()
        assertTrue(
            "MIGRATION_7_8's CREATE TABLE differs from the one Room generates for SnippetEntity " +
                "(copy it from ${generatedImpl().path})",
            impl.contains("execSQL(\"${WrtDb.CREATE_SNIPPETS}\")"),
        )
    }

    @Test
    fun `the snippets table has no index for a migration to miss`() {
        val impl = generatedImpl().readText()
        assertTrue(impl.lines().none { "CREATE" in it && "INDEX" in it && "`snippets`" in it })
    }

    @Test
    fun `the migration creates the journal table the way Room does`() {
        val impl = generatedImpl().readText()
        assertTrue(
            "MIGRATION_8_9's CREATE TABLE differs from the one Room generates for JournalEntity " +
                "(copy it from ${generatedImpl().path})",
            impl.contains("execSQL(\"${WrtDb.CREATE_JOURNAL}\")"),
        )
    }

    @Test
    fun `the journal table has no index for a migration to miss`() {
        val impl = generatedImpl().readText()
        assertTrue(impl.lines().none { "CREATE" in it && "INDEX" in it && "`journal`" in it })
    }

    @Test
    fun `the migration creates the known-devices table the way Room does`() {
        val impl = generatedImpl().readText()
        assertTrue(
            "MIGRATION_9_10's CREATE TABLE differs from the one Room generates for KnownMacEntity " +
                "(copy it from ${generatedImpl().path})",
            impl.contains("execSQL(\"${WrtDb.CREATE_KNOWN_MACS}\")"),
        )
    }

    @Test
    fun `the known-devices table has no index for a migration to miss`() {
        val impl = generatedImpl().readText()
        assertTrue(impl.lines().none { "CREATE" in it && "INDEX" in it && "`known_macs`" in it })
    }
}
