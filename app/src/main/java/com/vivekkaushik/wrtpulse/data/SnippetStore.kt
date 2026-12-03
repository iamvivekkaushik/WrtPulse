package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.db.SnippetDao
import com.vivekkaushik.wrtpulse.db.SnippetEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow

/** What the New and Edit dialogs hand back. An [id] of 0 is a new snippet. */
data class SnippetDraft(
    val id: Long = 0,
    val title: String,
    val command: String,
    /** The current router's identity when "Only for" is on; null offers it on every router. */
    val routerIdentity: String? = null,
)

/**
 * The user's own snippets, kept in Room on this phone and never sent to the router. Whatever
 * the dialog hands over passes through [SnippetText] again before it is stored, so a saved
 * snippet is always one line that a tap can insert without pressing Enter.
 */
class SnippetStore(private val dao: SnippetDao) {

    val all: Flow<List<SnippetEntity>> = dao.all()

    /**
     * Writes a new snippet or an edit. False, with nothing written, when the draft breaks a
     * rule or the database refuses the write: the dialog stays open then and says so.
     */
    suspend fun save(draft: SnippetDraft): Boolean {
        val title = SnippetText.oneLine(draft.title).trim()
        val command = SnippetText.insertable(draft.command)
        if (SnippetText.problem(title, command) != null) return false
        return try {
            if (draft.id == 0L) {
                dao.insert(SnippetEntity(title = title, command = command, routerIdentity = draft.routerIdentity))
            } else {
                dao.update(draft.id, title, command, draft.routerIdentity)
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    suspend fun delete(id: Long) = dao.delete(id)

    /**
     * A router was forgotten. Its own snippets go with it: a router added again gets a fresh
     * identity, so they could never be offered anywhere again. The ones for every router stay.
     */
    suspend fun forgetRouter(identity: String) = dao.deleteForRouter(identity)
}
