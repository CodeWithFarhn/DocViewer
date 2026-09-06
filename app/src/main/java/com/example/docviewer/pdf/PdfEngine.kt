package com.example.docviewer.pdf

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.shockwave.pdfium.PdfDocument
import com.shockwave.pdfium.PdfPasswordException
import com.shockwave.pdfium.PdfiumCore
import com.shockwave.pdfium.util.Size
import java.io.Closeable
import java.lang.reflect.Field
import java.lang.reflect.Method

sealed class PdfLoadResult {
    data class Success(val engine: PdfEngine) : PdfLoadResult()
    object PasswordProtected : PdfLoadResult()
    data class Error(val message: String, val cause: Throwable? = null) : PdfLoadResult()
}

class PdfEngine private constructor(
    private val context: Context,
    private val pdfiumCore: PdfiumCore,
    private val pdfDoc: PdfDocument,
    private val pfd: ParcelFileDescriptor
) : Closeable {

    companion object {
        private const val TAG = "PdfEngine"

        private val nativeClosePageMethod: Method? by lazy {
            try {
                PdfiumCore::class.java.getDeclaredMethod("nativeClosePage", Long::class.javaPrimitiveType).apply {
                    isAccessible = true
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not access nativeClosePage method", e)
                null
            }
        }

        private val nativePagesPtrField: Field? by lazy {
            try {
                PdfDocument::class.java.getDeclaredField("mNativePagesPtr").apply {
                    isAccessible = true
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not access mNativePagesPtr field", e)
                null
            }
        }

        fun open(context: Context, uri: Uri): PdfLoadResult {
            return try {
                val pfd = if (uri.scheme == "file" || uri.scheme == null) {
                    val file = java.io.File(uri.path ?: "")
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                } else {
                    try {
                        context.contentResolver.openFileDescriptor(uri, "r")
                    } catch (e: Exception) {
                        val path = uri.path
                        if (path != null && java.io.File(path).exists()) {
                            ParcelFileDescriptor.open(java.io.File(path), ParcelFileDescriptor.MODE_READ_ONLY)
                        } else null
                    }
                } ?: return PdfLoadResult.Error("Failed to open file descriptor for URI: $uri")

                val pdfiumCore = PdfiumCore(context.applicationContext)
                val doc = try {
                    pdfiumCore.newDocument(pfd)
                } catch (e: PdfPasswordException) {
                    pfd.close()
                    return PdfLoadResult.PasswordProtected
                }

                PdfLoadResult.Success(PdfEngine(context.applicationContext, pdfiumCore, doc, pfd))
            } catch (e: Exception) {
                Log.e(TAG, "Error opening PDF: $uri", e)
                PdfLoadResult.Error(e.message ?: "Failed to open PDF document", e)
            }
        }
    }

    private val lock = Any()
    private var isClosed = false

    val pageCount: Int
        get() = synchronized(lock) {
            if (isClosed) 0 else pdfiumCore.getPageCount(pdfDoc)
        }

    fun getPageSize(pageIndex: Int): Size? {
        return synchronized(lock) {
            if (isClosed) null else {
                try {
                    pdfiumCore.openPage(pdfDoc, pageIndex)
                    pdfiumCore.getPageSize(pdfDoc, pageIndex)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to get page size for page $pageIndex", e)
                    null
                }
            }
        }
    }

    /**
     * Renders a page using Bitmap.Config.RGB_565 to halve memory footprint per Section 4.2
     */
    fun renderPage(pageIndex: Int, targetWidth: Int, targetHeight: Int): Bitmap? {
        synchronized(lock) {
            if (isClosed) return null
            return try {
                pdfiumCore.openPage(pdfDoc, pageIndex)
                val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.RGB_565)
                pdfiumCore.renderPageBitmap(pdfDoc, bitmap, pageIndex, 0, 0, targetWidth, targetHeight)
                bitmap
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "OOM rendering page $pageIndex", e)
                null
            } catch (e: Exception) {
                Log.e(TAG, "Error rendering page $pageIndex", e)
                null
            }
        }
    }

    /**
     * Closes an individual native page handle when recycled in RecyclerView (Section 6.1 mitigation)
     */
    fun releasePageHandle(pageIndex: Int) {
        synchronized(lock) {
            if (isClosed) return
            try {
                @Suppress("UNCHECKED_CAST")
                val pagesMap = nativePagesPtrField?.get(pdfDoc) as? MutableMap<Int, Long>
                val pagePtr = pagesMap?.remove(pageIndex)
                if (pagePtr != null && pagePtr != 0L) {
                    nativeClosePageMethod?.invoke(pdfiumCore, pagePtr)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error releasing native page handle $pageIndex", e)
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (isClosed) return
            isClosed = true
            try {
                pdfiumCore.closeDocument(pdfDoc)
            } catch (e: Exception) {
                Log.e(TAG, "Error closing PdfDocument", e)
            }
            try {
                pfd.close()
            } catch (e: Exception) {
                Log.e(TAG, "Error closing ParcelFileDescriptor", e)
            }
        }
    }
}
