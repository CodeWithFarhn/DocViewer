package com.example.docviewer.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

import androidx.core.content.FileProvider
import java.io.File

object ShareHelper {

    /**
     * Shares a document directly to WhatsApp or WhatsApp Business, falling back to system chooser.
     */
    fun shareDocumentToWhatsApp(context: Context, documentUri: Uri, mimeType: String, title: String = "") {
        val shareableUri: Uri = if (documentUri.scheme == "content") {
            documentUri
        } else {
            try {
                val file = File(documentUri.path ?: "")
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            } catch (e: Exception) {
                documentUri
            }
        }

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = if (mimeType.isNotBlank()) mimeType else "*/*"
            putExtra(Intent.EXTRA_STREAM, shareableUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        // Try standard WhatsApp first
        shareIntent.setPackage("com.whatsapp")
        try {
            context.startActivity(shareIntent)
            return
        } catch (_: ActivityNotFoundException) {
            // Standard WhatsApp not found, try WhatsApp Business
        }

        // Try WhatsApp Business (w4b)
        shareIntent.setPackage("com.whatsapp.w4b")
        try {
            context.startActivity(shareIntent)
            return
        } catch (_: ActivityNotFoundException) {
            // Neither WhatsApp version installed; remove package constraint and use chooser
        }

        // Fallback to standard system chooser
        shareIntent.setPackage(null)
        try {
            val chooserTitle = if (title.isNotBlank()) "Share $title via" else "Share document via"
            context.startActivity(Intent.createChooser(shareIntent, chooserTitle))
        } catch (e: Exception) {
            Toast.makeText(context, "No application found to share this document", Toast.LENGTH_SHORT).show()
        }
    }
}
