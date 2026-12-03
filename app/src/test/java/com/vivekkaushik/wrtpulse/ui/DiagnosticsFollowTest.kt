package com.vivekkaushik.wrtpulse.ui

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.ScrollState
import com.vivekkaushik.wrtpulse.ui.screens.followTail
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Diagnostics output following its last line, on a real [ScrollState]. A finger on the
 * panel holds its scroll at [MutatePriority.UserInput]; a scroll the screen makes meanwhile runs
 * at the default priority and loses to it with a CancellationException.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticsFollowTest {

    @Test
    fun `a line that lands under a finger does not end the follow`() = runTest {
        val state = ScrollState(0)
        val bottom = MutableStateFlow(0)
        val follow = launch { followTail(state, bottom) { true } }
        runCurrent()
        bottom.value = 100
        runCurrent()
        assertEquals(100, state.value)

        val finger = launch { state.scroll(MutatePriority.UserInput) { awaitCancellation() } }
        runCurrent()
        bottom.value = 200
        runCurrent()
        // The finger has the panel; it stays where it is held.
        assertEquals(100, state.value)

        finger.cancel()
        runCurrent()
        bottom.value = 300
        runCurrent()
        assertEquals(300, state.value)
        assertTrue(follow.isActive)
        follow.cancel()
    }

    @Test
    fun `scrolled up to read, the panel stays put`() = runTest {
        val state = ScrollState(0)
        val bottom = MutableStateFlow(0)
        var following = false
        val follow = launch { followTail(state, bottom) { following } }
        runCurrent()
        bottom.value = 100
        runCurrent()
        assertEquals(0, state.value)

        following = true
        bottom.value = 200
        runCurrent()
        assertEquals(200, state.value)
        follow.cancel()
    }
}
