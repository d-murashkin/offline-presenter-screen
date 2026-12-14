package dev.presentapp

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.system.Os
import android.test.AndroidTestCase
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Exercises the actual private filesystem, AtomicFile, and platform PDF parser/renderer. */
@Suppress("DEPRECATION")
class DeckStoreTest : AndroidTestCase() {
    private lateinit var root: File
    private lateinit var isolatedContext: Context

    override fun setUp() {
        super.setUp()
        root = File(context.cacheDir, "deck-store-test-${UUID.randomUUID()}")
        check(root.mkdirs())
        isolatedContext = object : ContextWrapper(context) {
            override fun getFilesDir(): File = root
            override fun getApplicationContext(): Context = this
        }
    }

    override fun tearDown() {
        try {
            root.deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    fun testInvalidAndEmptyImportsPreserveCommittedDeck() = runBlocking {
        val store = DeckStore(isolatedContext)
        val deck = store.importPdf(pdf("original.pdf", 3), 27)
        store.savePosition(deck.fileName, 1, 27)
        val committedMetadata = File(root, "deck.json").readBytes()
        val retainedPdf = store.fileFor(deck)
        val retainedBytes = retainedPdf.readBytes()

        for ((name, bytes) in listOf("invalid.pdf" to "not a PDF".toByteArray(), "empty.pdf" to byteArrayOf())) {
            val candidate = File(root, name).apply { writeBytes(bytes) }
            expectFailure("This file could not be opened as a PDF.") {
                store.importPdf(Uri.fromFile(candidate), 27)
            }
            assertTrue(committedMetadata.contentEquals(File(root, "deck.json").readBytes()))
            assertTrue(retainedBytes.contentEquals(retainedPdf.readBytes()))
            assertEquals(1, File(root, "decks").listFiles()!!.size)
            val reopened = DeckStore(isolatedContext).load()!!
            assertEquals(deck.fileName, reopened.fileName)
            assertEquals(1, reopened.pageIndex)
            assertEquals(27, reopened.durationMinutes)
        }
    }

    fun testMetadataCommitFailurePreservesPreviousDeck() = runBlocking {
        val store = DeckStore(isolatedContext)
        val previous = store.importPdf(pdf("previous.pdf", 3), DEFAULT_DURATION_MINUTES)
        store.savePosition(previous.fileName, 1, 19)
        val committedMetadata = File(root, "deck.json").readBytes()
        val candidate = pdf("candidate.pdf", 1)
        // Keep decks/ writable for the copy, but deny the metadata's parent directory
        // a new staging/backup entry on both old and new AtomicFile implementations.
        Os.chmod(root.absolutePath, 0b101000000)
        try {
            expectFailure("The PDF could not be saved. Check available storage and try again.") {
                store.importPdf(candidate, 19)
            }
        } finally {
            Os.chmod(root.absolutePath, 0b111000000)
        }
        assertTrue(committedMetadata.contentEquals(File(root, "deck.json").readBytes()))
        assertTrue(store.fileFor(previous).isFile)
        assertEquals(1, File(root, "decks").listFiles()!!.size)
        val restored = DeckStore(isolatedContext).load()!!
        assertEquals(previous.fileName, restored.fileName)
        assertEquals(1, restored.pageIndex)
        assertEquals(19, restored.durationMinutes)
    }

    fun testFinalRenameFailureDoesNotReplaceRetainedDeck() = runBlocking {
        val store = DeckStore(isolatedContext)
        val previous = store.importPdf(pdf("previous.pdf", 3), DEFAULT_DURATION_MINUTES)
        store.savePosition(previous.fileName, 1, 19)
        val committedMetadata = File(root, "deck.json").readBytes()
        val candidate = pdf("candidate.pdf", 1)
        // An existing stage can be overwritten despite a read-only parent; final rename cannot.
        val stage = File(root, "deck.json.new").apply { writeText("interrupted write") }
        Os.chmod(root.absolutePath, 0b101000000)
        try {
            expectFailure("The PDF could not be saved. Check available storage and try again.") {
                store.importPdf(candidate, 19)
            }
        } finally {
            Os.chmod(root.absolutePath, 0b111000000)
            stage.delete()
        }
        assertTrue(committedMetadata.contentEquals(File(root, "deck.json").readBytes()))
        assertTrue(store.fileFor(previous).isFile)
        val restored = DeckStore(isolatedContext).load()!!
        assertEquals(previous.fileName, restored.fileName)
        assertEquals(1, restored.pageIndex)
        assertEquals(19, restored.durationMinutes)
    }

    fun testReplacementUsesPrivateFilenameAndDeletesOnlyObsoleteCopy() = runBlocking {
        val store = DeckStore(isolatedContext)
        val previous = store.importPdf(pdf("provider-original-name.pdf", 3), 42)
        val replacement = store.importPdf(pdf("replacement.pdf", 1), 42)
        assertFalse(store.fileFor(previous).exists())
        assertTrue(store.fileFor(replacement).isFile)
        assertFalse(replacement.fileName == "replacement.pdf")
        assertTrue(replacement.fileName.matches(Regex("[0-9a-f-]{36}\\.pdf")))
        assertEquals("Presentation.pdf", replacement.displayName)
        assertEquals(1, replacement.pageCount)
        assertEquals(0, replacement.pageIndex)
        assertEquals(42, replacement.durationMinutes)
        assertEquals(replacement, DeckStore(isolatedContext).load())
    }

    fun testStalePositionWriteDoesNotChangeReplacementDeck() = runBlocking {
        val store = DeckStore(isolatedContext)
        val previous = store.importPdf(pdf("previous.pdf", 3), 19)
        val replacement = store.importPdf(pdf("replacement.pdf", 2), 42)
        store.savePosition(replacement.fileName, 1, 42)

        store.savePosition(previous.fileName, 0, 73)

        val reopenedStore = DeckStore(isolatedContext)
        val reopened = reopenedStore.load()!!
        assertEquals(replacement.copy(pageIndex = 1), reopened)
        assertTrue(reopenedStore.fileFor(reopened).isFile)
        assertFalse(reopenedStore.fileFor(previous).exists())
    }

    fun testStartupDiscardsUnreferencedCopiesOnlyInsideDeckDirectory() = runBlocking {
        val store = DeckStore(isolatedContext)
        val deck = store.importPdf(pdf("source.pdf", 3), DEFAULT_DURATION_MINUTES)
        val orphan = File(root, "decks/${UUID.randomUUID()}.pdf").apply { writeText("interrupted copy") }
        val unrelated = File(root, "unrelated.txt").apply { writeText("must stay") }
        assertEquals(deck, DeckStore(isolatedContext).load())
        assertFalse(orphan.exists())
        assertTrue(store.fileFor(deck).isFile)
        assertEquals("must stay", unrelated.readText())
    }

    fun testAbsentMetadataIsEmptyAndDiscardsInterruptedFirstImport() = runBlocking {
        val decks = File(root, "decks").apply { mkdirs() }
        val orphan = File(decks, "${UUID.randomUUID()}.pdf").apply { writeText("partial PDF") }
        assertNull(DeckStore(isolatedContext).load())
        assertFalse(orphan.exists())
    }

    fun testCorruptMetadataReportsUnavailable() = runBlocking {
        val store = DeckStore(isolatedContext)
        store.importPdf(pdf("source.pdf", 1), DEFAULT_DURATION_MINUTES)
        File(root, "deck.json").writeText("{this is not JSON")
        expectFailure("The saved presentation is unavailable. Import the PDF again.") {
            DeckStore(isolatedContext).load()
        }
    }

    fun testMissingActivePdfReportsUnavailable() = runBlocking {
        val store = DeckStore(isolatedContext)
        val deck = store.importPdf(pdf("source.pdf", 1), DEFAULT_DURATION_MINUTES)
        assertTrue(store.fileFor(deck).delete())
        expectFailure("The saved presentation is unavailable. Import the PDF again.") {
            DeckStore(isolatedContext).load()
        }
    }

    fun testSavedIndexAndDurationNormalizeAgainstRealPdf() = runBlocking {
        val store = DeckStore(isolatedContext)
        val deck = store.importPdf(pdf("source.pdf", 3), DEFAULT_DURATION_MINUTES)
        val metadata = File(root, "deck.json")
        val json = JSONObject(metadata.readText())
            .put("pageCount", 999)
            .put("pageIndex", 99)
            .put("durationMinutes", 0)
        metadata.writeText(json.toString())
        val restoredStore = DeckStore(isolatedContext)
        val restored = restoredStore.load()!!
        assertEquals(deck.fileName, restored.fileName)
        assertEquals(3, restored.pageCount)
        assertEquals(2, restored.pageIndex)
        assertEquals(15, restored.durationMinutes)
        val replacement = restoredStore.importPdf(pdf("replacement.pdf", 1), restored.durationMinutes)
        assertEquals(15, replacement.durationMinutes)
    }

    fun testSavedPositionAndDurationSurviveNewStoreInstance() = runBlocking {
        val store = DeckStore(isolatedContext)
        val deck = store.importPdf(pdf("source.pdf", 3), DEFAULT_DURATION_MINUTES)
        store.savePosition(deck.fileName, 2, 73)
        val restored = DeckStore(isolatedContext).load()!!
        assertEquals(2, restored.pageIndex)
        assertEquals(73, restored.durationMinutes)
    }

    fun testRapidPositionWritesRetainTheLastRequestedPositionAndDuration() = runBlocking {
        val store = DeckStore(isolatedContext)
        val deck = store.importPdf(pdf("source.pdf", 3), DEFAULT_DURATION_MINUTES)
        coroutineScope {
            repeat(60) { request ->
                launch(start = CoroutineStart.UNDISPATCHED) { store.savePosition(deck.fileName, request % 3, request + 1) }
            }
        }
        val restored = DeckStore(isolatedContext).load()!!
        assertEquals(2, restored.pageIndex)
        assertEquals(60, restored.durationMinutes)
    }

    fun testCancelingStartupValidationDoesNotDeleteRetainedPdf() = runBlocking {
        val store = DeckStore(isolatedContext)
        val deck = store.importPdf(pdf("source.pdf", 3), DEFAULT_DURATION_MINUTES)
        val validationStarted = CompletableDeferred<Unit>()
        val delayedValidationContext = object : ContextWrapper(isolatedContext) {
            override fun getApplicationContext(): Context = this
            override fun bindService(intent: Intent, connection: ServiceConnection, flags: Int): Boolean {
                validationStarted.complete(Unit)
                return true
            }
            override fun unbindService(connection: ServiceConnection) = Unit
        }
        val loading = launch { DeckStore(delayedValidationContext).load() }
        validationStarted.await()
        loading.cancelAndJoin()
        assertTrue(store.fileFor(deck).isFile)
        assertEquals(deck, DeckStore(isolatedContext).load())
    }

    fun testTemporaryValidatorFailureDoesNotDeleteRetainedPdf() = runBlocking {
        val validatorContext = object : ContextWrapper(isolatedContext) {
            var failBinding = false
            override fun getApplicationContext(): Context = this
            override fun bindService(intent: Intent, connection: ServiceConnection, flags: Int): Boolean =
                !failBinding && super.bindService(intent, connection, flags)
        }
        val store = DeckStore(validatorContext)
        val deck = store.importPdf(pdf("source.pdf", 3), DEFAULT_DURATION_MINUTES)
        validatorContext.failBinding = true
        expectFailure("The saved presentation is unavailable. Import the PDF again.") {
            store.load()
        }
        assertTrue(store.fileFor(deck).isFile)
        store.savePosition(deck.fileName, 1, 27)
        validatorContext.failBinding = false
        assertEquals(deck.copy(pageIndex = 1, durationMinutes = 27), DeckStore(validatorContext).load())
    }

    fun testMetadataCannotReferenceOutsidePrivateDeckDirectory() = runBlocking {
        val store = DeckStore(isolatedContext)
        store.importPdf(pdf("source.pdf", 1), DEFAULT_DURATION_MINUTES)
        val outside = File(root, "outside.pdf").apply { writeText("not owned by decks") }
        val metadata = File(root, "deck.json")
        metadata.writeText(JSONObject(metadata.readText()).put("fileName", "../outside.pdf").toString())
        expectFailure("The saved presentation is unavailable. Import the PDF again.") {
            DeckStore(isolatedContext).load()
        }
        assertEquals("not owned by decks", outside.readText())
    }

    private suspend fun expectFailure(expectedMessage: String, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected IOException: $expectedMessage")
        } catch (failure: IOException) {
            assertEquals(expectedMessage, failure.message)
        }
    }

    private fun pdf(name: String, pageCount: Int): Uri {
        val file = File(root, name)
        val document = PdfDocument()
        try {
            repeat(pageCount) { index ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(300, 200, index + 1).create())
                page.canvas.drawColor(Color.WHITE)
                page.canvas.drawText("SLIDE ${index + 1}", 20f, 100f, Paint().apply {
                    color = Color.BLACK
                    textSize = 32f
                })
                document.finishPage(page)
            }
            file.outputStream().use { document.writeTo(it) }
        } finally {
            document.close()
        }
        return Uri.fromFile(file)
    }
}
