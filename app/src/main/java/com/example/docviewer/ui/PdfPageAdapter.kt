package com.example.docviewer.ui

import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.docviewer.databinding.ItemPdfPageBinding
import com.example.docviewer.pdf.PdfEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PdfPageAdapter(
    private val pdfEngine: PdfEngine,
    private val scope: CoroutineScope,
    private val screenWidth: Int
) : RecyclerView.Adapter<PdfPageAdapter.PdfPageViewHolder>() {

    override fun getItemCount(): Int = pdfEngine.pageCount

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PdfPageViewHolder {
        val binding = ItemPdfPageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return PdfPageViewHolder(binding)
    }

    override fun onBindViewHolder(holder: PdfPageViewHolder, position: Int) {
        holder.bind(position)
    }

    override fun onViewRecycled(holder: PdfPageViewHolder) {
        super.onViewRecycled(holder)
        holder.recycle()
    }

    inner class PdfPageViewHolder(private val binding: ItemPdfPageBinding) :
        RecyclerView.ViewHolder(binding.root) {

        private var renderJob: Job? = null
        private var currentBitmap: Bitmap? = null
        private var boundPosition: Int = -1

        fun bind(position: Int) {
            boundPosition = position
            renderJob?.cancel()

            binding.tvPageNumber.text = "${position + 1} / ${pdfEngine.pageCount}"
            binding.ivPageBitmap.setImageBitmap(null)
            binding.pbLoading.visibility = View.VISIBLE

            renderJob = scope.launch(Dispatchers.IO) {
                val pageSize = pdfEngine.getPageSize(position)
                val targetWidth = if (screenWidth > 0) screenWidth else 1080
                val targetHeight = if (pageSize != null && pageSize.width > 0) {
                    (targetWidth.toFloat() * (pageSize.height.toFloat() / pageSize.width.toFloat())).toInt()
                } else {
                    (targetWidth * 1.414f).toInt()
                }

                // Render page bitmap with Bitmap.Config.RGB_565
                val bitmap = pdfEngine.renderPage(position, targetWidth, targetHeight)

                withContext(Dispatchers.Main) {
                    binding.pbLoading.visibility = View.GONE
                    if (bitmap != null) {
                        currentBitmap = bitmap
                        binding.ivPageBitmap.setImageBitmap(bitmap)
                    }
                }
            }
        }

        fun recycle() {
            renderJob?.cancel()
            renderJob = null

            binding.ivPageBitmap.setImageDrawable(null)
            currentBitmap?.let { bmp ->
                if (!bmp.isRecycled) {
                    bmp.recycle()
                }
            }
            currentBitmap = null

            // Clean up native Pdfium page pointer (Section 6.1)
            if (boundPosition >= 0) {
                pdfEngine.releasePageHandle(boundPosition)
            }
            boundPosition = -1
        }
    }
}
