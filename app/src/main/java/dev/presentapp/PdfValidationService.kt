package dev.presentapp

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** One validation per isolated process: Android 8 PDFium retains errors after a bad open. */
class PdfValidationService : Service() {
    override fun onBind(intent: Intent): IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != VALIDATE || reply == null) return super.onTransact(code, data, reply, flags)
            val descriptor = ParcelFileDescriptor.CREATOR.createFromParcel(data)
            val renderFirst = data.readInt() != 0
            try {
                val renderer = try {
                    PdfRenderer(descriptor)
                } catch (error: Throwable) {
                    descriptor.close()
                    throw error
                }
                val count = renderer.use {
                    if (it.pageCount < 1) throw IOException(INVALID_PDF)
                    if (renderFirst) {
                        it.openPage(0).use { page ->
                            if (page.width <= 0 || page.height <= 0) throw IOException(INVALID_PDF)
                            val scale = minOf(512.0 / page.width, 512.0 / page.height)
                            val bitmap = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                            try {
                                bitmap.eraseColor(Color.WHITE)
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            } finally {
                                bitmap.recycle()
                            }
                        }
                    }
                    it.pageCount
                }
                reply.writeInt(count)
            } catch (error: Exception) {
                reply.writeInt(0)
                reply.writeString(if (error is SecurityException) PROTECTED_PDF else INVALID_PDF)
            }
            return true
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Do not let a cached isolated process carry PDFium's stale native error into another import.
        Process.killProcess(Process.myPid())
    }

    companion object {
        const val VALIDATE = IBinder.FIRST_CALL_TRANSACTION
        const val INVALID_PDF = "This file could not be opened as a PDF."
        const val PROTECTED_PDF = "This PDF is password-protected or uses unsupported encryption. Export an unprotected PDF and try again."
    }
}

internal suspend fun validatePdf(context: Context, file: File, renderFirst: Boolean): Int = withContext(Dispatchers.IO) {
    val bound = AtomicBoolean(false)
    lateinit var connection: ServiceConnection
    fun unbind() {
        if (bound.compareAndSet(true, false)) context.unbindService(connection)
    }
    try {
        val binder = suspendCancellableCoroutine { continuation ->
            connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    if (continuation.isActive) continuation.resume(service)
                }
                override fun onServiceDisconnected(name: ComponentName) {
                    if (continuation.isActive) continuation.resumeWithException(IOException("PDF validation was interrupted. Try importing again."))
                }
                override fun onNullBinding(name: ComponentName) {
                    if (continuation.isActive) continuation.resumeWithException(IOException("PDF validation could not start. Try importing again."))
                }
            }
            bound.set(true)
            try {
                if (!context.bindService(Intent(context, PdfValidationService::class.java), connection, Context.BIND_AUTO_CREATE)) {
                    bound.set(false)
                    continuation.resumeWithException(IOException("PDF validation could not start. Try importing again."))
                }
            } catch (error: Exception) {
                bound.set(false)
                continuation.resumeWithException(error)
            }
            continuation.invokeOnCancellation { unbind() }
        }
        val request = Parcel.obtain()
        val response = Parcel.obtain()
        try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                descriptor.writeToParcel(request, 0)
                request.writeInt(if (renderFirst) 1 else 0)
                if (!binder.transact(PdfValidationService.VALIDATE, request, response, 0)) throw IOException(PdfValidationService.INVALID_PDF)
            }
            val count = response.readInt()
            if (count <= 0) throw IOException(response.readString() ?: PdfValidationService.INVALID_PDF)
            count
        } finally {
            request.recycle()
            response.recycle()
        }
    } finally {
        unbind()
    }
}
