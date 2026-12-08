package com.vivekkaushik.wrtpulse.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.Executors

class ShellOutputTest {

    /** Hands out [chunks] one per read, the way a pipe gives whatever has arrived, then ends. */
    private class Chunked(private val chunks: List<ByteArray>) : InputStream() {
        private var next = 0
        override fun read(): Int = error("read in chunks")
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val chunk = chunks.getOrNull(next++) ?: return -1
            chunk.copyInto(b, off)
            return chunk.size
        }
    }

    /** [text]'s bytes, cut after each of [cuts]. */
    private fun cut(text: String, vararg cuts: Int): List<ByteArray> {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val ends = cuts.toList() + bytes.size
        return ends.mapIndexed { i, end -> bytes.copyOfRange(if (i == 0) 0 else ends[i - 1], end) }
    }

    private fun decodeAll(chunks: List<ByteArray>): String {
        val utf8 = Utf8Chunks()
        return chunks.joinToString("") { utf8.decode(it) } + utf8.finish()
    }

    @Test
    fun `a character split across reads is drawn whole`() {
        // é is 2 bytes, € 3, 😀 4 (two chars): cut each at every point inside it.
        for (ch in listOf("é", "€", "😀")) {
            val text = "a${ch}b"
            val size = ch.toByteArray(Charsets.UTF_8).size
            for (at in 2..size) {
                assertEquals("$ch cut after byte ${at - 1}", text, decodeAll(cut(text, at)))
            }
        }
    }

    @Test
    fun `text read a byte at a time comes out unchanged`() {
        val text = "ls → ✓ done 😀 — naïve"
        val bytes = text.toByteArray(Charsets.UTF_8)
        assertEquals(text, decodeAll(bytes.map { byteArrayOf(it) }))
    }

    @Test
    fun `nothing is held back once a character is complete`() {
        val utf8 = Utf8Chunks()
        val bytes = "€".toByteArray(Charsets.UTF_8)
        assertEquals("", utf8.decode(bytes.copyOfRange(0, 2)))
        assertEquals("€", utf8.decode(bytes.copyOfRange(2, 3)))
        assertEquals("x", utf8.decode("x".toByteArray()))
    }

    @Test
    fun `bytes that are not UTF-8 still come out as replacement characters`() {
        val utf8 = Utf8Chunks()
        assertEquals("a�b", utf8.decode(byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 'b'.code.toByte())))
        // A lead byte followed by one that can't continue it: both bytes are text of their own.
        assertEquals("�x", utf8.decode(byteArrayOf(0xE2.toByte(), 'x'.code.toByte())))
    }

    @Test
    fun `a character the stream cut short ends as a replacement character`() {
        val bytes = "a€".toByteArray(Charsets.UTF_8)
        assertEquals("a�", decodeAll(listOf(bytes.copyOfRange(0, 3))))
    }

    @Test
    fun `only the given length of a read is decoded`() {
        val buffer = "ab€stale".toByteArray(Charsets.UTF_8)
        val utf8 = Utf8Chunks()
        assertEquals("ab", utf8.decode(buffer, 3))
        assertEquals("€", utf8.decode(byteArrayOf(0x82.toByte(), 0xAC.toByte(), 'z'.code.toByte()), 2))
    }

    @Test
    fun `the shell's output keeps a character split across reads`() = runBlocking {
        val out = shellOutput(Chunked(cut("prompt € ok", 8)), exited = { true }).toList()
        assertEquals("prompt € ok", out.joinToString(""))
        assertTrue(out.none { '�' in it })
    }

    @Test
    fun `output that ends without the shell exiting is a dropped connection`() = runBlocking {
        val failure = runCatching {
            shellOutput(Chunked(listOf("hi".toByteArray())), exited = { false }).toList()
        }.exceptionOrNull()
        assertTrue("$failure", failure is SshException.Disconnected)
    }

    /**
     * Collects [output] the way the app does: on a thread of its own (the main thread there),
     * with the read on IO, so the read runs in a producer coroutine that the collector has to
     * wait for. Cancels it once the read is waiting, and returns how the collector ended. A
     * read that the cancel can't end fails this rather than hangs it.
     */
    private fun cancelWhileWaiting(output: Flow<String>): Throwable? = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            var failure: Throwable? = null
            val job = CoroutineScope(main).launch {
                try {
                    output.flowOn(Dispatchers.IO).collect { }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure = e
                }
            }
            delay(300)
            assertTrue("the read is waiting", job.isActive)
            job.cancel()
            withTimeout(5_000) { job.join() }
            failure
        } finally {
            main.close()
        }
    }

    /**
     * A tab closed while its shell sits idle. The read waits on a pipe nothing is written to;
     * cancelling the collector must end it, or the terminal never gets to close the channel.
     */
    @Test
    fun `cancelling the collector ends a read that waits for output`() {
        val idle = PipedInputStream(PipedOutputStream())
        // The cancel is not mistaken for the link going.
        assertNull(cancelWhileWaiting(shellOutput(idle, exited = { true })))
    }

    @Test
    fun `a command's lines come out as they are printed`() = runBlocking {
        val lines = lineOutput(Chunked(cut("one\ntwo € and\nthree", 6, 9))).toList()
        assertEquals(listOf("one", "two € and", "three"), lines)
    }

    /** `logread -f` on a quiet router: the Logs view left must not wait for its next line. */
    @Test
    fun `cancelling a follow ends a read that waits for the next line`() {
        val quiet = PipedInputStream(PipedOutputStream())
        assertNull(cancelWhileWaiting(lineOutput(quiet)))
    }
}
