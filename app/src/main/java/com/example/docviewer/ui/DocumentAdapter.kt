package com.example.docviewer.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.docviewer.databinding.ItemDocumentBinding
import com.example.docviewer.model.DocType
import com.example.docviewer.model.DocumentItem

class DocumentAdapter(
    private val onItemClick: (DocumentItem) -> Unit
) : ListAdapter<DocumentItem, DocumentAdapter.DocumentViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DocumentViewHolder {
        val binding = ItemDocumentBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return DocumentViewHolder(binding)
    }

    override fun onBindViewHolder(holder: DocumentViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class DocumentViewHolder(private val binding: ItemDocumentBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: DocumentItem) {
            binding.tvDocName.text = item.title
            binding.tvDocSize.text = item.getFormattedSize()
            binding.tvDocDate.text = item.getFormattedDate()

            val iconRes = when (item.docType) {
                DocType.PDF -> com.example.docviewer.R.drawable.ic_doc_pdf
                DocType.WORD -> com.example.docviewer.R.drawable.ic_doc_word
                DocType.EXCEL -> com.example.docviewer.R.drawable.ic_doc_excel
                DocType.TEXT -> com.example.docviewer.R.drawable.ic_doc_text
                DocType.ALL, DocType.OTHER -> com.example.docviewer.R.drawable.ic_doc_text
            }
            binding.ivDocIcon.setImageResource(iconRes)

            binding.root.setOnClickListener {
                onItemClick(item)
            }
        }
    }

    companion object DiffCallback : DiffUtil.ItemCallback<DocumentItem>() {
        override fun areItemsTheSame(oldItem: DocumentItem, newItem: DocumentItem): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: DocumentItem, newItem: DocumentItem): Boolean {
            return oldItem == newItem
        }
    }
}
