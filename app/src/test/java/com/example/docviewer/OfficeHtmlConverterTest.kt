package com.example.docviewer

import com.example.docviewer.office.OfficeConvertResult
import com.example.docviewer.office.OfficeHtmlConverter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream

class OfficeHtmlConverterTest {

    private fun findTestFile(name: String): File? {
        val candidates = listOf(
            File(name),
            File("../$name"),
            File("app/src/main/assets/$name"),
            File("src/main/assets/$name"),
            File("assets/test-corpus/$name"),
            File("../assets/test-corpus/$name")
        )
        for (c in candidates) {
            if (c.exists()) return c
        }
        return null
    }

    @Test
    fun testConvertPblDocx() {
        val file = findTestFile("pbl.docx") ?: run {
            println("pbl.docx not found, skipping")
            return
        }

        val bytes = file.readBytes()
        val result = OfficeHtmlConverter.convertWord(bytes.inputStream(), "pbl.docx")
        assertTrue("Conversion should succeed", result is OfficeConvertResult.Success)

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
        assertTrue("Contains list item markup", html.contains("doc-list-item"))
        assertTrue("Contains list bullet or number", html.contains("doc-list-bullet"))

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
            println("HWPF numSections: ${range.numSections()}")
            if (range.numSections() > 0) {
                val sec0 = range.getSection(0)
                println("HWPF sec0: width=${sec0.pageWidth}, height=${sec0.pageHeight}, top=${sec0.marginTop}, right=${sec0.marginRight}, bottom=${sec0.marginBottom}, left=${sec0.marginLeft}")
            }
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

    @Test
    fun testPageDimensionsDefaultMargins() {
        val file = findTestFile("pbl.docx") ?: return
        FileInputStream(file).use { fis ->
            val result = OfficeHtmlConverter.convertWord(fis, "pbl.docx")
            assertTrue("Expected success", result is OfficeConvertResult.Success)
            val html = (result as OfficeConvertResult.Success).html

            // pbl.docx is standard A4: 11909 twips = 794px width, 16834 twips = 1122px height, 1440 twips = 96px margins
            assertTrue("HTML should contain A4 paper dimensions", html.contains("width: 794px"))
            assertTrue("HTML should contain standard 96px padding margins", html.contains("padding: 96px 96px 96px 96px"))
            assertTrue("HTML should contain matching viewport width", html.contains("content='width=828, user-scalable=yes'"))
            assertTrue("HTML should contain matching data-doc-width", html.contains("data-doc-width='828'"))
            println("Verified pbl.docx page dimensions: 794px x 1122px with 96px margins")
        }
    }

    @Test
    fun testPageDimensionsLandscapeAndMultiSection() {
        val file = findTestFile("docx-preview-github/docxjs/tests/render-test/page-layout/document.docx")
        assertNotNull("page-layout document.docx should be found", file)
        FileInputStream(file!!).use { fis ->
            val result = OfficeHtmlConverter.convertWord(fis, "page-layout.docx")
            assertTrue("Expected success", result is OfficeConvertResult.Success)
            val html = (result as OfficeConvertResult.Success).html

            // Verify both sections rendered
            val paperCount = Regex("""<div class='doc-paper'""").findAll(html).count()
            org.junit.Assert.assertEquals("Expected exactly 2 sections/pages", 2, paperCount)

            // Section 0 is Portrait A4: 11906 twips = 794px width, 16838 twips = 1123px height, 1134 twips = 76px margins
            assertTrue("Section 1 should be portrait (794px)", html.contains("width: 794px; min-width: 794px; min-height: 1123px; padding: 76px 76px 76px 76px;"))

            // Section 1 is Landscape A4: 16838 twips = 1123px width, 11906 twips = 794px height, 1134 twips = 76px margins
            assertTrue("Section 2 should be landscape (1123px)", html.contains("width: 1123px; min-width: 1123px; min-height: 794px; padding: 76px 76px 76px 76px;"))

            // Viewport must scale to widest section (1123 + 34 = 1157)
            assertTrue("Viewport should scale to landscape width 1157", html.contains("content='width=1157, user-scalable=yes'"))
            assertTrue("Body data-doc-width should be 1157", html.contains("data-doc-width='1157'"))
            println("Verified multi-section document with portrait (794px) and landscape (1123px) pages")
        }
    }

    @Test
    fun testContinuousSectionBreakDoesNotCreateNewPage() {
        val file = findTestFile("continuous_section_test.docx")
        assertNotNull("continuous_section_test.docx must be found", file)
        FileInputStream(file!!).use { fis ->
            val result = OfficeHtmlConverter.convertWord(fis, "continuous_section_test.docx")
            assertTrue("Expected success", result is OfficeConvertResult.Success)
            val html = (result as OfficeConvertResult.Success).html

            // Continuous break must NOT start a new page card
            val paperCount = Regex("""<div class='doc-paper'""").findAll(html).count()
            assertEquals("Continuous section break must stay on the same page card (expected 1 doc-paper)", 1, paperCount)

            // Both paragraphs should exist on the same page
            assertTrue(html.contains("Header Section Before Continuous Break"))
            assertTrue(html.contains("Body Paragraph After Continuous Break On Same Page"))
            println("Verified continuous section break does not create spurious page cards")
        }
    }

    @Test
    fun testPageDimensionsCustomMargins() {
        val file = findTestFile("phone_doc.docx") ?: return
        FileInputStream(file).use { fis ->
            val result = OfficeHtmlConverter.convertWord(fis, "phone_doc.docx")
            assertTrue("Expected success", result is OfficeConvertResult.Success)
            val html = (result as OfficeConvertResult.Success).html

            // phone_doc has 4 sections with custom narrow margins: top=1420 (95px), right=708 (47px), bottom=280 (19px), left=566 (38px)
            val paperCount = Regex("""<div class='doc-paper'""").findAll(html).count()
            val imgCount = Regex("""<img\s+""").findAll(html).count()
            println("phone_doc.docx section count: $paperCount, img count: $imgCount")
            assertEquals("phone_doc.docx should have exactly 16 deduplicated img tags", 16, imgCount)
            assertTrue("Expected at least 1 section", paperCount >= 1)
            assertTrue("HTML should contain custom margins (padding: 95px 47px 19px 38px)", html.contains("padding: 95px 47px 19px 38px"))
            println("Verified phone_doc.docx custom margins and 16 deduplicated images")
        }
    }

    @Test
    fun testPageDimensionsFallback() {
        val fallback = OfficeHtmlConverter.parseSectionProps(null)
        org.junit.Assert.assertEquals(816, fallback.widthPx)
        org.junit.Assert.assertEquals(1056, fallback.heightPx)
        org.junit.Assert.assertEquals(false, fallback.isLandscape)
        org.junit.Assert.assertEquals(96, fallback.marginTopPx)
        org.junit.Assert.assertEquals(96, fallback.marginRightPx)
        org.junit.Assert.assertEquals(96, fallback.marginBottomPx)
        org.junit.Assert.assertEquals(96, fallback.marginLeftPx)
        println("Verified fallback section properties: 816px x 1056px with 96px margins")
    }

    @Test
    fun testMultiLevelNumberingCss() {
        val file = findTestFile("nested_lists_3levels.docx")
        org.junit.Assert.assertNotNull("nested_lists_3levels.docx must exist in test corpus", file)
        FileInputStream(file!!).use { fis ->
            val result = OfficeHtmlConverter.convertWord(fis, "nested_lists_3levels.docx")
            assertTrue("Expected success", result is OfficeConvertResult.Success)
            val html = (result as OfficeConvertResult.Success).html

            // 1. Dynamic CSS counters in <style>
            assertTrue("Should contain DYNAMIC CSS COUNTERS comment", html.contains("DYNAMIC CSS COUNTERS FOR MULTI-LEVEL LISTS"))
            assertTrue("Should define counter-reset on body", html.contains("body.mode-page, body.mode-reading") && html.contains("counter-reset:"))

            // 2. Multi-level counter increments and formats for numId 1
            assertTrue("Should increment counter for Level 0", html.contains("counter-increment: cnt-1-0;"))
            assertTrue("Level 0 content should format as decimal counter", html.contains("counter(cnt-1-0, decimal)"))

            assertTrue("Should increment counter for Level 1", html.contains("counter-increment: cnt-1-1;"))
            assertTrue("Level 1 content should format as lower-alpha counter", html.contains("counter(cnt-1-1, lower-alpha)"))

            assertTrue("Should increment counter for Level 2", html.contains("counter-increment: cnt-1-2;"))
            assertTrue("Level 2 content should format as lower-roman counter", html.contains("counter(cnt-1-2, lower-roman)"))

            // 3. Child counter resets when parent level appears
            assertTrue("Level 0 must reset child counters cnt-1-1 and cnt-1-2",
                html.contains(".doc-num-1-0 {\n  counter-reset: cnt-1-1 0 cnt-1-2 0"))

            // 4. Bullet list for numId 2 (symbols: •, ◦, ▪)
            assertTrue("Level 0 bullet should use bullet symbol", html.contains(".doc-num-2-0 > .doc-list-bullet::before") && html.contains("content: \"•\";"))
            assertTrue("Level 1 bullet should use circle symbol", html.contains(".doc-num-2-1 > .doc-list-bullet::before") && html.contains("content: \"◦\";"))
            assertTrue("Level 2 bullet should use square symbol", html.contains(".doc-num-2-2 > .doc-list-bullet::before") && html.contains("content: \"▪\";"))

            // 5. Rendered DOM structure uses CSS counter classes and empty bullet spans
            assertTrue("Should render doc-num-1-0 item", html.contains("class='doc-list-item doc-num-1-0'"))
            assertTrue("Should render doc-num-1-1 item", html.contains("class='doc-list-item doc-num-1-1'"))
            assertTrue("Should render doc-num-1-2 item", html.contains("class='doc-list-item doc-num-1-2'"))
            assertTrue("Bullet span should be empty to receive ::before content", html.contains("<span class='doc-list-bullet'></span>"))

            println("Verified multi-level CSS counter generation and HTML rendering for 3-level document")
        }
    }

    @Test
    fun testPblListNumberingAndNumIdZero() {
        val file = findTestFile("pbl.docx") ?: return
        FileInputStream(file).use { fis ->
            val result = OfficeHtmlConverter.convertWord(fis, "pbl.docx")
            assertTrue("Expected success", result is OfficeConvertResult.Success)
            val html = (result as OfficeConvertResult.Success).html

            // Paragraph 0 "ASSIGNMENT" has numId="0", which must NOT be treated as a list item
            assertFalse("ASSIGNMENT must not have doc-num-0 class", html.contains("doc-num-0"))
            assertTrue("ASSIGNMENT must be rendered as heading or paragraph", html.contains("ASSIGNMENT"))

            // pbl.docx list items must have doc-num-1-0
            assertTrue("Should render numbered list items", html.contains("doc-num-1-0"))
            assertTrue("CSS should have counter-increment for cnt-1-0", html.contains("counter-increment: cnt-1-0"))
            println("Verified pbl.docx numId=0 exclusion and valid list items rendering")
        }
    }

    @Test
    fun testStyleHierarchyCascade() {
        val file = findTestFile("pbl.docx")
        org.junit.Assert.assertNotNull("pbl.docx must exist in test corpus", file)
        FileInputStream(file!!).use { fis ->
            val result = OfficeHtmlConverter.convertWord(fis, "pbl.docx")
            assertTrue("Expected success", result is OfficeConvertResult.Success)
            val html = (result as OfficeConvertResult.Success).html

            // 1. Style cascade CSS section present
            assertTrue("Should contain style hierarchy comment", html.contains("DOCUMENT DEFAULTS & STYLE HIERARCHY CASCADE"))

            // 2. Heading1 inherits from Normal, has Calisto MT, bold, 14pt, center
            assertTrue("Should contain .doc-style-Heading1 rule", html.contains(".doc-style-Heading1"))
            assertTrue("Heading1 should have Calisto MT font", html.contains("font-family: 'Calisto MT'"))
            assertTrue("Heading1 should have 14.0pt font-size", html.contains("font-size: 14.0pt;"))
            assertTrue("Heading1 should have bold font-weight", html.contains("font-weight: 700;"))
            assertTrue("Heading1 should have center text-align", html.contains("text-align: center;"))

            // 3. Heading2 has theme accent color and margin-top
            assertTrue("Should contain .doc-style-Heading2 rule", html.contains(".doc-style-Heading2"))
            assertTrue("Heading2 should have accent color", html.contains("color: #365F91;") || html.contains("color: #4F81BD;"))
            assertTrue("Heading2 should have margin-top", html.contains("margin-top: 2.0pt;"))

            // 4. HTML elements have style classes attached
            assertTrue("HTML should have element with doc-style-Heading1", html.contains("doc-style-Heading1"))
            assertTrue("HTML should have element with doc-style-Heading2", html.contains("doc-style-Heading2"))
            assertTrue("HTML should have element with doc-style-Normal", html.contains("doc-style-Normal"))

            println("Verified style hierarchy cascade extraction, inheritance, and CSS classes for pbl.docx")
        }
    }

    @Test
    fun testPageBreakDetectionAndPaginationOverhaul() {
        val file = findTestFile("OS_LAB_Report_Final.docx")
        assertNotNull("OS_LAB_Report_Final.docx must exist in test corpus", file)
        FileInputStream(file!!).use { fis ->
            val result = OfficeHtmlConverter.convertWord(fis, "OS_LAB_Report_Final.docx")
            assertTrue("Expected success", result is OfficeConvertResult.Success)
            val html = (result as OfficeConvertResult.Success).html

            // 1. Extract each .doc-paper card
            val paperCards = html.split("<div class='doc-paper'").drop(1)
            val paperCount = paperCards.size
            println("OS_LAB_Report_Final.docx paginated into $paperCount pages")
            assertTrue("Expected roughly ~20-22 pages (found $paperCount)", paperCount in 18..24)

            for (i in 0 until minOf(5, paperCount)) {
                val snippet = paperCards[i].replace(Regex("<[^>]+>"), " ").trim().take(80)
                println("Page $i: $snippet")
            }

            // 2. Cover page stops at May 18, 2026 (does not contain Acknowledgement)
            val page1 = paperCards[0]
            assertTrue("Page 1 must contain cover page title", page1.contains("BAHRIA UNIVERSITY"))
            assertTrue("Page 1 must stop at submission date", page1.contains("May 18, 202"))
            assertFalse("Page 1 must NOT bleed into Acknowledgement", page1.contains("Acknowledgement"))

            // 3. Acknowledgement is on its own page
            val page2 = paperCards[1]
            assertTrue("Page 2 must contain Acknowledgement", page2.contains("Acknowledgement"))
            assertFalse("Page 2 must NOT bleed into Abstract", page2.contains("Abstract"))

            // 4. Abstract is on its own page
            val page3 = paperCards[2]
            assertTrue("Page 3 must contain Abstract", page3.contains("Abstract"))

            println("Verified OS_LAB_Report_Final.docx pagination overhaul with proper boundaries for cover page, acknowledgement, and abstract")
        }
    }

    @Test
    fun testTableOfContentsAndSdtExtraction() {
        val file = findTestFile("OS_LAB_Report_Final.docx")
        assertNotNull(file)
        FileInputStream(file!!).use { fis ->
            val result = OfficeHtmlConverter.convertWord(fis, "OS_LAB_Report_Final.docx")
            assertTrue(result is OfficeConvertResult.Success)
            val html = (result as OfficeConvertResult.Success).html

            // Verify Table of Contents is extracted and rendered
            assertTrue("Should contain Table of Contents header", html.contains("Table of Contents"))
            assertTrue("Should contain doc-toc-line items", html.contains("doc-toc-line"))
            assertTrue("Should contain dot leaders for TOC entries", html.contains("doc-tab-leader"))
            assertTrue("Should contain Introduction in TOC", html.contains("1. Introduction"))
            assertTrue("Should contain Workflow in TOC", html.contains("6. Workflow"))
            assertTrue("Should contain CSL320 in TOC", html.contains("10. CSL320 Implemented Concepts"))

            // Verify TOC bookmark anchors exist
            assertTrue("Should have bookmark anchor in document", html.contains("id=\"_Toc") || html.contains("id='_Toc"))

            println("Verified Table of Contents and SDT extraction with dot leaders and bookmark anchors")
        }
    }

    @Test
    fun testAsciiDiagramMonospaceAndWhitespace() {
        val file = findTestFile("OS_LAB_Report_Final.docx")
        assertNotNull(file)
        FileInputStream(file!!).use { fis ->
            val result = OfficeHtmlConverter.convertWord(fis, "OS_LAB_Report_Final.docx")
            assertTrue(result is OfficeConvertResult.Success)
            val html = (result as OfficeConvertResult.Success).html

            // Verify ASCII diagram paragraphs use doc-diagram-line and monospace styling
            assertTrue("Should contain doc-diagram-line class", html.contains("doc-diagram-line"))
            assertTrue("CSS should specify monospace font for diagrams", html.contains("font-family: 'JetBrains Mono', 'Fira Code', 'Consolas', 'Courier New', Courier, monospace !important;"))
            assertTrue("CSS should specify white-space: pre !important for diagrams", html.contains("white-space: pre !important;"))

            // Verify runs specify monospace fallback
            assertTrue("Runs with Courier New should have monospace fallback", html.contains("font-family:'Courier New', 'Courier New', Courier, monospace !important;"))

            // Verify C code snippets are identified as doc-code-line
            assertTrue("Should contain doc-code-line for C code", html.contains("doc-code-line"))

            println("Verified ASCII diagram monospace font-family fallback and whitespace: pre preservation")
        }
    }

    @Test
    fun testPageBordersAndFootersWithPageNumbers() {
        val file = findTestFile("OS_LAB_Report_Final.docx")
        assertNotNull(file)
        FileInputStream(file!!).use { fis ->
            val result = OfficeHtmlConverter.convertWord(fis, "OS_LAB_Report_Final.docx")
            assertTrue(result is OfficeConvertResult.Success)
            val html = (result as OfficeConvertResult.Success).html

            // Verify page border outline
            assertTrue("Should specify double page border outline", html.contains("outline: 4px double #000000") || html.contains("outline: 3px double #000000"))

            // Verify per-page headers and footers exist
            assertTrue("Should contain doc-header", html.contains("doc-header"))
            assertTrue("Header should contain document title", html.contains("Memory Allocation Visualizer") && html.contains("CSL320"))
            assertTrue("Should contain doc-footer", html.contains("doc-footer"))

            // Verify dynamic page numbers across sheets
            val footerMatches = Regex("""<div class='doc-footer'>.*?</div>""").findAll(html).map { it.value }.toList()
            assertTrue("Should find footers across pages", footerMatches.size >= 10)
            assertTrue("First footer should be page 1", footerMatches[0].contains(">1<"))
            assertTrue("Second footer should be page 2", footerMatches[1].contains(">2<"))
            assertTrue("Third footer should be page 3", footerMatches[2].contains(">3<"))

            println("Verified page border outline, per-page headers, and dynamic footer page numbers")
        }
    }
}