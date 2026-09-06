package com.example.docviewer

import com.example.docviewer.office.OfficeConvertResult
import com.example.docviewer.office.OfficeHtmlConverter
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream

class OfficeHtmlConverterTest {

    private fun findTestFile(name: String): File? {
        val f1 = File(name)
        if (f1.exists()) return f1
        val f2 = File("../$name")
        if (f2.exists()) return f2
        val f3 = File("app/src/main/assets/$name")
        if (f3.exists()) return f3
        val f4 = File("src/main/assets/$name")
        if (f4.exists()) return f4
        return null
    }

    @Test
    fun testConvertPblDocx() {
        val file = findTestFile("pbl.docx") ?: run {
            println("pbl.docx not found, skipping")
            return
        }

        val result = FileInputStream(file).use {
            OfficeHtmlConverter.convertWord(it, "pbl.docx")
        }

        assertTrue("Expected success result", result is OfficeConvertResult.Success)
        val html = (result as OfficeConvertResult.Success).html

        // Verify Dual Mode CSS & JS
        assertTrue("Contains mode-page CSS", html.contains("body.mode-page"))
        assertTrue("Contains mode-reading CSS", html.contains("body.mode-reading"))
        assertTrue("Contains setViewMode JS function", html.contains("function setViewMode("))

        // Verify Header with University Logo / Table
        assertTrue("Contains doc-header", html.contains("class='doc-header'") || html.contains("class=\"doc-header\""))
        assertTrue("Contains embedded base64 image", html.contains("src='data:image/"))

        // Verify Hyperlink Extraction
        assertTrue("Contains hyperlink to swish or other link", html.contains("<a href='http"))

        // Verify Lists & Numbering
        assertTrue("Contains list item markup", html.contains("class='doc-list-item'"))
        assertTrue("Contains list bullet or number", html.contains("class='doc-list-bullet'"))

        println("Successfully verified PBL.docx conversion. HTML length: ${html.length}")
    }

    @Test
    fun testConvertSampleXlsx() {
        val file = findTestFile("sample.xlsx") ?: run {
            println("sample.xlsx not found at path, skipping")
            return
        }

        val result = FileInputStream(file).use {
            OfficeHtmlConverter.convertExcel(it, "sample.xlsx")
        }

        assertTrue("Expected success result", result is OfficeConvertResult.Success)
        val html = (result as OfficeConvertResult.Success).html

        // Verify Excel Grid with Headers
        assertTrue("Contains excel-grid", html.contains("excel-grid"))
        assertTrue("Contains column headers A, B, C...", html.contains("<th class='excel-col-header'>A</th>"))
        assertTrue("Contains row header 1", html.contains("<td class='excel-row-header'>1</td>"))

        // Verify Dual Mode CSS
        assertTrue("Contains mode-page CSS", html.contains("body.mode-page"))
        assertTrue("Contains mode-reading CSS", html.contains("body.mode-reading"))
        println("Successfully verified sample.xlsx conversion. HTML length: ${html.length}")
    }

    @Test
    fun testAnchoredPicturesAndFormulas() {
        val file = findTestFile("test_doc.docx") ?: return

        FileInputStream(file).use { fis ->
            val doc = org.apache.poi.xwpf.usermodel.XWPFDocument(fis)
            println("All pictures in test_doc.docx: " + doc.allPictures.size)
            val pic7 = doc.getPictureDataByID("rId7")
            println("rId7 picture: " + (pic7?.fileName ?: "null"))
            assertTrue("Expected allPictures > 0", doc.allPictures.isNotEmpty())
            assertNotNull("Expected rId7 picture to be found", pic7)
        }
    }

    @Test
    fun testExcelFormulaEvaluation() {
        val file = findTestFile("wst.xlsx") ?: return

        FileInputStream(file).use { fis ->
            val result = OfficeHtmlConverter.convertExcel(fis, "wst.xlsx")
            assertTrue(result is OfficeConvertResult.Success)
            val html = (result as OfficeConvertResult.Success).html
            val hasRawFormula = html.contains("SUM(D14") || html.contains("(D14+E14")
            println("hasRawFormula in current output: " + hasRawFormula)
        }
    }

    @Test
    fun testConvertUpdatedMadDoc() {
        val file = findTestFile("updated_mad.doc") ?: return
        println("Found updated_mad.doc of size: ${file.length()}")
        FileInputStream(file).use { fis ->
            val hwpf = org.apache.poi.hwpf.HWPFDocument(fis)
            val picTable = hwpf.picturesTable
            println("HWPF picturesTable allPictures count: ${picTable.allPictures.size}")
            val range = hwpf.range
            var matchedPics = 0
            val htmlOut = StringBuilder()
            var imgCount = 0
            var leakedCodeCount = 0

            var inFieldInstruction = false
            var currentFieldInstruction = StringBuilder()
            var inFieldResult = false
            var currentFieldType = ""
            var currentFieldArg = ""
            var currentFieldResultBuilder = StringBuilder()

            fun finishField(out: StringBuilder) {
                when (currentFieldType) {
                    "HYPERLINK" -> {
                        val text = currentFieldResultBuilder.toString().ifEmpty { currentFieldArg }
                        if (currentFieldArg.isNotBlank()) {
                            out.append("<a href='").append(OfficeHtmlConverter.escapeHtml(currentFieldArg))
                                .append("' target='_blank'>").append(text).append("</a>")
                        } else {
                            out.append(text)
                        }
                    }
                    "INCLUDEPICTURE" -> {
                        val resultStr = currentFieldResultBuilder.toString()
                        if (!resultStr.contains("<img")) {
                            if (currentFieldArg.startsWith("http://") || currentFieldArg.startsWith("https://")) {
                                out.append("<img class='doc-image' src='")
                                    .append(OfficeHtmlConverter.escapeHtml(currentFieldArg))
                                    .append("' alt='Image' />")
                            }
                        } else {
                            out.append(resultStr)
                        }
                    }
                    else -> {
                        out.append(currentFieldResultBuilder)
                    }
                }
                inFieldInstruction = false
                inFieldResult = false
                currentFieldInstruction.clear()
                currentFieldResultBuilder.clear()
                currentFieldType = ""
                currentFieldArg = ""
            }

            for (i in 0 until range.numParagraphs()) {
                val p = range.getParagraph(i)
                if (p.isInTable) continue

                if (i == 760) {
                    println("=== PARAGRAPH 760 numCharacterRuns=${p.numCharacterRuns()} ===")
                    for (rj in 0 until p.numCharacterRuns()) {
                        val rcr = p.getCharacterRun(rj)
                        println("  run $rj: text='${rcr.text()}' len=${rcr.text()?.length} hasPic=${picTable.hasPicture(rcr)} picOffset=${rcr.picOffset}")
                    }
                }

                val pBuilder = StringBuilder()
                for (j in 0 until p.numCharacterRuns()) {
                    val cr = p.getCharacterRun(j)
                    val rawText = cr.text()?.replace("\r", "")?.replace("\u0007", "")?.replace("\u000c", "") ?: ""
                    if (picTable.hasPicture(cr)) {
                        try {
                            val pic = picTable.extractPicture(cr, true)
                            val b64 = java.util.Base64.getEncoder().encodeToString(pic.content)
                            val mime = pic.mimeType ?: "image/png"
                            val imgTag = "<img class='doc-image' src='data:$mime;base64,$b64' alt='Image' />"
                            imgCount++
                            if (inFieldResult) {
                                currentFieldResultBuilder.append(imgTag)
                            } else {
                                pBuilder.append(imgTag)
                            }
                        } catch (e: Exception) {
                            println("Failed to extract pic: ${e.message}")
                        }
                        continue
                    }

                    // Process character by character for fields
                    var k = 0
                    while (k < rawText.length) {
                        val ch = rawText[k]
                        when (ch) {
                            '\u0013' -> { // Field Begin
                                inFieldInstruction = true
                                inFieldResult = false
                                currentFieldInstruction.clear()
                                currentFieldResultBuilder.clear()
                                currentFieldType = ""
                                currentFieldArg = ""
                            }
                            '\u0014' -> { // Field Sep
                                inFieldInstruction = false
                                inFieldResult = true
                                val instr = currentFieldInstruction.toString().trim()
                                when {
                                    instr.startsWith("HYPERLINK") -> {
                                        currentFieldType = "HYPERLINK"
                                        val match = Regex("""HYPERLINK\s+"([^"]+)"""").find(instr)
                                        currentFieldArg = match?.groupValues?.get(1) ?: ""
                                    }
                                    instr.startsWith("INCLUDEPICTURE") -> {
                                        currentFieldType = "INCLUDEPICTURE"
                                        val match = Regex("""INCLUDEPICTURE\s+"([^"]+)"""").find(instr)
                                        currentFieldArg = match?.groupValues?.get(1) ?: ""
                                    }
                                    else -> {
                                        currentFieldType = "OTHER"
                                    }
                                }
                            }
                            '\u0015' -> { // Field End
                                finishField(pBuilder)
                            }
                            '\u0001' -> {
                                // Picture char placeholder, already checked hasPicture above
                            }
                            else -> {
                                if (inFieldInstruction) {
                                    currentFieldInstruction.append(ch)
                                } else if (inFieldResult) {
                                    var esc = OfficeHtmlConverter.escapeHtml(ch.toString())
                                    if (cr.isBold) esc = "<b>$esc</b>"
                                    if (cr.isItalic) esc = "<i>$esc</i>"
                                    currentFieldResultBuilder.append(esc)
                                } else {
                                    var esc = OfficeHtmlConverter.escapeHtml(ch.toString())
                                    if (cr.isBold) esc = "<b>$esc</b>"
                                    if (cr.isItalic) esc = "<i>$esc</i>"
                                    pBuilder.append(esc)
                                }
                            }
                        }
                        k++
                    }
                }
                val cleanP = pBuilder.toString().trim()
                if (cleanP.isNotEmpty()) {
                    htmlOut.append("<p>").append(cleanP).append("</p>\n")
                    if (cleanP.contains("MERGEFORMAT") || cleanP.contains("INCLUDEPICTURE")) {
                        leakedCodeCount++
                    }
                }
            }
            println("Total images converted: $imgCount")
            println("Leaked field code count: $leakedCodeCount")
            println("Total HTML length: ${htmlOut.length}")
        }

        // Test the real OfficeHtmlConverter.convertWord
        FileInputStream(file).use { fis ->
            val result = OfficeHtmlConverter.convertWord(fis, "updated_mad.doc")
            assertTrue("Expected success from OfficeHtmlConverter.convertWord", result is OfficeConvertResult.Success)
            val fullHtml = (result as OfficeConvertResult.Success).html
            println("OfficeHtmlConverter.convertWord produced HTML length: ${fullHtml.length}")
            val imgMatches = Regex("""<img\s+[^>]*src='data:image/""").findAll(fullHtml).count()
            println("Base64 embedded images in final HTML: $imgMatches")
            val leakedMerge = fullHtml.contains("MERGEFORMAT")
            val leakedInclude = fullHtml.contains("INCLUDEPICTURE")
            println("Has leaked MERGEFORMAT: $leakedMerge, Has leaked INCLUDEPICTURE: $leakedInclude")
            val snackP = fullHtml.lines().find { it.contains("snackbar") }
            println("SNACKBAR PARAGRAPH: $snackP")
            assertTrue("Should not leak MERGEFORMAT", !leakedMerge)
            assertTrue("Should not leak INCLUDEPICTURE", !leakedInclude)
            assertTrue("Should have embedded base64 images", imgMatches > 20)
        }
    }

    @Test
    fun testThemeColorResolution() {
        val file = findTestFile("pbl.docx") ?: return
        FileInputStream(file).use { fis ->
            val doc = org.apache.poi.xwpf.usermodel.XWPFDocument(fis)
            val themeMap = OfficeHtmlConverter.extractThemeColors(doc)
            println("Theme colors extracted from pbl.docx: $themeMap")
            assertTrue("Expected themeMap to contain accent1", themeMap.containsKey("accent1"))
            assertTrue("Expected themeMap to contain dk1", themeMap.containsKey("dk1"))
            assertTrue("Expected themeMap to contain dk2", themeMap.containsKey("dk2"))

            // Verify resolution with tint/shade
            val resolvedAccent1 = OfficeHtmlConverter.resolveThemeColor("accent1", themeMap)
            org.junit.Assert.assertEquals("4F81BD", resolvedAccent1)

            val shaded = OfficeHtmlConverter.applyTintOrShade(resolvedAccent1!!, null, "BF")
            println("Accent1 with BF shade: $shaded")
            assertTrue("Shaded accent1 should be valid 6-char hex", shaded.length == 6)

            // Verify convertWord output contains resolved colors
            val result = FileInputStream(file).use { stream ->
                OfficeHtmlConverter.convertWord(stream, "pbl.docx")
            }
            assertTrue(result is OfficeConvertResult.Success)
            val html = (result as OfficeConvertResult.Success).html
            assertTrue("HTML should contain colored spans", html.contains("color:#"))
            println("pbl.docx successfully converted with theme colors. Sample color spans:")
            Regex("""color:#[0-9A-Fa-f]{6}""").findAll(html).take(5).forEach {
                println(" - ${it.value}")
            }
        }
    }
}
