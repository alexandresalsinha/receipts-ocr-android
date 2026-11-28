package com.example.receiptsocr.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * Renders an imported receipt PDF into one tall composite JPEG so it can flow through the same
 * extraction pipeline as a photo: the JPEG is what gets stored for display and sent to Gemini.
 * Pages are stacked top-to-bottom, reusing [ReceiptImageGlue]'s layout math and caps.
 */
object PdfReceiptRenderer {

    private const val MAX_PAGES = 10
    private const val TARGET_WIDTH_PX = 1400
    private const val MAX_TOTAL_HEIGHT_PX = 18_000
    private const val JPEG_QUALITY = 92

    /** True if [bytes] look like a PDF document (standard "%PDF-" header). */
    fun isPdf(bytes: ByteArray): Boolean {
        if (bytes.size < 5) return false
        return bytes.copyOfRange(0, 5).toString(Charsets.US_ASCII) == "%PDF-"
    }

    /**
     * Renders [pdfBytes] to a single JPEG. PdfRenderer needs a seekable file descriptor, so the
     * bytes are spilled to a cache temp file for the duration of the render.
     * @throws IOException if the PDF cannot be opened or has no renderable pages.
     */
    fun renderToJpeg(context: Context, pdfBytes: ByteArray): ByteArray {
        val tempFile = File.createTempFile("import_", ".pdf", context.cacheDir)
        try {
            tempFile.writeBytes(pdfBytes)
            return renderFile(tempFile)
        } catch (e: SecurityException) {
            // PdfRenderer throws SecurityException for password-protected documents.
            throw IOException("The PDF is password-protected and cannot be read.", e)
        } catch (e: OutOfMemoryError) {
            throw IOException("Ran out of memory rendering the PDF. Try a smaller document.", e)
        } finally {
            tempFile.delete()
        }
    }

    private fun renderFile(file: File): ByteArray {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { renderer ->
                if (renderer.pageCount == 0) throw IOException("The selected PDF has no pages.")

                // Page sizes are in PDF points; only their aspect ratio matters for the layout.
                val pageSizes = (0 until renderer.pageCount).map { index ->
                    renderer.openPage(index).use { page -> page.width to page.height }
                }
                val layout = ReceiptImageGlue.computeCompositeLayout(
                    pageSizes, TARGET_WIDTH_PX, MAX_PAGES, MAX_TOTAL_HEIGHT_PX
                )
                if (layout.totalHeight <= 0) throw IOException("Could not render the selected PDF.")

                val composite = Bitmap.createBitmap(
                    TARGET_WIDTH_PX, layout.totalHeight, Bitmap.Config.RGB_565
                )
                val canvas = Canvas(composite)

                var y = 0f
                for (index in 0 until layout.usedSegments) {
                    val scaledHeight = layout.scaledHeights[index]
                    // PdfRenderer requires an ARGB_8888 destination; render one page at a time so
                    // only one page bitmap plus the growing composite are ever resident.
                    val pageBitmap = Bitmap.createBitmap(
                        TARGET_WIDTH_PX, scaledHeight, Bitmap.Config.ARGB_8888
                    )
                    // PDF pages can be transparent; give them the paper-white background a
                    // receipt photo would have.
                    pageBitmap.eraseColor(Color.WHITE)
                    renderer.openPage(index).use { page ->
                        page.render(pageBitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                    canvas.drawBitmap(pageBitmap, 0f, y, null)
                    pageBitmap.recycle()
                    y += scaledHeight
                }

                val output = ByteArrayOutputStream()
                composite.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
                composite.recycle()
                return output.toByteArray()
            }
        }
    }
}
