package com.example.docviewer.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.docviewer.R
import com.example.docviewer.databinding.ActivityOfficeViewerBinding
import com.example.docviewer.office.OfficeConvertResult
import com.example.docviewer.office.OfficeHtmlConverter
import com.example.docviewer.util.ShareHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.Locale

class OfficeViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_MIME = "extra_mime"
        private const val PREFS_NAME = "doc_viewer_prefs"
        private const val KEY_OFFICE_MODE = "office_view_mode"

        fun start(context: Context, uri: Uri, title: String, mimeType: String) {
            val intent = Intent(context, OfficeViewerActivity::class.java).apply {
                putExtra(EXTRA_URI, uri)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_MIME, mimeType)
            }
            context.startActivity(intent)
        }
    }

    private lateinit var binding: ActivityOfficeViewerBinding
    private var documentUri: Uri? = null
    private var documentTitle: String = ""
    private var documentMime: String = ""

    private var currentViewMode: String = "page" // "page" or "reading"

    private val hideHandler = Handler(Looper.getMainLooper())
    private val autoHideRunnable = Runnable { hideControls() }
    private var areControlsVisible = true

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOfficeViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        documentUri = intent.getParcelableExtra(EXTRA_URI)
        documentTitle = intent.getStringExtra(EXTRA_TITLE) ?: "Document"
        documentMime = intent.getStringExtra(EXTRA_MIME) ?: ""

        // Always open in Page mode (desktop view) by default as requested
        currentViewMode = "page"

        binding.tvDocTitle.text = documentTitle
        binding.btnBack.setOnClickListener { finish() }
        binding.btnErrorBack.setOnClickListener { finish() }

        binding.bottomCapsule.setOnClickListener {
            documentUri?.let { uri ->
                ShareHelper.shareDocumentToWhatsApp(this, uri, documentMime, documentTitle)
            }
        }

        updateModeToggleUI(currentViewMode)
        binding.btnToggleMode.setOnClickListener {
            scheduleAutoHide()
            val newMode = if (currentViewMode == "reading") "page" else "reading"
            setViewMode(newMode)
            val msg = if (newMode == "page") "Switched to Page View" else "Switched to Reading Mode"
            android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
        }

        setupWebView()
        scheduleAutoHide()
        loadDocument()
    }

    private fun setViewMode(mode: String) {
        currentViewMode = mode
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_OFFICE_MODE, mode)
            .apply()
        updateModeToggleUI(mode)
        binding.webView.evaluateJavascript("window.setViewMode('$mode');", null)
    }

    private fun updateModeToggleUI(mode: String) {
        if (mode == "page") {
            binding.ivModeIcon.setImageResource(R.drawable.ic_mode_page)
            binding.ivModeIcon.setColorFilter(Color.parseColor("#60A5FA"))
            binding.tvModeText.text = "Page"
            binding.tvModeText.setTextColor(Color.parseColor("#60A5FA"))
            binding.btnToggleMode.contentDescription = "Current mode: Page View. Tap to switch to Reading Mode."
        } else {
            binding.ivModeIcon.setImageResource(R.drawable.ic_mode_reading)
            binding.ivModeIcon.setColorFilter(Color.parseColor("#34D399"))
            binding.tvModeText.text = "Reading"
            binding.tvModeText.setTextColor(Color.parseColor("#34D399"))
            binding.btnToggleMode.contentDescription = "Current mode: Reading Mode. Tap to switch to Page View."
        }
    }

    private fun scheduleAutoHide() {
        hideHandler.removeCallbacks(autoHideRunnable)
        hideHandler.postDelayed(autoHideRunnable, 3500)
    }

    private fun toggleControls() {
        if (areControlsVisible) hideControls() else showControls()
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

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupWebView() {
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                toggleControls()
                return false
            }
        })

        binding.webView.apply {
            setBackgroundColor(Color.parseColor("#26282E"))
            settings.javaScriptEnabled = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.setSupportZoom(true)
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.defaultTextEncodingName = "UTF-8"
            settings.domStorageEnabled = true
            settings.blockNetworkImage = false
            settings.blockNetworkLoads = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val url = request?.url?.toString() ?: return false
                    if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("mailto:")) {
                        try {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            startActivity(intent)
                            return true
                        } catch (e: Exception) {
                            Log.w("OfficeViewerActivity", "Could not open hyperlink: $url", e)
                        }
                    }
                    return false
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    binding.webView.evaluateJavascript("window.setViewMode('$currentViewMode');", null)
                }
            }

            setOnTouchListener { _, event ->
                gestureDetector.onTouchEvent(event)
                if (event.action == MotionEvent.ACTION_DOWN) {
                    scheduleAutoHide()
                }
                false
            }
        }
    }

    private fun loadDocument() {
        val uri = documentUri ?: run {
            showError("Invalid URI", "Cannot load document because URI is missing.")
            return
        }

        binding.pbLoading.visibility = View.VISIBLE
        binding.webView.visibility = View.INVISIBLE

        lifecycleScope.launch(Dispatchers.IO) {
            var inputStream: InputStream? = null
            try {
                inputStream = if (uri.scheme == "file" || uri.scheme == null) {
                    val file = java.io.File(uri.path ?: "")
                    java.io.FileInputStream(file)
                } else {
                    try {
                        contentResolver.openInputStream(uri)
                    } catch (e: Exception) {
                        val path = uri.path
                        if (path != null && java.io.File(path).exists()) {
                            java.io.FileInputStream(java.io.File(path))
                        } else null
                    }
                }
                if (inputStream == null) {
                    withContext(Dispatchers.Main) {
                        showError("File Not Found", "Unable to open input stream for this document.")
                    }
                    return@launch
                }

                val lowerTitle = documentTitle.lowercase(Locale.ROOT)
                val lowerMime = documentMime.lowercase(Locale.ROOT)

                val result = when {
                    lowerTitle.endsWith(".docx") || lowerTitle.endsWith(".doc") ||
                            lowerMime.contains("word") -> {
                        OfficeHtmlConverter.convertWord(inputStream, documentTitle)
                    }
                    lowerTitle.endsWith(".xlsx") || lowerTitle.endsWith(".xls") ||
                            lowerMime.contains("excel") || lowerMime.contains("sheet") -> {
                        OfficeHtmlConverter.convertExcel(inputStream, documentTitle)
                    }
                    else -> {
                        OfficeHtmlConverter.convertTxt(inputStream, documentTitle)
                    }
                }

                withContext(Dispatchers.Main) {
                    binding.pbLoading.visibility = View.GONE
                    when (result) {
                        is OfficeConvertResult.Success -> {
                            binding.webView.visibility = View.VISIBLE
                            binding.webView.loadDataWithBaseURL("https://localhost/", result.html, "text/html", "UTF-8", null)
                        }
                        is OfficeConvertResult.Error -> {
                            showError("Conversion Error", result.message)
                        }
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    binding.pbLoading.visibility = View.GONE
                    showError("Error Opening File", e.message ?: "An unexpected error occurred while reading the file.")
                }
            } finally {
                try { inputStream?.close() } catch (_: Exception) {}
            }
        }
    }

    private fun showError(title: String, message: String) {
        binding.pbLoading.visibility = View.GONE
        binding.webView.visibility = View.GONE
        binding.bottomCapsule.visibility = View.GONE
        binding.errorContainer.visibility = View.VISIBLE
        binding.tvErrorTitle.text = title
        binding.tvErrorMessage.text = message
    }

    override fun onDestroy() {
        super.onDestroy()
        hideHandler.removeCallbacks(autoHideRunnable)
        binding.webView.stopLoading()
        binding.webView.clearHistory()
        binding.webView.clearCache(true)
        binding.webView.loadUrl("about:blank")
        binding.webView.destroy()
    }
}
