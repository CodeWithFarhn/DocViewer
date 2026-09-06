package com.example.docviewer.model

import android.net.Uri
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class DocType {
    ALL,
    PDF,
    WORD,
    EXCEL,
    TEXT,
    OTHER
}

data class DocumentItem(
    val id: Long,
    val title: String,
    val uri: Uri,
    val path: String,
    val size: Long,
    val dateModified: Long,
    val mimeType: String,
    val docType: DocType
) {
    fun getFormattedSize(): String {
        if (size <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB")
        var digitGroups = (Math.log10(size.toDouble()) / Math.log10(1024.0)).toInt()
        if (digitGroups >= units.size) digitGroups = units.size - 1
        return String.format(Locale.US, "%.1f %s", size / Math.pow(1024.0, digitGroups.toDouble()), units[digitGroups])
    }

    fun getFormattedDate(): String {
        val sdf = SimpleDateFormat("MMM dd, yyyy", Locale.getDefault())
        // MediaStore.DATE_MODIFIED is in seconds
        return sdf.format(Date(dateModified * 1000L))
    }
}
