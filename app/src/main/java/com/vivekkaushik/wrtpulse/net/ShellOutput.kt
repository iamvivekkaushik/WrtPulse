package com.vivekkaushik.wrtpulse.net

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/**
 * What a shell prints, read off [input] as text. Blocks a thread while it waits, so it is
 * meant to run on an IO dispatcher.
 *
 * Ends normally only when the shell itself exited, which [exited] is asked once the output
 * has ended. When the connection under it went instead — Android closes a backgrounded app's
 * sockets within seconds (#62) — it fails with [SshException.Disconnected], so the terminal
 * can tell the two apart and open another shell for a link that dropped.
 *
 * Cancelling the collector interrupts a read that waits for output. Otherwise a tab closed
 * while its shell sat idle would wait here until the shell next printed — and the shell
 * would not be closed until then, leaving it and its pty up on the router.
 */
internal fun shellOutput(input: InputStream, exited: () -> Boolean): Flow<String> = flow {
    val buffer = ByteArray(4 * 1024)
    val utf8 = Utf8Chunks()
    while (currentCoroutineContext().isActive) {
        val read = try {
            runInterruptible { input.read(buffer) }
        } catch (e: IOException) {
            // An interrupted read throws InterruptedIOException: that was the cancel.
            currentCoroutineContext().ensureActive()
            throw SshException.Disconnected(e)
        }
        if (read < 0) break
        val text = utf8.decode(buffer, read)
        if (text.isNotEmpty()) emit(text)
    }
    val rest = utf8.finish()
    if (rest.isNotEmpty()) emit(rest)
    currentCoroutineContext().ensureActive()
    if (!exited()) throw SshException.Disconnected()
}

/**
 * The lines a command prints (`logread -f`, a firmware download), read off [input] until it
 * ends. Blocks a thread while it waits, so it is meant to run on an IO dispatcher.
 *
 * Cancelling the collector interrupts a read that waits for the next line, as in
 * [shellOutput]: a follow on a quiet router would otherwise hold the collector — and the
 * channel — until the router next logged something, and a Logs view left and come back to
 * would wait behind it.
 */
internal fun lineOutput(input: InputStream): Flow<String> = flow {
    val reader = input.bufferedReader()
    while (true) {
        val line = try {
            runInterruptible { reader.readLine() }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw e
        } ?: break
        emit(line)
    }
}

/**
 * UTF-8 text from bytes that arrive in reads of any size. A character whose bytes straddle
 * two reads is held back until the rest of it comes, rather than drawn as replacement
 * characters (U+FFFD) on either side of the cut. Bytes that are not UTF-8 at all still come
 * out as U+FFFD, as they did when each read was decoded on its own.
 */
internal class Utf8Chunks {

    private val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)

    /** The first bytes of a character the last read cut short: at most three. */
    private var carry = ByteArray(0)

    /** The text in the first [length] bytes of [bytes], after whatever the last read cut short. */
    fun decode(bytes: ByteArray, length: Int = bytes.size): String {
        val input = if (carry.isEmpty()) {
            ByteBuffer.wrap(bytes, 0, length)
        } else {
            ByteBuffer.wrap(carry + bytes.copyOf(length))
        }
        val text = drain(input, endOfInput = false)
        // What the decoder left is the start of a character still on its way.
        carry = ByteArray(input.remaining()).also { input.get(it) }
        return text
    }

    /** The stream ended: a character it cut short comes out as U+FFFD. */
    fun finish(): String {
        val text = drain(ByteBuffer.wrap(carry), endOfInput = true)
        carry = ByteArray(0)
        val tail = CharBuffer.allocate(4)
        decoder.flush(tail)
        decoder.reset()
        return text + String(tail.array(), 0, tail.position())
    }

    private fun drain(input: ByteBuffer, endOfInput: Boolean): String {
        val text = StringBuilder()
        while (true) {
            // UTF-8 never makes more chars than it had bytes, so one pass is the norm.
            val out = CharBuffer.allocate(input.remaining() + 2)
            val result = decoder.decode(input, out, endOfInput)
            text.append(out.array(), 0, out.position())
            if (!result.isOverflow) return text.toString()
        }
    }
}
