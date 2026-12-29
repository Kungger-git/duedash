package com.duedash.app.data

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * SAF document bytes. Import/export/backup logic all lives in Rust; this only moves UTF-8
 * text between a user-chosen document and the app.
 */
object Documents {
    val CSV_MIME_TYPES = arrayOf(
        "text/csv",
        "text/comma-separated-values",
        "text/plain",
        "application/csv",
        "application/vnd.ms-excel",
        "application/octet-stream",
    )

    val JSON_MIME_TYPES = arrayOf(
        "application/json",
        "text/plain",
        "application/octet-stream",
    )

    const val CSV_MIME = "text/csv"
    const val JSON_MIME = "application/json"

    suspend fun readText(resolver: ContentResolver, uri: Uri): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val stream = resolver.openInputStream(uri)
                    ?: error("The selected file could not be opened.")
                stream.use { input -> input.readBytes().toString(Charsets.UTF_8) }
            }
        }

    suspend fun writeText(resolver: ContentResolver, uri: Uri, text: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val stream = resolver.openOutputStream(uri, "wt")
                    ?: resolver.openOutputStream(uri)
                    ?: error("The selected file could not be written.")
                stream.use { output -> output.write(text.toByteArray(Charsets.UTF_8)) }
            }
        }

    fun exportCsvName(year: Int, month: Int, day: Int): String =
        String.format(Locale.US, "duedash-%04d-%02d-%02d.csv", year, month, day)

    fun exportBackupName(year: Int, month: Int, day: Int): String =
        String.format(Locale.US, "duedash-backup-%04d-%02d-%02d.json", year, month, day)
}
