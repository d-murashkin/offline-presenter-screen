package dev.presentapp

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val DEFAULT_DURATION_MINUTES = 15

/** The one retained presentation; page indexes are zero-based. */
data class Deck(
    val fileName: String,
    val displayName: String,
    val pageCount: Int,
    val pageIndex: Int,
    val durationMinutes: Int,
)

/** Owns private PDF copies and their metadata. ViewModels share the application-process instance. */
class DeckStore(context: Context) {
    private val context = context.applicationContext
    private val directory = File(context.filesDir, "decks")
    private val metadataFile = File(context.filesDir, "deck.json")
    private val metadata = AtomicFile(metadataFile)
    private val mutex = Mutex()
    private var active: Deck? = null

    fun fileFor(deck: Deck): File {
        require(FILE_NAME.matches(deck.fileName)) { "Invalid private PDF filename." }
        return File(directory, deck.fileName)
    }

    suspend fun importPdf(uri: Uri, durationMinutes: Int): Deck = mutex.withLock {
        requireValidDuration(durationMinutes)
        withContext(Dispatchers.IO) {
            if (!directory.isDirectory && !directory.mkdirs()) {
                throw IOException("The PDF could not be saved. Check available storage and try again.")
            }
            val candidate = File(directory, "${UUID.randomUUID()}.pdf")
            var committed = false
            try {
                val displayName = readDisplayName(uri)
                copyPdf(uri, candidate)
                val pageCount = inspectPdf(candidate, renderFirstPage = true)
                val deck = Deck(candidate.name, displayName, pageCount, 0, durationMinutes)
                try {
                    writeMetadata(deck)
                } catch (failure: Exception) {
                    throw IOException("The PDF could not be saved. Check available storage and try again.", failure)
                }
                val previous = active
                active = deck
                committed = true
                // The commit is the only point after which the previous private copy is obsolete.
                previous?.let { fileFor(it).delete() }
                discardUnreferencedFiles(deck.fileName)
                deck
            } finally {
                if (!committed) candidate.delete()
            }
        }
    }

    suspend fun load(): Deck? = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                val json = try {
                    metadata.openRead().bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
                } catch (failure: FileNotFoundException) {
                    // AtomicFile may recover a backup in openRead(); only a truly absent record is normal.
                    if (metadataFile.exists() || File(metadataFile.path + ".bak").exists()) throw failure
                    active = null
                    discardUnreferencedFiles(null)
                    return@withContext null
                }
                val fileName = json.getString("fileName")
                if (!FILE_NAME.matches(fileName)) throw IOException("Invalid private PDF filename.")
                val actualPageCount = inspectPdf(File(directory, fileName), renderFirstPage = false)
                val duration = json.optInt("durationMinutes", DEFAULT_DURATION_MINUTES)
                    .takeIf { it in 1..240 } ?: DEFAULT_DURATION_MINUTES
                val deck = Deck(
                    fileName = fileName,
                    displayName = json.getString("displayName").ifBlank { FALLBACK_DISPLAY_NAME },
                    pageCount = actualPageCount,
                    pageIndex = json.getInt("pageIndex").coerceIn(0, actualPageCount - 1),
                    durationMinutes = duration,
                )
                // Require the complete version-one record even though the PDF owns the actual count.
                json.getInt("pageCount")
                active = deck
                discardUnreferencedFiles(fileName)
                deck
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                // A failed reload is not a replacement. Keep the last known deck and copies intact.
                throw IOException(SAVED_UNAVAILABLE, failure)
            }
        }
    }

    suspend fun savePosition(expectedFileName: String, pageIndex: Int, durationMinutes: Int) {
        requireValidDuration(durationMinutes)
        // Queue on the calling dispatcher before switching to IO, preserving UI request order.
        mutex.withLock {
            val previous = active
            if (previous == null || previous.fileName != expectedFileName) return@withLock
            withContext(Dispatchers.IO) {
                val updated = previous.copy(
                    pageIndex = pageIndex.coerceIn(0, previous.pageCount - 1),
                    durationMinutes = durationMinutes,
                )
                // Keep navigation and the chosen duration in memory even when persistence fails.
                active = updated
                try {
                    writeMetadata(updated)
                } catch (failure: Exception) {
                    throw IOException("Progress could not be saved.", failure)
                }
            }
        }
    }

    private fun readDisplayName(uri: Uri): String = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
            }?.takeIf { it.isNotBlank() } ?: FALLBACK_DISPLAY_NAME
    } catch (_: Exception) {
        FALLBACK_DISPLAY_NAME
    }

    private fun copyPdf(uri: Uri, destination: File) {
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw FileNotFoundException("The document provider returned no PDF stream.")
            input.use { source ->
                FileOutputStream(destination).use { target ->
                    source.copyTo(target)
                    target.fd.sync()
                }
            }
        } catch (failure: SecurityException) {
            throw IOException("This PDF could not be read. Choose an accessible file and try again.", failure)
        } catch (failure: Exception) {
            throw IOException("The PDF could not be copied. Check that it is accessible and that storage is available, then try again.", failure)
        }
    }

    private suspend fun inspectPdf(file: File, renderFirstPage: Boolean): Int =
        validatePdf(context, file, renderFirstPage)

    private fun writeMetadata(deck: Deck) {
        val bytes = JSONObject()
            .put("fileName", deck.fileName)
            .put("displayName", deck.displayName)
            .put("pageCount", deck.pageCount)
            .put("pageIndex", deck.pageIndex)
            .put("durationMinutes", deck.durationMinutes)
            .toString().toByteArray(Charsets.UTF_8)
        val output = metadata.startWrite()
        try {
            output.write(bytes)
            output.fd.sync()
        } catch (failure: Throwable) {
            metadata.failWrite(output)
            throw failure
        }
        metadata.finishWrite(output)
        // The pinned AndroidX implementation stages .new on every supported API.
        // Its finishWrite logs a failed rename; a remaining stage means no commit.
        val unfinished = File(metadataFile.path + ".new")
        if (unfinished.exists()) {
            unfinished.delete()
            throw IOException("Presentation metadata was not committed.")
        }
    }

    private fun discardUnreferencedFiles(retainedFileName: String?) {
        directory.listFiles()?.forEach { file ->
            if (file.isFile && file.name != retainedFileName) file.delete()
        }
    }

    private fun requireValidDuration(minutes: Int) {
        require(minutes in 1..240) { "Enter a duration from 1 to 240 minutes." }
    }

    companion object {
        private var applicationStore: DeckStore? = null

        @Synchronized
        internal fun forApplication(application: Application): DeckStore =
            applicationStore ?: DeckStore(application).also { applicationStore = it }

        private const val FALLBACK_DISPLAY_NAME = "Presentation.pdf"
        private const val SAVED_UNAVAILABLE = "The saved presentation is unavailable. Import the PDF again."
        private val FILE_NAME = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\.pdf")
    }
}
