package com.example.engine.renderer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.example.engine.core.IPdfRenderer
import com.example.engine.core.PdfDocumentInfo
import com.example.engine.core.PdfLoadResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.min
import kotlin.math.sqrt

/**
 * [PdfRenderer] is not thread-safe: only one page may be open at a time and
 * open/render/close must not race. Every access to [renderer]/[pfd]/[tempFile]
 * and to the bitmap cache therefore happens under [lock].
 *
 * A plain [ReentrantLock] (not a coroutine Mutex) is used because
 * [getPageCount]/[getPageDimensions]/[close] are non-suspending in
 * [IPdfRenderer]. The suspending entry points run on [Dispatchers.IO], so
 * blocking there is fine; [close] never blocks its caller (often the main
 * thread in onCleared): it closes synchronously when idle, otherwise queues
 * the close behind the in-flight operation on the fair lock. Page count and dimensions are snapshotted at
 * open time into volatile immutable state, so the synchronous getters never
 * touch the renderer (or the lock) at all and are safe to call from
 * composition.
 */
class AndroidNativePdfRenderer(private val context: Context) : IPdfRenderer {

    // Fair, so a queued close runs before operations queued after it.
    private val lock = ReentrantLock(true)
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var tempFile: File? = null

    /**
     * Identity of the currently open document: the URI plus a generation that
     * increments on every open/close. Cache keys include it, so a bitmap from
     * a previous document (even the same URI reopened after an edit) can never
     * be served for the current one. Guarded by [lock].
     */
    private var documentGeneration = 0L
    private var currentDocumentKey: String? = null

    // Snapshots taken under the lock at open time; read lock-free afterwards.
    @Volatile
    private var pageCountSnapshot = 0

    @Volatile
    private var pageDimensionsSnapshot: List<Pair<Int, Int>> = emptyList()

    // Cache rendered page bitmaps to ensure 60fps scrolling without re-rendering every frame
    // Uses up to 25% of max app memory
    private val maxMemory = (Runtime.getRuntime().maxMemory() / 1024).toInt()
    private val cacheSize = maxMemory / 4
    private val pageBitmapCache = object : LruCache<String, Bitmap>(cacheSize) {
        override fun sizeOf(key: String, bitmap: Bitmap): Int {
            return bitmap.byteCount / 1024
        }
    }

    override suspend fun openDocument(uri: Uri): PdfLoadResult = withContext(Dispatchers.IO) {
        withRendererLock {
            currentCoroutineContext().ensureActive()
            closeInternal()

            // Resources are held in locals and only published to the fields on
            // success, so every failure path can release exactly what it made.
            var localTemp: File? = null
            var localPfd: ParcelFileDescriptor? = null
            var localRenderer: PdfRenderer? = null
            try {
                val fileSize: Long
                // If it's a content URI, copy safely to a temporary cache file to obtain a seekable FileDescriptor
                if (uri.scheme == "file") {
                    val f = File(uri.path ?: "")
                    if (!f.exists() || f.length() == 0L) {
                        return@withContext PdfLoadResult.Corrupted("File does not exist or is empty")
                    }
                    fileSize = f.length()
                    localPfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                } else {
                    val inputStream = context.contentResolver.openInputStream(uri)
                        ?: return@withContext PdfLoadResult.Corrupted("Cannot access file stream")
                    // UUID, not currentTimeMillis: two opens in the same
                    // millisecond must not share (and delete) one temp file.
                    val temp = File(context.cacheDir, "temp_render_${UUID.randomUUID()}.pdf")
                    localTemp = temp
                    inputStream.use { input ->
                        FileOutputStream(temp).use { output -> input.copyTo(output) }
                    }
                    currentCoroutineContext().ensureActive()
                    if (temp.length() == 0L) {
                        return@withContext PdfLoadResult.Corrupted("File is empty (0 bytes)")
                    }
                    fileSize = temp.length()
                    localPfd = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
                }

                localRenderer = try {
                    PdfRenderer(localPfd)
                } catch (e: SecurityException) {
                    return@withContext PdfLoadResult.PasswordRequired("Password protected PDF: ${e.message}")
                } catch (e: Exception) {
                    return@withContext PdfLoadResult.Corrupted("Unable to parse PDF: ${e.localizedMessage}")
                } catch (e: LinkageError) {
                    // Native PdfRenderer unavailable (e.g. Robolectric, which
                    // has no PdfRenderer shadow): UnsatisfiedLinkError is an
                    // Error, not an Exception, so it must not escape and crash
                    // the caller (ViewModel loadDocument launches this async).
                    return@withContext PdfLoadResult.Corrupted(
                        "PDF renderer unavailable: ${e.localizedMessage}"
                    )
                }

                // Snapshot page count/dimensions while serialized; pages are
                // closed in finally even if reading one throws.
                val dimensions = ArrayList<Pair<Int, Int>>(localRenderer.pageCount)
                for (i in 0 until localRenderer.pageCount) {
                    val page = localRenderer.openPage(i)
                    try {
                        dimensions.add(Pair(page.width, page.height))
                    } finally {
                        page.close()
                    }
                }

                // Publish only now that nothing can fail part-way.
                tempFile = localTemp
                pfd = localPfd
                renderer = localRenderer
                documentGeneration++
                currentDocumentKey = "${uri}#$documentGeneration"
                pageCountSnapshot = localRenderer.pageCount
                pageDimensionsSnapshot = dimensions
                localTemp = null
                localPfd = null
                localRenderer = null

                PdfLoadResult.Success(
                    PdfDocumentInfo(
                        uri = uri,
                        title = uri.lastPathSegment ?: "Document",
                        pageCount = pageCountSnapshot,
                        fileSize = fileSize
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PdfLoadResult.Error(e)
            } catch (e: LinkageError) {
                // e.g. openPage/pageCount hitting an unshadowed native method
                // while snapshotting dimensions.
                PdfLoadResult.Corrupted("PDF renderer unavailable: ${e.localizedMessage}")
            } finally {
                // No-ops on success (locals nulled above); on any failure or
                // cancellation this releases the renderer, FD and temp file.
                try {
                    localRenderer?.close()
                } catch (_: Exception) {
                } catch (_: LinkageError) {}
                try {
                    localPfd?.close()
                } catch (_: Exception) {
                } catch (_: LinkageError) {}
                try {
                    localTemp?.delete()
                } catch (_: Exception) {}
            }
        }
    }

    override suspend fun renderPage(pageIndex: Int, targetWidth: Int, targetHeight: Int): Bitmap? =
        withContext(Dispatchers.IO) {
            withRendererLock {
                currentCoroutineContext().ensureActive()
                val r = renderer ?: return@withContext null
                val documentKey = currentDocumentKey ?: return@withContext null
                if (pageIndex < 0 || pageIndex >= r.pageCount) return@withContext null

                // Cache is consulted only inside the lock and keyed by the
                // open document, so switching documents can never return a
                // stale page and a concurrent close/open cannot interleave.
                val cacheKey = "${documentKey}_${pageIndex}_${targetWidth}_${targetHeight}"
                pageBitmapCache.get(cacheKey)?.let { cached ->
                    if (!cached.isRecycled) return@withContext cached
                    pageBitmapCache.remove(cacheKey)
                }

                var bitmap: Bitmap? = null
                try {
                    val page = r.openPage(pageIndex)
                    try {
                        val originalWidth = page.width
                        val originalHeight = page.height
                        if (originalWidth <= 0 || originalHeight <= 0) return@withContext null

                        // Calculate scale factor while preserving aspect ratio
                        var scale = when {
                            targetWidth > 0 && targetHeight > 0 -> min(
                                targetWidth.toDouble() / originalWidth,
                                targetHeight.toDouble() / originalHeight
                            )
                            targetWidth > 0 -> targetWidth.toDouble() / originalWidth
                            else -> 1.5
                        }
                        // Cap the bitmap: a huge page box or target size must
                        // not allocate an unbounded ARGB bitmap (OOM).
                        scale = min(scale, MAX_BITMAP_DIMENSION.toDouble() / originalWidth)
                        scale = min(scale, MAX_BITMAP_DIMENSION.toDouble() / originalHeight)
                        val pixels = originalWidth.toDouble() * originalHeight * scale * scale
                        if (pixels > MAX_BITMAP_PIXELS) {
                            scale *= sqrt(MAX_BITMAP_PIXELS / pixels)
                        }

                        val renderWidth = (originalWidth * scale).toInt()
                            .coerceIn(1, MAX_BITMAP_DIMENSION)
                        val renderHeight = (originalHeight * scale).toInt()
                            .coerceIn(1, MAX_BITMAP_DIMENSION)

                        val created = Bitmap.createBitmap(
                            renderWidth, renderHeight, Bitmap.Config.ARGB_8888
                        )
                        bitmap = created
                        created.eraseColor(Color.WHITE) // Blank white page background

                        val matrix = Matrix()
                        // Derive the matrix scale from the capped bitmap size
                        // so rounding/capping cannot distort or clip the page.
                        matrix.postScale(
                            renderWidth.toFloat() / originalWidth,
                            renderHeight.toFloat() / originalHeight
                        )

                        page.render(created, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    } finally {
                        // Page must close even if render throws, otherwise the
                        // renderer is wedged for every later page.
                        page.close()
                    }

                    val rendered = bitmap ?: return@withContext null
                    pageBitmapCache.put(cacheKey, rendered)
                    bitmap = null // ownership passes to the cache/caller
                    rendered
                } catch (e: CancellationException) {
                    bitmap?.recycle()
                    throw e
                } catch (_: Exception) {
                    // Never recycle a cached/displayed bitmap; this one was
                    // never published, so reclaim it immediately.
                    bitmap?.recycle()
                    null
                } catch (_: LinkageError) {
                    // Native PdfRenderer.Page.render unavailable (Robolectric).
                    bitmap?.recycle()
                    null
                }
            }
        }

    override fun getPageCount(): Int = pageCountSnapshot

    override fun getPageDimensions(pageIndex: Int): Pair<Int, Int>? =
        pageDimensionsSnapshot.getOrNull(pageIndex)

    override fun close() {
        if (lock.tryLock()) {
            try {
                closeInternal()
            } finally {
                lock.unlock()
            }
        } else {
            // An open/render is in flight; queue the close behind it on the
            // fair lock instead of blocking the caller (often main thread)
            // on file I/O. Operations queued after this close therefore run
            // against the closed renderer (render -> null, open -> reopen).
            CoroutineScope(Dispatchers.IO).launch {
                lock.lock()
                try {
                    closeInternal()
                } finally {
                    lock.unlock()
                }
            }
        }
    }

    private suspend inline fun <T> withRendererLock(block: suspend () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    /** Caller must hold [lock]. */
    private fun closeInternal() {
        try {
            renderer?.close()
        } catch (_: Exception) {
        } catch (_: LinkageError) {}
        renderer = null

        try {
            pfd?.close()
        } catch (_: Exception) {
        } catch (_: LinkageError) {}
        pfd = null

        try {
            tempFile?.delete()
        } catch (_: Exception) {}
        tempFile = null

        documentGeneration++
        currentDocumentKey = null
        pageCountSnapshot = 0
        pageDimensionsSnapshot = emptyList()
        // Evict (do not recycle: bitmaps may still be on screen).
        pageBitmapCache.evictAll()
    }

    private companion object {
        /** Per-side cap; the viewer asks for at most 3200x4200. */
        const val MAX_BITMAP_DIMENSION = 4096

        /** ~16.7 MP, i.e. at most ~64 MB for one ARGB_8888 page bitmap. */
        const val MAX_BITMAP_PIXELS = 16_777_216.0
    }
}
