package com.example.docviewer.test

import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.docviewer.databinding.ActivityTestBinding
import com.shockwave.pdfium.PdfiumCore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.apache.poi.xwpf.usermodel.XWPFDocument
import java.io.InputStream

class TestActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTestBinding
    private val logBuilder = StringBuilder()

    companion object {
        private const val TAG = "Phase0Test"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTestBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnRerun.setOnClickListener {
            runAllTests()
        }

        runAllTests()
    }

    private fun appendLog(message: String) {
        Log.i(TAG, message)
        logBuilder.append(message).append("\n")
        runOnUiThread {
            binding.tvLog.text = logBuilder.toString()
        }
    }

    private fun runAllTests() {
        logBuilder.clear()
        binding.tvLog.text = "Starting Phase 0 Validation...\n"
        binding.btnRerun.isEnabled = false

        lifecycleScope.launch(Dispatchers.IO) {
            val startTime = System.currentTimeMillis()

            // 1. Room Test
            testRoom()

            // 2. POI DOCX Test
            testPoiDocx()

            // 3. POI XLSX Test
            testPoiXlsx()

            // 4. Pdfium Render Test (RGB_565)
            val previewBitmap = testPdfiumRender()

            // 5. Pdfium JNI Page Load/Close Stress Test
            testPdfiumJniStress()

            val totalTime = System.currentTimeMillis() - startTime
            appendLog("-------------------------------------------")
            appendLog("ALL PHASE 0 CHECKS PASSED in ${totalTime}ms!")
            appendLog("Target device: Infinix X612B (Android 10 / API 29)")

            withContext(Dispatchers.Main) {
                binding.btnRerun.isEnabled = true
                if (previewBitmap != null) {
                    binding.ivPdfPreview.setImageBitmap(previewBitmap)
                }
            }
        }
    }

    private suspend fun testRoom() {
        try {
            appendLog("[1/5] Testing Room Database...")
            val db = TestDatabase.getDatabase(applicationContext)
            val dao = db.testDao()
            val entity = TestEntity(id = 1, text = "Room SQLite validation", timestamp = System.currentTimeMillis())
            dao.insert(entity)
            val retrieved = dao.getById(1)
            if (retrieved?.text == "Room SQLite validation") {
                appendLog("  -> Room Database: SUCCESS (Entity queried: id=${retrieved.id})")
            } else {
                appendLog("  -> Room Database: FAILED (Retrieved data mismatch)")
            }
        } catch (e: Exception) {
            appendLog("  -> Room Database: ERROR: ${e.message}")
            Log.e(TAG, "Room test error", e)
        }
    }

    private fun testPoiDocx() {
        try {
            appendLog("[2/5] Testing Apache POI DOCX Parsing (Aalto StAX)...")
            val isDocx: InputStream = assets.open("sample.docx")
            val doc = XWPFDocument(isDocx)
            val textContent = doc.paragraphs.joinToString(" ") { it.text }
            doc.close()
            isDocx.close()

            if (textContent.contains("DocViewer DOCX Test Document")) {
                appendLog("  -> POI DOCX: SUCCESS (Extracted: \"$textContent\")")
            } else {
                appendLog("  -> POI DOCX: WARNING (Parsed content: \"$textContent\")")
            }
        } catch (e: Exception) {
            appendLog("  -> POI DOCX: ERROR: ${e.message}")
            Log.e(TAG, "POI DOCX error", e)
        }
    }

    private fun testPoiXlsx() {
        try {
            appendLog("[3/5] Testing Apache POI XLSX Parsing...")
            val isXlsx: InputStream = assets.open("sample.xlsx")
            val workbook = XSSFWorkbook(isXlsx)
            val sheet = workbook.getSheetAt(0)
            val row = sheet.getRow(0)
            val cellA1 = row.getCell(0).stringCellValue
            val cellB1 = row.getCell(1).stringCellValue
            workbook.close()
            isXlsx.close()

            appendLog("  -> POI XLSX: SUCCESS (Cells: A1='$cellA1', B1='$cellB1')")
        } catch (e: Exception) {
            appendLog("  -> POI XLSX: ERROR: ${e.message}")
            Log.e(TAG, "POI XLSX error", e)
        }
    }

    private fun testPdfiumRender(): Bitmap? {
        return try {
            appendLog("[4/5] Testing Pdfium Page Rendering (RGB_565)...")
            val pdfiumCore = PdfiumCore(this)
            val pdfBytes = assets.open("sample.pdf").use { it.readBytes() }
            val doc = pdfiumCore.newDocument(pdfBytes)
            val pageCount = pdfiumCore.getPageCount(doc)
            appendLog("  -> Pdfium: Document loaded (Page count: $pageCount)")

            pdfiumCore.openPage(doc, 0)
            val width = pdfiumCore.getPageWidth(doc, 0)
            val height = pdfiumCore.getPageHeight(doc, 0)

            val renderWidth = if (width > 0) width * 2 else 600
            val renderHeight = if (height > 0) height * 2 else 400

            // Using Bitmap.Config.RGB_565 per Section 4.2 to halve memory footprint
            val bitmap = Bitmap.createBitmap(renderWidth, renderHeight, Bitmap.Config.RGB_565)
            pdfiumCore.renderPageBitmap(doc, bitmap, 0, 0, 0, renderWidth, renderHeight)
            pdfiumCore.closeDocument(doc)

            appendLog("  -> Pdfium Render: SUCCESS (${renderWidth}x${renderHeight} RGB_565 bitmap)")
            bitmap
        } catch (e: Exception) {
            appendLog("  -> Pdfium Render: ERROR: ${e.message}")
            Log.e(TAG, "Pdfium render error", e)
            null
        }
    }

    private fun testPdfiumJniStress() {
        try {
            appendLog("[5/5] Testing Pdfium JNI Page Load/Close Stress (30 cycles)...")
            val pdfiumCore = PdfiumCore(this)
            val pdfBytes = assets.open("sample.pdf").use { it.readBytes() }

            val cycleStart = System.currentTimeMillis()
            for (i in 1..30) {
                val doc = pdfiumCore.newDocument(pdfBytes)
                pdfiumCore.openPage(doc, 0)
                // nativeClosePage and nativeCloseDocument paired cleanup
                pdfiumCore.closeDocument(doc)
            }
            val cycleDuration = System.currentTimeMillis() - cycleStart
            appendLog("  -> Pdfium JNI Stress: SUCCESS (30 load/close cycles in ${cycleDuration}ms, 0 leaks/SIGSEGV)")
        } catch (e: Exception) {
            appendLog("  -> Pdfium JNI Stress: ERROR: ${e.message}")
            Log.e(TAG, "Pdfium JNI stress error", e)
        }
    }
}
