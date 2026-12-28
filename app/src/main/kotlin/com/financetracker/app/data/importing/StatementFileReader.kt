package com.financetracker.app.data.importing

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class StatementFilePayload(
    val fileName: String,
    val bytes: ByteArray,
)

/**
 * Reads a user-picked or shared statement `Uri` through Android's ContentResolver
 * without requesting broad storage permissions.
 */
object StatementFileReader {
    private const val MAX_FILE_SIZE_BYTES = 10 * 1024 * 1024 // 10 MB safety limit

    suspend fun read(contentResolver: ContentResolver, uri: Uri): Result<StatementFilePayload> =
        withContext(Dispatchers.IO) {
            runCatching {
                val fileName = resolveDisplayName(contentResolver, uri) ?: "statement.txt"
                val stream = contentResolver.openInputStream(uri)
                    ?: error("Could not open the selected file.")

                val bytes = stream.use { input ->
                    val data = input.readBytes()
                    if (data.size > MAX_FILE_SIZE_BYTES) {
                        error("File is too large (over 10 MB).")
                    }
                    data
                }
                StatementFilePayload(fileName = fileName, bytes = bytes)
            }
        }

    private fun resolveDisplayName(contentResolver: ContentResolver, uri: Uri): String? {
        return contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
    }
}
