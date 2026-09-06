package com.example.docviewer.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.docviewer.databinding.ActivityPdfViewerBinding
import com.example.docviewer.pdf.PdfEngine
import com.example.docviewer.pdf.PdfLoadResult
import com.example.docviewer.util.ShareHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PdfViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_TITLE = "extra_title"

        fun start(context: Context, uri: Uri, title: String) {
            val intent = Intent(context, PdfViewerActivity::class.java).apply {
                putExtra(EXTRA_URI, uri)
                putExtra(EXTRA_TITLE, title)
            }
            context.startActivity(intent)
        }
    }

    private lateinit var binding: ActivityPdfViewerBinding
    private var pdfEngine: PdfEngine? = null
    private var documentUri: Uri? = null
    private var documentTitle: String = ""

    private val hideHandler = Handler(Looper.getMainLooper())
    private val autoHideRunnable = Runnable { hideControls() }
    private var areControlsVisible = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPdfViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        documentUri = intent.getParcelableExtra(EXTRA_URI)
        documentTitle = intent.getStringExtra(EXTRA_TITLE) ?: "PDF Document"

        binding.tvDocTitle.text = documentTitle
        binding.btnBack.setOnClickListener { finish() }
        binding.btnErrorBack.setOnClickListener { finish() }

        binding.btnShareWhatsApp.setOnClickListener {
            documentUri?.let { uri ->
                ShareHelper.shareDocumentToWhatsApp(this, uri, "application/pdf", documentTitle)
            }
        }

        binding.btnPageJump.setOnClickListener {
            showPageJumpDialog()
        }

        binding.zoomContainer.onSingleTapListener = {
            toggleControls()
        }

        scheduleAutoHide()
        loadPdf()
    }

    private fun scheduleAutoHide() {
        hideHandler.removeCallbacks(autoHideRunnable)
        hideHandler.postDelayed(autoHideRunnable, 3500)
    }

    private fun toggleControls() {
        if (areControlsVisible) {
            hideControls()
        } else {
            showControls()
        }
    }

    private fun showControls() {
        if (!areControlsVisible) {
            areControlsVisible = true
            binding.topBar.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(250)
                .withStartAction { binding.topBar.visibility = View.VISIBLE }
                .start()

            binding.bottomCapsule.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(250)
                .withStartAction { binding.bottomCapsule.visibility = View.VISIBLE }
                .start()
        }
        scheduleAutoHide()
    }

    private fun hideControls() {
        if (areControlsVisible) {
            areControlsVisible = false
            hideHandler.removeCallbacks(autoHideRunnable)

            val topOffset = -binding.topBar.height.toFloat().coerceAtLeast(150f)
            val bottomOffset = binding.bottomCapsule.height.toFloat() + 60f

            binding.topBar.animate()
                .alpha(0f)
                .translationY(topOffset)
                .setDuration(250)
                .withEndAction { if (!areControlsVisible) binding.topBar.visibility = View.GONE }
                .start()

            binding.bottomCapsule.animate()
                .alpha(0f)
                .translationY(bottomOffset)
                .setDuration(250)
                .withEndAction { if (!areControlsVisible) binding.bottomCapsule.visibility = View.GONE }
                .start()
        }
    }

    private fun loadPdf() {
        val uri = documentUri ?: run {
            showError("Invalid document URI", "The selected file URI could not be accessed.")
            return
        }

        lifecycleScope.launch(Dispatchers.IO) {
            when (val result = PdfEngine.open(this@PdfViewerActivity, uri)) {
                is PdfLoadResult.Success -> {
                    pdfEngine = result.engine
                    withContext(Dispatchers.Main) {
                        setupPdfRecycler(result.engine)
                    }
                }
                is PdfLoadResult.PasswordProtected -> {
                    withContext(Dispatchers.Main) {
                        showError(
                            "Password-Protected PDF",
                            "This PDF is encrypted with a password. Password-protected documents are not supported in this version."
                        )
                    }
                }
                is PdfLoadResult.Error -> {
                    withContext(Dispatchers.Main) {
                        showError("Cannot Open PDF", result.message)
                    }
                }
            }
        }
    }

    private fun setupPdfRecycler(engine: PdfEngine) {
        val layoutManager = LinearLayoutManager(this, LinearLayoutManager.VERTICAL, false)
        binding.rvPdfPages.layoutManager = layoutManager

        val screenWidth = resources.displayMetrics.widthPixels
        val adapter = PdfPageAdapter(engine, lifecycleScope, screenWidth)
        binding.rvPdfPages.adapter = adapter
        binding.rvPdfPages.setItemViewCacheSize(2)

        updatePageIndicator(1, engine.pageCount)

        binding.rvPdfPages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                val firstVisible = layoutManager.findFirstVisibleItemPosition()
                if (firstVisible >= 0) {
                    updatePageIndicator(firstVisible + 1, engine.pageCount)
                }
                if (Math.abs(dy) > 12 && areControlsVisible) {
                    hideControls()
                }
            }
        })
    }

    private fun updatePageIndicator(current: Int, total: Int) {
        binding.tvPageIndicator.text = "$current / $total"
    }

    private fun showPageJumpDialog() {
        val engine = pdfEngine ?: return
        val totalPages = engine.pageCount
        if (totalPages <= 1) return

        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "1 - $totalPages"
        }

        AlertDialog.Builder(this)
            .setTitle("Jump to Page")
            .setMessage("Enter page number (1 to $totalPages):")
            .setView(input)
            .setPositiveButton("Jump") { _, _ ->
                val targetPage = input.text.toString().toIntOrNull()
                if (targetPage != null && targetPage in 1..totalPages) {
                    binding.rvPdfPages.scrollToPosition(targetPage - 1)
                    updatePageIndicator(targetPage, totalPages)
                } else {
                    Toast.makeText(this, "Please enter a valid page number", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showError(title: String, message: String) {
        binding.zoomContainer.visibility = View.GONE
        binding.bottomCapsule.visibility = View.GONE
        binding.errorContainer.visibility = View.VISIBLE
        binding.tvErrorTitle.text = title
        binding.tvErrorMessage.text = message
    }

    override fun onDestroy() {
        super.onDestroy()
        hideHandler.removeCallbacks(autoHideRunnable)
        binding.rvPdfPages.adapter = null
        pdfEngine?.close()
        pdfEngine = null
    }
}
