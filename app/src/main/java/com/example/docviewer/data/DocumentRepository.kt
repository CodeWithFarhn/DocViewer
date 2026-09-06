package com.example.docviewer.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.example.docviewer.model.DocType
import com.example.docviewer.model.DocumentItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class DocumentRepository(private val context: Context) {

    companion object {
        private const val TAG = "DocumentRepository"

        private val PDF_MIMES = setOf(
            "application/pdf"
        )
        private val WORD_MIMES = setOf(
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-word.document.macroEnabled.12"
        )
        private val EXCEL_MIMES = setOf(
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-excel.sheet.macroEnabled.12"
        )
        private val TEXT_MIMES = setOf(
            "text/plain"
        )
    }

    suspend fun queryDocuments(filterType: DocType = DocType.ALL, searchQuery: String = ""): List<DocumentItem> {
        return withContext(Dispatchers.IO) {
            val documentsMap = mutableMapOf<String, DocumentItem>() // Keyed by normalized path

            // Source 1: MediaStore.Downloads (On Android 10 / API 29+, non-media downloaded files live here)
            queryMediaStoreDownloads(documentsMap)

            // Source 2: MediaStore.Files
            queryMediaStoreFiles(documentsMap)

            // Source 3: Direct scan of known public document directories
            // (Discovers files in .nomedia folders like Telegram/WhatsApp and unindexed files)
            scanDirectDirectories(documentsMap)

            Log.i(TAG, "Total unique documents discovered across all sources: ${documentsMap.size}")

            val sortedList = documentsMap.values.sortedByDescending { it.dateModified }

            // Apply in-memory filter chip and search filtering
            val filtered = sortedList.filter { item ->
                val matchesType = when (filterType) {
                    DocType.ALL -> true
                    DocType.PDF -> item.docType == DocType.PDF
                    DocType.WORD -> item.docType == DocType.WORD
                    DocType.EXCEL -> item.docType == DocType.EXCEL
                    DocType.TEXT -> item.docType == DocType.TEXT
                    DocType.OTHER -> false
                }
                val matchesSearch = if (searchQuery.isBlank()) {
                    true
                } else {
                    item.title.contains(searchQuery, ignoreCase = true)
                }
                matchesType && matchesSearch
            }

            Log.i(TAG, "Filtered count: ${filtered.size} (filter=$filterType, query='$searchQuery')")
            filtered
        }
    }

    private fun queryMediaStoreDownloads(dest: MutableMap<String, DocumentItem>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return

        val collectionUri: Uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Downloads._ID,
            MediaStore.Downloads.DISPLAY_NAME,
            MediaStore.Downloads.DATA,
            MediaStore.Downloads.SIZE,
            MediaStore.Downloads.DATE_MODIFIED,
            MediaStore.Downloads.MIME_TYPE
        )

        var count = 0
        try {
            context.contentResolver.query(collectionUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DATA)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DATE_MODIFIED)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.MIME_TYPE)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: ""
                    val path = cursor.getString(dataCol) ?: ""
                    val size = cursor.getLong(sizeCol)
                    val dateModified = cursor.getLong(dateCol)
                    val mimeType = cursor.getString(mimeCol) ?: ""

                    val docType = inferDocType(name, path, mimeType)
                    if (docType != DocType.OTHER && size > 0) {
                        val contentUri = ContentUris.withAppendedId(collectionUri, id)
                        val normKey = normalizePath(path.ifBlank { name })
                        if (!dest.containsKey(normKey)) {
                            dest[normKey] = DocumentItem(
                                id = id,
                                title = if (name.isNotBlank()) name else path.substringAfterLast('/'),
                                uri = contentUri,
                                path = path,
                                size = size,
                                dateModified = dateModified,
                                mimeType = mimeType.ifBlank { inferMimeType(name) },
                                docType = docType
                            )
                            count++
                        }
                    }
                }
            }
            Log.i(TAG, "MediaStore.Downloads yielded $count new documents")
        } catch (e: Exception) {
            Log.w(TAG, "Error querying MediaStore.Downloads", e)
        }
    }

    private fun queryMediaStoreFiles(dest: MutableMap<String, DocumentItem>) {
        val collectionUri: Uri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.MIME_TYPE
        )

        var count = 0
        try {
            context.contentResolver.query(collectionUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATA)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: ""
                    val path = cursor.getString(dataCol) ?: ""
                    val size = cursor.getLong(sizeCol)
                    val dateModified = cursor.getLong(dateCol)
                    val mimeType = cursor.getString(mimeCol) ?: ""

                    val docType = inferDocType(name, path, mimeType)
                    if (docType != DocType.OTHER && size > 0) {
                        val normKey = normalizePath(path.ifBlank { name })
                        if (!dest.containsKey(normKey)) {
                            val contentUri = ContentUris.withAppendedId(collectionUri, id)
                            dest[normKey] = DocumentItem(
                                id = id,
                                title = if (name.isNotBlank()) name else path.substringAfterLast('/'),
                                uri = contentUri,
                                path = path,
                                size = size,
                                dateModified = dateModified,
                                mimeType = mimeType.ifBlank { inferMimeType(name) },
                                docType = docType
                            )
                            count++
                        }
                    }
                }
            }
            Log.i(TAG, "MediaStore.Files yielded $count new documents")
        } catch (e: Exception) {
            Log.w(TAG, "Error querying MediaStore.Files", e)
        }
    }

    private fun scanDirectDirectories(dest: MutableMap<String, DocumentItem>) {
        val candidateRoots = mutableListOf<File>()

        try {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)?.let { candidateRoots.add(it) }
        } catch (_: Exception) {}

        try {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)?.let { candidateRoots.add(it) }
        } catch (_: Exception) {}

        candidateRoots.add(File("/storage/emulated/0/Download"))
        candidateRoots.add(File("/storage/emulated/0/Documents"))
        candidateRoots.add(File("/storage/emulated/0/documents"))
        candidateRoots.add(File("/storage/emulated/0/Telegram/Telegram Documents"))
        candidateRoots.add(File("/storage/emulated/0/WhatsApp/Media/WhatsApp Documents"))
        candidateRoots.add(File("/storage/emulated/0/WhatsApp Business/Media/WhatsApp Business Documents"))
        candidateRoots.add(File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents"))
        candidateRoots.add(File("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Documents"))

        var count = 0
        for (root in candidateRoots) {
            if (!root.exists() || !root.isDirectory) continue
            scanDirectory(root, depth = 0, maxDepth = 1, dest) { count++ }
        }

        Log.i(TAG, "Direct directory scan yielded $count new documents")
    }

    private fun scanDirectory(
        dir: File,
        depth: Int,
        maxDepth: Int,
        dest: MutableMap<String, DocumentItem>,
        onNewDoc: () -> Unit
    ) {
        val files = dir.listFiles() ?: return
        for (file in files) {
            if (file.isDirectory) {
                if (depth < maxDepth && !file.name.startsWith(".") && file.name != "Android") {
                    scanDirectory(file, depth + 1, maxDepth, dest, onNewDoc)
                }
            } else if (file.isFile && file.length() > 0) {
                val docType = inferDocType(file.name, file.absolutePath, "")
                if (docType != DocType.OTHER) {
                    val normKey = normalizePath(file.absolutePath)
                    if (!dest.containsKey(normKey)) {
                        dest[normKey] = DocumentItem(
                            id = file.absolutePath.hashCode().toLong(),
                            title = file.name,
                            uri = Uri.fromFile(file),
                            path = file.absolutePath,
                            size = file.length(),
                            dateModified = file.lastModified() / 1000L,
                            mimeType = inferMimeType(file.name),
                            docType = docType
                        )
                        onNewDoc()
                    }
                }
            }
        }
    }

    private fun normalizePath(path: String): String {
        return try {
            File(path).canonicalPath.lowercase(Locale.ROOT)
        } catch (_: Exception) {
            path.lowercase(Locale.ROOT)
        }
    }

    private fun inferDocType(name: String, path: String, mimeType: String): DocType {
        val lowerName = name.lowercase(Locale.ROOT)
        val lowerPath = path.lowercase(Locale.ROOT)
        val lowerMime = mimeType.lowercase(Locale.ROOT)

        return when {
            lowerName.endsWith(".pdf") || lowerPath.endsWith(".pdf") || lowerMime in PDF_MIMES -> DocType.PDF
            lowerName.endsWith(".docx") || lowerName.endsWith(".doc") ||
                    lowerPath.endsWith(".docx") || lowerPath.endsWith(".doc") || lowerMime in WORD_MIMES -> DocType.WORD
            lowerName.endsWith(".xlsx") || lowerName.endsWith(".xls") ||
                    lowerPath.endsWith(".xlsx") || lowerPath.endsWith(".xls") || lowerMime in EXCEL_MIMES -> DocType.EXCEL
            lowerName.endsWith(".txt") || lowerPath.endsWith(".txt") || lowerMime in TEXT_MIMES -> DocType.TEXT
            else -> DocType.OTHER
        }
    }

    private fun inferMimeType(fileName: String): String {
        val lower = fileName.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".pdf") -> "application/pdf"
            lower.endsWith(".docx") -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            lower.endsWith(".doc") -> "application/msword"
            lower.endsWith(".xlsx") -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            lower.endsWith(".xls") -> "application/vnd.ms-excel"
            lower.endsWith(".txt") -> "text/plain"
            else -> "application/octet-stream"
        }
    }
}
