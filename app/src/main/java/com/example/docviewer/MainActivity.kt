package com.example.docviewer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.docviewer.data.DocumentRepository
import com.example.docviewer.databinding.ActivityMainBinding
import com.example.docviewer.model.DocType
import com.example.docviewer.model.DocumentItem
import com.example.docviewer.test.TestActivity
import com.example.docviewer.ui.DocumentAdapter
import com.example.docviewer.ui.OfficeViewerActivity
import com.example.docviewer.ui.PdfViewerActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: DocumentRepository
    private lateinit var adapter: DocumentAdapter

    private var currentFilter: DocType = DocType.ALL
    private var currentSearchQuery: String = ""
    private var searchDebounceJob: Job? = null

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val readGranted = permissions[Manifest.permission.READ_EXTERNAL_STORAGE] == true
        if (readGranted) {
            binding.permissionCard.visibility = View.GONE
            loadDocuments()
        } else {
            binding.permissionCard.visibility = View.VISIBLE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = DocumentRepository(this)

        setupRecyclerView()
        setupListeners()
        checkStoragePermission()
    }

    private fun setupRecyclerView() {
        adapter = DocumentAdapter { item ->
            openDocument(item)
        }
        binding.rvDocuments.layoutManager = LinearLayoutManager(this)
        binding.rvDocuments.adapter = adapter
        binding.rvDocuments.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: androidx.recyclerview.widget.RecyclerView, newState: Int) {
                if (newState != androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE) {
                    hideKeyboard()
                }
            }
        })
    }

    private fun setupListeners() {
        binding.swipeRefresh.setOnRefreshListener {
            loadDocuments()
        }

        binding.btnGrantPermission.setOnClickListener {
            checkStoragePermission()
        }

        binding.btnOpenTestHarness.setOnClickListener {
            startActivity(Intent(this, TestActivity::class.java))
        }

        // Chip selection listener
        binding.chipGroupFilters.setOnCheckedChangeListener { _, checkedId ->
            hideKeyboard()
            currentFilter = when (checkedId) {
                R.id.chipPdf -> DocType.PDF
                R.id.chipWord -> DocType.WORD
                R.id.chipExcel -> DocType.EXCEL
                else -> DocType.ALL
            }
            loadDocuments()
        }

        // Search text watcher
        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchDebounceJob?.cancel()
                searchDebounceJob = lifecycleScope.launch {
                    delay(250) // 250ms debounce
                    currentSearchQuery = s?.toString()?.trim() ?: ""
                    loadDocuments()
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun checkStoragePermission() {
        val hasRead = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED

        if (hasRead) {
            binding.permissionCard.visibility = View.GONE
            loadDocuments()
        } else {
            binding.permissionCard.visibility = View.VISIBLE
            requestPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }

    private fun loadDocuments() {
        binding.swipeRefresh.isRefreshing = true

        lifecycleScope.launch(Dispatchers.IO) {
            val documents = repository.queryDocuments(currentFilter, currentSearchQuery)

            withContext(Dispatchers.Main) {
                binding.swipeRefresh.isRefreshing = false
                adapter.submitList(documents.toList())

                if (documents.isEmpty()) {
                    binding.emptyStateLayout.visibility = View.VISIBLE
                    binding.rvDocuments.visibility = View.GONE
                } else {
                    binding.emptyStateLayout.visibility = View.GONE
                    binding.rvDocuments.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun openDocument(item: DocumentItem) {
        hideKeyboard()
        android.util.Log.i("MainActivity", "Opening document: title='${item.title}', type=${item.docType}, uri=${item.uri}")
        if (item.docType == DocType.PDF) {
            PdfViewerActivity.start(this, item.uri, item.title)
        } else {
            OfficeViewerActivity.start(this, item.uri, item.title, item.mimeType)
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(binding.etSearch.windowToken, 0)
        binding.etSearch.clearFocus()
    }

    override fun onResume() {
        super.onResume()
        // Refresh feed on returning if permission is already granted
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            loadDocuments()
        }
    }
}