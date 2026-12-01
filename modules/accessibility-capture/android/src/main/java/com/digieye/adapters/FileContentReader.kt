package com.digieye.adapters

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader

class FileContentReader(private val context: Context) {

    companion object {
        private const val TAG = "FileContentReader"
        private const val MAX_TEXT_CHARS = 4000
    }

    data class FileContent(
        val text: String,
        val totalPages: Int = 1,
        val currentPage: Int = 1,
        val hasMore: Boolean = false
    )

    fun readFile(uri: Uri, mimeType: String, page: Int = 1): FileContent? {
        return try {
            when {
                mimeType == "application/pdf" -> readPdf(uri, page)
                mimeType.startsWith("text/") -> readText(uri, page)
                mimeType == "application/json" -> readText(uri, page)
                mimeType == "application/xml" || mimeType == "text/xml" -> readText(uri, page)
                else -> {
                    Log.w(TAG, "Unsupported mime type: $mimeType")
                    null
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error reading file", e)
            null
        }
    }

    private fun readPdf(uri: Uri, page: Int): FileContent? {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
        return pfd.use { descriptor ->
            val renderer = PdfRenderer(descriptor)
            renderer.use { r ->
                val totalPages = r.pageCount
                val pageIndex = (page - 1).coerceIn(0, totalPages - 1)

                val pdfPage = r.openPage(pageIndex)
                // PdfRenderer doesn't extract text directly — we render to bitmap and note
                // that full text extraction would require a library like iText or Apache PDFBox.
                // For now, return page count info so the user knows the structure.
                val pageWidth = pdfPage.width
                val pageHeight = pdfPage.height
                pdfPage.close()

                // Use a simple approach: try to read raw text from the PDF
                val text = extractPdfText(descriptor, pageIndex)
                    ?: "This is a PDF document with $totalPages pages. I can see page ${pageIndex + 1} but I need the full text extraction feature to read its contents. You could try summarizing it instead."

                FileContent(
                    text = text,
                    totalPages = totalPages,
                    currentPage = pageIndex + 1,
                    hasMore = pageIndex + 1 < totalPages
                )
            }
        }
    }

    private fun extractPdfText(pfd: ParcelFileDescriptor, pageIndex: Int): String? {
        // Basic PDF text extraction is limited without a library.
        // Return null to fall back to the description message.
        // Phase 3+ can add Apache PDFBox or similar.
        return null
    }

    private fun readText(uri: Uri, page: Int): FileContent? {
        val inputStream = context.contentResolver.openInputStream(uri) ?: return null
        return inputStream.use { stream ->
            val reader = BufferedReader(InputStreamReader(stream))
            val allText = reader.readText()

            // Paginate by character chunks
            val pageSize = MAX_TEXT_CHARS
            val totalPages = ((allText.length + pageSize - 1) / pageSize).coerceAtLeast(1)
            val pageIndex = (page - 1).coerceIn(0, totalPages - 1)

            val start = pageIndex * pageSize
            val end = (start + pageSize).coerceAtMost(allText.length)
            val pageText = allText.substring(start, end)

            FileContent(
                text = pageText,
                totalPages = totalPages,
                currentPage = pageIndex + 1,
                hasMore = pageIndex + 1 < totalPages
            )
        }
    }
}
