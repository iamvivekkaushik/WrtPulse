package com.vivekkaushik.wrtpulse.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Hands a file to a share sheet without writing it anywhere: the bytes stay in this process's
 * memory and the receiving app reads them through a pipe. Used for WireGuard's Share .conf
 * (#20), whose file holds a private key that must not be stored on the phone.
 *
 * One file at a time, under a fresh random path, gone at [clear] (the QR page calls it when it
 * closes), after [TTL_MS], or when the process ends. Not exported: a receiving app reads only
 * the one URI the share grants it.
 */
class MemoryShareProvider : ContentProvider() {

    private class Held(val name: String, val mime: String, val bytes: ByteArray, val untilMs: Long)

    companion object {
        /** Long enough for the app the user picked to read the file; nothing needs it later. */
        const val TTL_MS = 10 * 60_000L

        private val held = ConcurrentHashMap<String, Held>()

        fun authority(context: Context): String = "${context.packageName}.memshare"

        /** Offers [bytes] as [name]; the one file offered before goes. */
        fun offer(context: Context, name: String, mime: String, bytes: ByteArray): Uri {
            clear()
            val token = UUID.randomUUID().toString()
            held[token] = Held(name, mime, bytes.copyOf(), SystemClock.elapsedRealtime() + TTL_MS)
            return Uri.Builder().scheme("content").authority(authority(context)).appendPath(token).appendPath(name).build()
        }

        /** Drops whatever is offered: a read after this finds nothing. */
        fun clear() {
            held.values.forEach { it.bytes.fill(0) }
            held.clear()
        }

        private fun lookup(uri: Uri): Held? {
            val token = uri.pathSegments.firstOrNull() ?: return null
            val h = held[token] ?: return null
            if (SystemClock.elapsedRealtime() > h.untilMs) {
                held.remove(token)?.bytes?.fill(0)
                return null
            }
            return h
        }
    }

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? = lookup(uri)?.mime

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val h = lookup(uri) ?: return null
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply {
            addRow(
                columns.map {
                    when (it) {
                        OpenableColumns.DISPLAY_NAME -> h.name
                        OpenableColumns.SIZE -> h.bytes.size.toLong()
                        else -> null
                    }
                }.toTypedArray()
            )
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("read only")
        val h = lookup(uri) ?: throw FileNotFoundException("no longer offered")
        return openPipeHelper(uri, h.mime, null, h.bytes.copyOf()) { output, _, _, _, data ->
            try {
                FileOutputStream(output.fileDescriptor).use { it.write(data) }
            } catch (_: java.io.IOException) {
                // The reader closed its end early.
            } finally {
                data?.fill(0)
            }
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("read only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
