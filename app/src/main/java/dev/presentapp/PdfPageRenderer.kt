package dev.presentapp

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import kotlin.math.floor
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Native pages and descriptors never leave this serialized worker boundary. */
class PdfPageRenderer {
    private val mutex = Mutex()
    private var renderer: PdfRenderer? = null
    private var document: String? = null
    private var targetWidth = 0
    private var targetHeight = 0
    private val cache = LinkedHashMap<Int, Bitmap>(3, 0.75f, true)

    suspend fun open(file: File): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (document == file.absolutePath && renderer != null) return@withLock renderer!!.pageCount
            closeLocked()
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = try { PdfRenderer(descriptor) } catch (error: Throwable) { descriptor.close(); throw error }
            document = file.absolutePath
            renderer!!.pageCount
        }
    }

    suspend fun retainNeighborhood(pageIndex: Int) = withContext(Dispatchers.IO) {
        mutex.withLock { cache.keys.removeAll { it < pageIndex - 1 || it > pageIndex + 1 } }
    }

    suspend fun render(pageIndex: Int, maxWidthPx: Int, maxHeightPx: Int): Bitmap = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(maxWidthPx > 0 && maxHeightPx > 0)
            if (targetWidth != maxWidthPx || targetHeight != maxHeightPx) {
                cache.clear()
                targetWidth = maxWidthPx
                targetHeight = maxHeightPx
            }
            cache[pageIndex]?.let { return@withLock it }
            val pdf = checkNotNull(renderer) { "No presentation is open." }
            val bitmap = pdf.openPage(pageIndex).use { page ->
                val size = fittedBitmapSize(page.width, page.height, maxWidthPx, maxHeightPx)
                val result = Bitmap.createBitmap(size.first, size.second, Bitmap.Config.ARGB_8888)
                result.eraseColor(Color.WHITE)
                val scale = minOf(size.first.toFloat() / page.width, size.second.toFloat() / page.height)
                val matrix = Matrix().apply { setScale(scale, scale) }
                try { page.render(result, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
                catch (error: Throwable) { result.recycle(); throw error }
                result
            }
            cache[pageIndex] = bitmap
            while (cache.size > 3) cache.remove(cache.keys.first())
            // Eviction drops references, never recycles a bitmap Compose may still draw.
            bitmap
        }
    }

    suspend fun close() = withContext(Dispatchers.IO) { mutex.withLock { closeLocked() } }

    private fun closeLocked() {
        cache.clear()
        targetWidth = 0
        targetHeight = 0
        document = null
        renderer?.close()
        renderer = null
    }
}

internal fun fittedBitmapSize(pageWidth: Int, pageHeight: Int, maxWidth: Int, maxHeight: Int): Pair<Int, Int> {
    require(pageWidth > 0 && pageHeight > 0 && maxWidth > 0 && maxHeight > 0)
    val scale = minOf(maxWidth.toDouble() / pageWidth, maxHeight.toDouble() / pageHeight, sqrt(2_000_000.0 / pageWidth / pageHeight))
    var width = floor(pageWidth * scale).toInt().coerceAtLeast(1)
    var height = floor(pageHeight * scale).toInt().coerceAtLeast(1)
    // Minimum one-pixel edges must not defeat the budget on extremely narrow pages.
    if (width.toLong() * height > 2_000_000L) {
        if (width >= height) width = 2_000_000 / height else height = 2_000_000 / width
    }
    return width to height
}

internal fun pageIndexFor(pageNumber: Int, pageCount: Int): Int? =
    if (pageNumber in 1..pageCount) pageNumber - 1 else null

internal data class RenderRequest(val document: String, val pageIndex: Int, val width: Int, val height: Int, val generation: Long)
