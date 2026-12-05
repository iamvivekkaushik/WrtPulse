package com.vivekkaushik.wrtpulse.data

import com.vivekkaushik.wrtpulse.R
import com.vivekkaushik.wrtpulse.text.Outcome
import com.vivekkaushik.wrtpulse.text.TestStrings
import com.vivekkaushik.wrtpulse.text.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The journal's UiText/Outcome path (#18): the kind decides the entry, the words are stored resolved. */
class JournalOutcomeTest {

    private val sink = ListSink()
    private val journal = Journal("home", sink, CoroutineScope(Dispatchers.Unconfined), clock = { 1L }, text = TestStrings::resolve)
    private val screen = UiText.res(R.string.services_journal_screen)
    private val title = UiText.res(R.string.services_action_restart_named, "dnsmasq")

    private fun act(outcome: Outcome) = runBlocking {
        journal.action(JournalArea.System, screen, title, listOf("/etc/init.d/dnsmasq restart")) { outcome }
    }

    @Test
    fun `done is kept, with the title and read-back in the words shown`() {
        act(Outcome.done(title))
        val entry = sink.entries.single()
        assertEquals(JournalResult.Kept, entry.result)
        assertEquals("System › Services", entry.screen)
        assertEquals("Restart dnsmasq", entry.title)
        assertEquals("Restart dnsmasq", entry.readBack)
        assertEquals(listOf("/etc/init.d/dnsmasq restart"), entry.commands)
    }

    @Test
    fun `failed carries the router's exit code, not one read out of the words`() {
        act(Outcome.failed(UiText.res(R.string.common_failed, UiText.verbatim("command failed")), exitCode = 4))
        val entry = sink.entries.single()
        assertEquals(JournalResult.Failed, entry.result)
        assertEquals("Failed: command failed", entry.why)
        assertEquals(4, entry.exitCode)
    }

    @Test
    fun `not sent leaves no entry`() {
        act(Outcome.notSent(UiText.verbatim("anything")))
        assertTrue(sink.entries.isEmpty())
    }
}
