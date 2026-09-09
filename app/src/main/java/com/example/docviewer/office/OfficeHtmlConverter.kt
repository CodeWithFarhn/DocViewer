package com.example.docviewer.office

import android.util.Log
import org.apache.poi.hwpf.HWPFDocument
import org.apache.poi.hwpf.extractor.WordExtractor
import org.apache.poi.poifs.filesystem.FileMagic
import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.ss.usermodel.HorizontalAlignment
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.ss.usermodel.WorkbookFactory
import org.apache.poi.ss.util.CellRangeAddress
import org.apache.poi.xwpf.usermodel.BodyElementType
import org.apache.poi.xwpf.usermodel.IBodyElement
import org.apache.poi.xwpf.usermodel.ParagraphAlignment
import org.apache.poi.xwpf.usermodel.UnderlinePatterns
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.apache.poi.xwpf.usermodel.XWPFHyperlinkRun
import org.apache.poi.xwpf.usermodel.XWPFParagraph
import org.apache.poi.xwpf.usermodel.XWPFPictureData
import org.apache.poi.xwpf.usermodel.XWPFRun
import org.apache.poi.xwpf.usermodel.XWPFTable
import org.apache.poi.xwpf.usermodel.XWPFTableCell
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSectPr
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Locale

sealed class OfficeConvertResult {
    data class Success(val html: String) : OfficeConvertResult()
    data class Error(val message: String, val cause: Throwable? = null) : OfficeConvertResult()
}

data class DocPageBorder(
    val style: String = "double",
    val widthPx: Int = 3,
    val colorHex: String = "000000",
    val offsetPx: Int = 24
)

data class DocSectionProps(
    val widthPx: Int,
    val heightPx: Int,
    val isLandscape: Boolean,
    val marginTopPx: Int,
    val marginRightPx: Int,
    val marginBottomPx: Int,
    val marginLeftPx: Int,
    val sectionType: String = "nextPage",
    val pageBorder: DocPageBorder? = null
) {
    fun toPaperInlineStyle(): String {
        val borderCss = if (pageBorder != null) {
            "outline: ${pageBorder.widthPx}px ${pageBorder.style} #${pageBorder.colorHex}; outline-offset: -${pageBorder.offsetPx}px; "
        } else ""
        return "width: ${widthPx}px; min-width: ${widthPx}px; min-height: ${heightPx}px; padding: ${marginTopPx}px ${marginRightPx}px ${marginBottomPx}px ${marginLeftPx}px; $borderCss"
    }
}

data class DocNumLevel(
    val ilvl: Int,
    val format: String,
    val lvlText: String,
    val start: Int
)

data class DocNumDefinition(
    val numId: String,
    val abstractNumId: String,
    val levels: Map<Int, DocNumLevel>
)

object OfficeHtmlConverter {

    private const val TAG = "OfficeHtmlConverter"
    private val imageCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun isCodeLike(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase(Locale.ROOT)

        // 1. XML / HTML tags & attributes
        if (lower.startsWith("<?xml") || lower.startsWith("</") ||
            (lower.startsWith("<") && (lower.contains(">") || lower.contains(" ") || lower.contains("=") || lower.matches(Regex("""^<[a-zA-Z0-9_.]+$""")))) ||
            lower.startsWith("android:") || lower.startsWith("tools:") || lower.startsWith("app:") ||
            lower.startsWith("xmlns:") || lower.startsWith("style=") ||
            lower.contains("http://schemas.android.com") || lower.contains("https://schemas.android.com") ||
            lower.contains("/apk/res/android") ||
            trimmed == ">" || trimmed == "/>" || trimmed.endsWith("/>") ||
            (trimmed.startsWith("<") && trimmed.endsWith(">"))
        ) {
            return true
        }

        // 2. Programming keywords & structure (Java / Kotlin / XML / C++)
        if (lower.startsWith("public ") || lower.startsWith("private ") || lower.startsWith("protected ") ||
            lower.startsWith("import ") || lower.startsWith("package ") || lower.startsWith("@") ||
            lower.startsWith("class ") || lower.startsWith("fun ") || lower.startsWith("void ") ||
            lower.startsWith("val ") || lower.startsWith("var ") || lower.startsWith("int ") ||
            lower.startsWith("boolean ") || lower.startsWith("string ") ||
            lower.startsWith("super.") || lower.startsWith("return ") || lower.startsWith("override ") ||
            lower.startsWith("//") || lower.startsWith("/*") || lower.startsWith("* ") ||
            lower.startsWith("new ") || lower.startsWith("try ") || lower.startsWith("catch ") ||
            trimmed.endsWith(";") || trimmed.endsWith("{") || trimmed.endsWith("}") ||
            trimmed.endsWith(");") || trimmed.endsWith("()") ||
            trimmed == "{" || trimmed == "}" || trimmed == "});" ||
            lower.contains("findviewbyid(") || lower.contains("setcontentview(") ||
            lower.contains("toast.maketext(") || lower.contains("startactivity(") ||
            lower.contains("system.out.print") || lower.contains(".settext(") ||
            lower.contains(".setonclicklistener") || lower.contains(".show()") ||
            lower.contains("new intent(") || lower.contains("new view.onclicklistener") ||
            lower.contains("r.layout.") || lower.contains("r.id.") || lower.contains("r.string.") ||
            lower.contains("savedinstancestate") || lower.contains("bundle ")
        ) {
            return true
        }

        // 3. Lines with attribute="value"
        if (lower.contains("=\"") || lower.contains("='")) {
            return true
        }

        // 4. Box-drawing characters, UML ASCII art, and diagrams
        if (isDiagramLike(trimmed)) {
            return true
        }

        // 5. C / Systems programming constructs & Linux system calls
        if (lower.startsWith("#include") || lower.startsWith("#define") ||
            lower.contains("pid_t ") || lower.contains("sem_t ") ||
            lower.contains("pthread_") || lower.contains("shmget(") ||
            lower.contains("shmat(") || lower.contains("sem_open(") ||
            lower.contains("sem_wait(") || lower.contains("sem_post(") ||
            lower.contains("fork()") || lower.contains("waitpid(") ||
            lower.contains("select(") || lower.contains("fd_set ") ||
            lower.contains("log_event(") || lower.contains("/proc/") ||
            lower.contains("sigaction") || lower.contains("sigterm") ||
            lower.contains("sigchld")) {
            return true
        }

        // 6. Console / Terminal logs & CLI commands
        if (Regex("""^\[\d{2}:\d{2}:\d{2}\]\s+\[[A-Z]+\]""").containsMatchIn(trimmed) ||
            trimmed.startsWith("> add ") || trimmed.startsWith("$ ") || trimmed.startsWith("# ")) {
            return true
        }

        return false
    }

    fun isDiagramLike(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        return trimmed.any { it in "│─┌┐└┘├┤┬┴┼║═╔╗╚╝╠╣╦╩╬" } ||
               trimmed.contains("+--") || trimmed.contains("|--") ||
               trimmed.contains("-->") || trimmed.contains("<--") ||
               (trimmed.startsWith("|") && trimmed.endsWith("|")) ||
               (trimmed.startsWith("│") && trimmed.endsWith("│"))
    }

    fun resolveImageUrl(url: String): String {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return url
        imageCache[url]?.let { return it }
        try {
            val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 2500
            conn.readTimeout = 3000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android; Mobile; rv:100.0)")
            conn.instanceFollowRedirects = true
            if (conn.responseCode in 200..299) {
                val bytes = conn.inputStream.use { it.readBytes() }
                if (bytes.isNotEmpty()) {
                    val contentType = conn.contentType?.split(";")?.firstOrNull()?.trim() ?: "image/png"
                    val b64 = Base64.getEncoder().encodeToString(bytes)
                    val dataUri = "data:$contentType;base64,$b64"
                    imageCache[url] = dataUri
                    return dataUri
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not prefetch image: $url", e)
        }
        return url
    }

    private const val BASE_CSS = """
        <style>
            * {
                box-sizing: border-box;
            }
            body {
                font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, 'Helvetica Neue', Arial, sans-serif;
                margin: 0;
                padding: 0;
                line-height: 1.6;
                color: #1F2937;
                word-wrap: break-word;
                -webkit-font-smoothing: antialiased;
                transition: background-color 0.2s ease;
            }

            /* === MODE 1: DESKTOP / PAGE VIEW === */
            body.mode-page {
                background-color: #26282E;
                padding: 24px 17px 80px 17px;
                width: max-content;
                min-width: 100%;
                margin: 0 auto;
                box-sizing: border-box;
                font-size: 13.5px;
                line-height: 1.5;
                color: #1F2937;
            }
            body.mode-page .doc-paper {
                background-color: #FFFFFF;
                border-radius: 4px;
                padding: 56px 48px;
                width: 816px;
                min-width: 816px;
                box-sizing: border-box;
                min-height: 1056px;
                margin: 0 auto 32px auto;
                box-shadow: 0 4px 28px rgba(0, 0, 0, 0.5);
                display: flex;
                flex-direction: column;
                justify-content: space-between;
            }
            body.mode-page .doc-page-content {
                flex: 1 0 auto;
                width: 100%;
            }
            body.mode-page .table-container {
                width: 100%;
                overflow-x: auto;
                margin: 16px 0;
            }
            body.mode-page h1 { font-size: 22px; }
            body.mode-page h2 { font-size: 18px; }
            body.mode-page h3 { font-size: 16px; }
            body.mode-page p { font-size: 13.5px; line-height: 1.5; margin: 0 0 8px 0; }
            body.mode-page p.doc-diagram-line,
            body.mode-reading p.doc-diagram-line {
                font-family: 'JetBrains Mono', 'Fira Code', 'Consolas', 'Courier New', Courier, monospace !important;
                font-size: 11px !important;
                line-height: 1.18 !important;
                margin: 0 !important;
                padding: 0 !important;
                white-space: pre !important;
                overflow-x: auto !important;
                color: #0F172A !important;
                letter-spacing: 0px !important;
                background: transparent !important;
                border: none !important;
                box-shadow: none !important;
            }
            body.mode-page p.doc-code-line {
                font-family: 'JetBrains Mono', 'Fira Code', 'Consolas', 'Courier New', Courier, monospace !important;
                font-size: 12px !important;
                line-height: 1.4 !important;
                margin: 0 !important;
                padding: 2px 10px !important;
                background: #F1F5F9 !important;
                border-left: 4px solid #3B82F6 !important;
                color: #0F172A !important;
                white-space: pre-wrap !important;
                word-break: break-word !important;
            }

            /* === MODE 2: READING / MOBILE VIEW (True reflow & natural mobile typography) === */
            body.mode-reading {
                background-color: #FFFFFF;
                padding: 20px 16px 80px 16px;
                width: 100% !important;
                max-width: 100% !important;
                min-width: 0 !important;
                margin: 0 !important;
                font-size: 16.5px;
                line-height: 1.65;
                color: #1E293B;
            }
            body.mode-reading .doc-paper {
                background-color: transparent !important;
                border-radius: 0 !important;
                padding: 0 !important;
                max-width: 100% !important;
                width: 100% !important;
                min-width: 0 !important;
                min-height: auto !important;
                margin: 0 !important;
                box-shadow: none !important;
            }
            body.mode-reading .table-container {
                width: 100%;
                overflow-x: auto;
                -webkit-overflow-scrolling: touch;
                margin: 14px 0;
            }
            body.mode-reading h1 { font-size: 24px; border-bottom: 2px solid #E2E8F0; padding-bottom: 8px; margin-top: 20px; margin-bottom: 12px; }
            body.mode-reading h2 { font-size: 20px; margin-top: 18px; margin-bottom: 10px; }
            body.mode-reading h3 { font-size: 17px; margin-top: 14px; margin-bottom: 8px; }
            body.mode-reading p { font-size: 16.5px; line-height: 1.65; margin: 0 0 12px 0; color: #1E293B; }
            body.mode-reading li, body.mode-reading .doc-list-item { font-size: 16px; line-height: 1.6; margin-bottom: 8px; }
            body.mode-reading th, body.mode-reading td { font-size: 14px; padding: 8px 10px; }
            body.mode-reading .doc-image { max-width: 100%; height: auto; margin: 16px auto; }
            body.mode-reading p.doc-code-line {
                font-family: 'JetBrains Mono', 'Fira Code', 'Consolas', 'Courier New', Courier, monospace !important;
                font-size: 13.5px !important;
                line-height: 1.45 !important;
                margin: 0 !important;
                padding: 3px 12px !important;
                background: #F1F5F9 !important;
                border-left: 4px solid #3B82F6 !important;
                color: #0F172A !important;
                white-space: pre-wrap !important;
                word-break: break-word !important;
            }

            /* Seamless Code Container Styling */
            p.doc-code-line:first-of-type,
            p:not(.doc-code-line) + p.doc-code-line {
                margin-top: 10px !important;
                padding-top: 6px !important;
                border-top-left-radius: 4px;
                border-top-right-radius: 4px;
            }
            p.doc-code-line {
                border-radius: 0;
            }
            p.doc-code-line + p:not(.doc-code-line) {
                margin-top: 10px !important;
            }

            /* === EXCEL OVERRIDES (NO BLACK GAP) === */
            body.mode-page.excel-body {
                background-color: #E2E4E8 !important;
                padding: 16px !important;
                width: max-content !important;
                min-width: 850px !important;
                margin: 0 !important;
            }
            body.mode-page.excel-body .doc-paper {
                background-color: #FFFFFF !important;
                border-radius: 4px !important;
                box-shadow: 0 4px 20px rgba(0, 0, 0, 0.25) !important;
                margin: 0 !important;
                padding: 12px !important;
                width: max-content !important;
                min-width: 816px !important;
                min-height: auto !important;
            }
            body.mode-reading.excel-body {
                background-color: #F8FAFC !important;
                padding: 0 !important;
                min-width: 0 !important;
                width: 100% !important;
                max-width: 100% !important;
            }
            body.mode-reading.excel-body .doc-paper {
                background-color: #FFFFFF !important;
                box-shadow: none !important;
                margin: 0 !important;
                padding: 0 !important;
                width: 100% !important;
                max-width: 100% !important;
                min-height: auto !important;
                border-radius: 0 !important;
            }
            body.excel-body .sheet-tabs {
                padding: 8px 12px !important;
                background: #FFFFFF !important;
                margin-bottom: 0 !important;
                border-bottom: 1px solid #E5E7EB !important;
            }
            body.excel-body .table-container {
                margin: 0 !important;
                padding: 4px !important;
            }

            /* Typography Defaults */
            h1, h2, h3, h4, h5, h6 {
                color: #111827;
                font-weight: 700;
                line-height: 1.3;
                margin-top: 20px;
                margin-bottom: 10px;
            }
            h1 { border-bottom: 1px solid #E5E7EB; padding-bottom: 8px; }
            hr {
                border: none;
                border-top: 1px solid #E5E7EB;
                margin: 18px 0;
            }
            .align-center { text-align: center; }
            .align-right { text-align: right; }
            .align-left { text-align: left; }
            .align-both { text-align: justify; }

            /* Hyperlinks */
            a {
                color: #2563EB;
                text-decoration: underline;
                word-break: break-word;
            }
            a:hover, a:active {
                color: #1D4ED8;
            }

            /* Lists */
            .doc-list-item {
                display: flex;
                align-items: flex-start;
                margin-bottom: 6px;
            }
            .doc-list-bullet {
                flex-shrink: 0;
                min-width: 28px;
                font-weight: 600;
                color: #374151;
                user-select: none;
                display: inline-block;
                text-align: left;
            }
            .doc-list-content {
                flex-grow: 1;
            }

            /* Table of Contents & Leader Tabs */
            .doc-toc-line {
                display: flex !important;
                align-items: baseline !important;
                justify-content: space-between !important;
                width: 100% !important;
                margin: 3px 0 !important;
                font-size: 13.5px !important;
                line-height: 1.4 !important;
            }
            .doc-tab-leader {
                flex-grow: 1;
                border-bottom: 1px dotted #94A3B8;
                margin: 0 8px;
                min-width: 16px;
                height: 1px;
                align-self: flex-end;
                margin-bottom: 4px;
            }

            /* Header & Footer */
            .doc-header {
                border-bottom: 1px solid #E5E7EB;
                padding-bottom: 8px;
                margin-bottom: 20px;
                color: #64748B;
                font-size: 11.5px;
                width: 100%;
            }
            .doc-footer {
                border-top: 1px solid #E5E7EB;
                padding-top: 14px;
                margin-top: auto;
                color: #64748B;
                font-size: 11.5px;
                width: 100%;
            }
            body.mode-reading .doc-header,
            body.mode-reading .doc-footer {
                display: none !important;
            }

            /* Tables */
            table {
                border-collapse: collapse;
                width: 100%;
                background-color: #FFFFFF;
                border: 1px solid #D1D5DB;
            }
            th, td {
                border: 1px solid #D1D5DB;
                padding: 8px 12px;
                text-align: left;
                font-size: 13.5px;
                color: #1F2937;
                vertical-align: top;
            }
            th {
                background-color: #F3F4F6;
                color: #111827;
                font-weight: 600;
            }

            /* Embedded Images */
            .doc-image {
                max-width: 100%;
                height: auto;
                display: block;
                margin: 12px auto;
                border-radius: 2px;
            }
            td .doc-image, th .doc-image {
                max-width: 100%;
                margin: 4px auto;
            }

            /* Excel Grid */
            .excel-grid {
                border-collapse: collapse;
                empty-cells: show;
                font-family: 'Segoe UI', Calibri, Arial, sans-serif;
                font-size: 13px;
                min-width: 100%;
            }
            .excel-header-corner, .excel-col-header, .excel-row-header {
                background: #F3F4F6;
                color: #6B7280;
                font-weight: 600;
                text-align: center;
                border: 1px solid #D1D5DB;
                user-select: none;
            }
            .excel-row-header {
                width: 44px;
                min-width: 44px;
                padding: 4px 6px;
                font-size: 11.5px;
            }
            .excel-col-header {
                padding: 6px 12px;
                min-width: 64px;
                font-size: 12px;
            }
            .excel-cell {
                border: 1px solid #E5E7EB;
                padding: 5px 8px;
                white-space: nowrap;
            }
            body.mode-reading .excel-col-header,
            body.mode-reading .excel-row-header,
            body.mode-reading .excel-header-corner {
                font-size: 11px;
                padding: 3px 5px;
            }
            body.mode-reading .excel-cell {
                white-space: normal;
            }

            /* Excel Sheet Tabs */
            .sheet-tabs {
                display: flex;
                overflow-x: auto;
                gap: 8px;
                padding: 6px 0 16px 0;
                border-bottom: 1px solid #E5E7EB;
                margin-bottom: 16px;
            }
            .sheet-tab-btn {
                background: #F3F4F6;
                color: #4B5563;
                border: 1px solid #D1D5DB;
                padding: 7px 16px;
                border-radius: 20px;
                font-size: 13px;
                font-weight: 500;
                cursor: pointer;
                white-space: nowrap;
            }
            .sheet-tab-btn.active {
                background: #16A34A;
                color: #FFFFFF;
                border-color: #15803D;
                font-weight: 600;
            }
            .sheet-view {
                display: none;
            }
            .sheet-view.active {
                display: block;
            }

            /* Plain Text Mode */
            pre {
                white-space: pre-wrap;
                font-family: 'JetBrains Mono', 'Fira Code', 'Courier New', Courier, monospace;
                font-size: 13.5px;
                line-height: 1.55;
                color: #111827;
                margin: 0;
            }
        </style>
        <script>
            function setViewMode(mode) {
                var isExcel = document.body.className.indexOf('excel-body') !== -1;
                document.body.className = 'mode-' + mode + (isExcel ? ' excel-body' : '');
                var vp = document.getElementById('doc-viewport');
                var targetWidth = document.body.getAttribute('data-doc-width') || '850';
                if (vp) {
                    if (mode === 'page' || isExcel) {
                        vp.setAttribute('content', 'width=' + targetWidth + ', user-scalable=yes');
                    } else {
                        vp.setAttribute('content', 'width=device-width, initial-scale=1.0, user-scalable=yes');
                    }
                }
            }
            function selectSheet(index) {
                var tabs = document.querySelectorAll('.sheet-tab-btn');
                var views = document.querySelectorAll('.sheet-view');
                for (var i = 0; i < tabs.length; i++) {
                    tabs[i].classList.remove('active');
                    views[i].classList.remove('active');
                }
                if (tabs[index]) tabs[index].classList.add('active');
                if (views[index]) views[index].classList.add('active');
            }
        </script>
    """

    fun escapeHtml(text: String?): String {
        if (text == null) return ""
        val out = java.lang.StringBuilder(text.length)
        for (c in text) {
            when (c) {
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '&' -> out.append("&amp;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&#39;")
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    /**
     * Converts Word (.docx or .doc) to styled HTML.
     */
    fun convertWord(inputStream: InputStream, title: String): OfficeConvertResult {
        val bufferedStream = FileMagic.prepareToCheckMagic(inputStream)
        val magic = try {
            FileMagic.valueOf(bufferedStream)
        } catch (_: Exception) {
            FileMagic.UNKNOWN
        }

        return if (magic == FileMagic.OLE2 || title.lowercase(Locale.ROOT).endsWith(".doc")) {
            convertDoc(bufferedStream, title)
        } else {
            convertDocx(bufferedStream, title)
        }
    }

    /**
     * Extracts theme color palette from word/theme/theme1.xml in an XWPFDocument.
     */
    fun extractThemeColors(document: XWPFDocument): Map<String, String> {
        val themeMap = mutableMapOf<String, String>()
        try {
            val rels = document.packagePart.getRelationshipsByType("http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme")
            for (rel in rels) {
                val part = document.packagePart.getRelatedPart(rel)
                part.inputStream.use { stream ->
                    val text = stream.bufferedReader(Charsets.UTF_8).readText()
                    val schemeMatch = Regex("""<a:clrScheme[^>]*>([\s\S]*?)</a:clrScheme>""").find(text)
                    if (schemeMatch != null) {
                        val block = schemeMatch.groupValues[1]
                        val colorMatches = Regex("""<a:([a-zA-Z0-9_]+)>[\s\S]*?<a:[a-zA-Z0-9_]+[^>]*?(?:val="([^"]+)"|lastClr="([^"]+)")""").findAll(block)
                        for (m in colorMatches) {
                            val tag = m.groupValues[1].lowercase(Locale.ROOT)
                            val rawVal = m.groupValues[2].ifEmpty { m.groupValues[3] }
                            val hex = when (rawVal) {
                                "windowText" -> "000000"
                                "window" -> "FFFFFF"
                                else -> rawVal
                            }
                            if (hex.isNotBlank()) {
                                themeMap[tag] = hex.uppercase(Locale.ROOT)
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error extracting theme colors from relationships", e)
        }


        // Standard Office defaults fallback
        themeMap.putIfAbsent("dk1", "000000")
        themeMap.putIfAbsent("lt1", "FFFFFF")
        themeMap.putIfAbsent("dk2", "1F497D")
        themeMap.putIfAbsent("lt2", "EEECE1")
        themeMap.putIfAbsent("accent1", "4F81BD")
        themeMap.putIfAbsent("accent2", "C0504D")
        themeMap.putIfAbsent("accent3", "9BBB59")
        themeMap.putIfAbsent("accent4", "8064A2")
        themeMap.putIfAbsent("accent5", "4BACC6")
        themeMap.putIfAbsent("accent6", "F79646")
        themeMap.putIfAbsent("hlink", "0000FF")
        themeMap.putIfAbsent("folhlink", "800080")

        return themeMap
    }

    fun resolveThemeColor(themeColorName: String?, themeMap: Map<String, String>): String? {
        if (themeColorName.isNullOrBlank()) return null
        val lower = themeColorName.lowercase(Locale.ROOT).trim()
        val mappedKey = when (lower) {
            "text1", "dark1", "dk1" -> "dk1"
            "background1", "light1", "lt1" -> "lt1"
            "text2", "dark2", "dk2" -> "dk2"
            "background2", "light2", "lt2" -> "lt2"
            "hyperlink", "hlink" -> "hlink"
            "followedhyperlink", "folhlink" -> "folhlink"
            else -> lower
        }
        return themeMap[mappedKey]
    }

    fun applyTintOrShade(baseHex: String, tintStr: String?, shadeStr: String?): String {
        val cleanHex = baseHex.trim().removePrefix("#")
        if (cleanHex.length != 6) return cleanHex
        val r = cleanHex.substring(0, 2).toIntOrNull(16) ?: return cleanHex
        val g = cleanHex.substring(2, 4).toIntOrNull(16) ?: return cleanHex
        val b = cleanHex.substring(4, 6).toIntOrNull(16) ?: return cleanHex

        var newR = r
        var newG = g
        var newB = b

        if (!tintStr.isNullOrBlank()) {
            val tintVal = tintStr.toIntOrNull(16) ?: 255
            val factor = tintVal / 255.0
            newR = (r * factor + 255 * (1.0 - factor)).toInt().coerceIn(0, 255)
            newG = (g * factor + 255 * (1.0 - factor)).toInt().coerceIn(0, 255)
            newB = (b * factor + 255 * (1.0 - factor)).toInt().coerceIn(0, 255)
        } else if (!shadeStr.isNullOrBlank()) {
            val shadeVal = shadeStr.toIntOrNull(16) ?: 255
            val factor = shadeVal / 255.0
            newR = (r * factor).toInt().coerceIn(0, 255)
            newG = (g * factor).toInt().coerceIn(0, 255)
            newB = (b * factor).toInt().coerceIn(0, 255)
        }

        return String.format("%02X%02X%02X", newR, newG, newB)
    }

    fun getEffectiveRunColor(
        run: XWPFRun,
        parentParagraphStyle: String?,
        document: XWPFDocument,
        themeMap: Map<String, String>
    ): String? {
        // 1. Direct color attribute on run
        val directColor = run.color
        if (!directColor.isNullOrBlank() && directColor != "auto" && directColor.length == 6) {
            return directColor
        }

        // 2. Check run XML rPr for themeColor / themeTint / themeShade / val
        try {
            val rPrXml = run.ctr?.rPr?.xmlText() ?: ""
            if (rPrXml.isNotEmpty()) {
                val colorMatch = Regex("""<w:color\s+[^>]*/>""").find(rPrXml)
                if (colorMatch != null) {
                    val tag = colorMatch.value
                    val valMatch = Regex("""w:val=["']([^"']+)["']""").find(tag)
                    val directVal = valMatch?.groupValues?.get(1)
                    if (!directVal.isNullOrBlank() && directVal != "auto" && directVal.length == 6) {
                        return directVal
                    }

                    val themeMatch = Regex("""w:themeColor=["']([^"']+)["']""").find(tag)
                    val themeColorAttr = themeMatch?.groupValues?.get(1)
                    if (!themeColorAttr.isNullOrBlank()) {
                        val baseHex = resolveThemeColor(themeColorAttr, themeMap)
                        if (!baseHex.isNullOrBlank()) {
                            val tintMatch = Regex("""w:themeTint=["']([^"']+)["']""").find(tag)
                            val shadeMatch = Regex("""w:themeShade=["']([^"']+)["']""").find(tag)
                            return applyTintOrShade(baseHex, tintMatch?.groupValues?.get(1), shadeMatch?.groupValues?.get(1))
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        // 3. Fallback to style-defined color
        if (!parentParagraphStyle.isNullOrBlank()) {
            try {
                val styles = document.styles
                val style = styles?.getStyle(parentParagraphStyle)
                val styleXml = style?.ctStyle?.xmlText() ?: ""
                if (styleXml.isNotEmpty()) {
                    val colorMatch = Regex("""<w:color\s+[^>]*/>""").find(styleXml)
                    if (colorMatch != null) {
                        val tag = colorMatch.value
                        val valMatch = Regex("""w:val=["']([^"']+)["']""").find(tag)
                        val valStr = valMatch?.groupValues?.get(1)
                        if (!valStr.isNullOrBlank() && valStr != "auto" && valStr.length == 6) {
                            return valStr
                        }

                        val themeMatch = Regex("""w:themeColor=["']([^"']+)["']""").find(tag)
                        val themeColorAttr = themeMatch?.groupValues?.get(1)
                        if (!themeColorAttr.isNullOrBlank()) {
                            val baseHex = resolveThemeColor(themeColorAttr, themeMap)
                            if (!baseHex.isNullOrBlank()) {
                                val tintMatch = Regex("""w:themeTint=["']([^"']+)["']""").find(tag)
                                val shadeMatch = Regex("""w:themeShade=["']([^"']+)["']""").find(tag)
                                return applyTintOrShade(baseHex, tintMatch?.groupValues?.get(1), shadeMatch?.groupValues?.get(1))
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        return null
    }

    val DEFAULT_SECTION_PROPS = DocSectionProps(
        widthPx = 816,
        heightPx = 1056,
        isLandscape = false,
        marginTopPx = 96,
        marginRightPx = 96,
        marginBottomPx = 96,
        marginLeftPx = 96
    )

    fun parseSectionProps(sectPr: CTSectPr?): DocSectionProps {
        if (sectPr == null) return DEFAULT_SECTION_PROPS
        return try {
            val pgSz = sectPr.pgSz
            val pgMar = sectPr.pgMar

            var rawW: Long? = null
            var rawH: Long? = null
            var orientStr: String? = null

            if (pgSz != null) {
                rawW = (pgSz.w as? Number)?.toLong()
                    ?: (pgSz.w as? java.math.BigInteger)?.toLong()
                    ?: pgSz.w?.toString()?.toLongOrNull()
                rawH = (pgSz.h as? Number)?.toLong()
                    ?: (pgSz.h as? java.math.BigInteger)?.toLong()
                    ?: pgSz.h?.toString()?.toLongOrNull()
                orientStr = pgSz.orient?.toString()
            }

            // Fallback to XML regex if pgSz was null or empty
            val xmlText = try { sectPr.xmlText() } catch (_: Exception) { "" }
            if (rawW == null || rawH == null) {
                if (xmlText.isNotEmpty()) {
                    val szTag = Regex("""<w:pgSz\s+[^>]*/>""").find(xmlText)?.value
                    if (szTag != null) {
                        if (rawW == null) {
                            rawW = Regex("""w:w=["'](\d+)["']""").find(szTag)?.groupValues?.get(1)?.toLongOrNull()
                        }
                        if (rawH == null) {
                            rawH = Regex("""w:h=["'](\d+)["']""").find(szTag)?.groupValues?.get(1)?.toLongOrNull()
                        }
                        if (orientStr == null) {
                            orientStr = Regex("""w:orient=["']([^"']+)["']""").find(szTag)?.groupValues?.get(1)
                        }
                    }
                }
            }

            var wTwips = rawW ?: 12240L
            var hTwips = rawH ?: 15840L
            val isLandscape = orientStr?.equals("landscape", ignoreCase = true) == true || wTwips > hTwips

            if (orientStr?.equals("landscape", ignoreCase = true) == true && wTwips < hTwips) {
                val tmp = wTwips
                wTwips = hTwips
                hTwips = tmp
            }

            val widthPx = if (wTwips > 0) Math.round(wTwips / 15.0).toInt() else DEFAULT_SECTION_PROPS.widthPx
            val heightPx = if (hTwips > 0) Math.round(hTwips / 15.0).toInt() else DEFAULT_SECTION_PROPS.heightPx

            fun extractTwip(value: Any?, tagRegex: String, xml: String, defaultTwips: Long): Int {
                val direct = (value as? Number)?.toLong()
                    ?: (value as? java.math.BigInteger)?.toLong()
                    ?: value?.toString()?.toLongOrNull()
                if (direct != null && direct >= 0) {
                    return Math.round(direct / 15.0).toInt()
                }
                if (xml.isNotEmpty()) {
                    val match = Regex(tagRegex).find(xml)?.groupValues?.get(1)?.toLongOrNull()
                    if (match != null && match >= 0) {
                        return Math.round(match / 15.0).toInt()
                    }
                }
                return Math.round(defaultTwips / 15.0).toInt()
            }

            val topPx = extractTwip(pgMar?.top, """w:top=["'](\d+)["']""", xmlText, 1440L)
            val rightPx = extractTwip(pgMar?.right, """w:right=["'](\d+)["']""", xmlText, 1440L)
            val bottomPx = extractTwip(pgMar?.bottom, """w:bottom=["'](\d+)["']""", xmlText, 1440L)
            val leftPx = extractTwip(pgMar?.left, """w:left=["'](\d+)["']""", xmlText, 1440L)

            val rawType = try {
                sectPr.type?.`val`?.toString()
            } catch (_: Exception) { null }
            val sectType = rawType
                ?: (if (xmlText.isNotEmpty()) Regex("""<w:type\s+[^>]*w:val=["']([^"']+)["']""").find(xmlText)?.groupValues?.get(1) else null)
                ?: "nextPage"

            val pgBordersTag = if (xmlText.isNotEmpty()) {
                Regex("""<w:pgBorders[^>]*>(.*?)</w:pgBorders>""", RegexOption.DOT_MATCHES_ALL).find(xmlText)?.value
            } else null

            val pageBorder = if (pgBordersTag != null) {
                val valMatch = Regex("""w:val=["']([^"']+)["']""").find(pgBordersTag)?.groupValues?.get(1) ?: "single"
                val szMatch = Regex("""w:sz=["'](\d+)["']""").find(pgBordersTag)?.groupValues?.get(1)?.toIntOrNull() ?: 4
                val colorMatch = Regex("""w:color=["']([^"']+)["']""").find(pgBordersTag)?.groupValues?.get(1)
                val spaceMatch = Regex("""w:space=["'](\d+)["']""").find(pgBordersTag)?.groupValues?.get(1)?.toIntOrNull() ?: 24

                val cssStyle = when (valMatch.lowercase(Locale.ROOT)) {
                    "double" -> "double"
                    "dashed" -> "dashed"
                    "dotted" -> "dotted"
                    "triple" -> "double"
                    else -> "solid"
                }
                val cssWidthPx = when (cssStyle) {
                    "double" -> 4
                    else -> (szMatch / 2).coerceIn(1, 6)
                }
                val cssColor = if (colorMatch.isNullOrBlank() || colorMatch.equals("auto", ignoreCase = true)) "000000" else colorMatch
                val cssOffset = (spaceMatch * 4 / 3).coerceIn(12, 48)
                DocPageBorder(cssStyle, cssWidthPx, cssColor, cssOffset)
            } else null

            DocSectionProps(
                widthPx = widthPx.coerceIn(200, 4000),
                heightPx = heightPx.coerceIn(200, 4000),
                isLandscape = isLandscape,
                marginTopPx = topPx.coerceIn(0, 400),
                marginRightPx = rightPx.coerceIn(0, 400),
                marginBottomPx = bottomPx.coerceIn(0, 400),
                marginLeftPx = leftPx.coerceIn(0, 400),
                sectionType = sectType,
                pageBorder = pageBorder
            )
        } catch (_: Exception) {
            DEFAULT_SECTION_PROPS
        }
    }

    enum class DocPageBreakType {
        NONE,
        HARD_PAGE_BREAK,
        LAST_RENDERED_BREAK
    }

    /**
     * Detects run-level page breaks from explicit hard breaks or Word's cached rendering hints.
     * Note: <w:lastRenderedPageBreak> is a cached, non-authoritative hint per the OOXML spec —
     * pagination will be substantially improved but not pixel-perfect for documents where these hints
     * are stale or missing, and that's an accepted, permanent limitation, not a bug to keep chasing.
     */
    fun getRunPageBreak(run: XWPFRun): DocPageBreakType {
        val ctr = run.ctr ?: return DocPageBreakType.NONE
        // 1. Explicit hard page breaks: <w:br w:type="page"/>
        for (br in ctr.brList) {
            val typeStr = try { br.type?.toString() } catch (_: Exception) { null }
            if (typeStr.equals("page", ignoreCase = true)) {
                return DocPageBreakType.HARD_PAGE_BREAK
            }
        }
        val xml = try { ctr.xmlText() } catch (_: Exception) { "" }
        if (xml.contains("""w:type="page"""") || xml.contains("""w:type='page'""")) {
            return DocPageBreakType.HARD_PAGE_BREAK
        }

        // 2. Cached layout break hints from Word's layout engine: <w:lastRenderedPageBreak/>
        if (ctr.lastRenderedPageBreakList.isNotEmpty() || xml.contains("<w:lastRenderedPageBreak")) {
            return DocPageBreakType.LAST_RENDERED_BREAK
        }

        return DocPageBreakType.NONE
    }

    fun mapBulletChar(raw: String, ilvl: Int): String {
        if (raw.isEmpty()) {
            return when (ilvl % 3) {
                0 -> "•"
                1 -> "◦"
                else -> "▪"
            }
        }
        val firstChar = raw.first()
        return when (firstChar) {
            '\uf0b7', '\u2022', '\u00b7' -> "•"
            'o', 'O', '\u25cb', '\u25e6', '\u00ba' -> "◦"
            '\uf0a7', '\u25aa', '\u25a0', '\u25fe' -> "▪"
            '-', '\u2013', '\u2014' -> "–"
            '\u2713', '\u2714' -> "✓"
            '\u27a2', '\u2794', '\u2192' -> "➔"
            else -> {
                if (firstChar.code in 0xF000..0xF0FF) {
                    when (ilvl % 3) {
                        0 -> "•"
                        1 -> "◦"
                        else -> "▪"
                    }
                } else {
                    raw
                }
            }
        }
    }

    fun toCssCounterStyle(format: String): String {
        return when (format.lowercase(Locale.ROOT)) {
            "decimal" -> "decimal"
            "lowerletter" -> "lower-alpha"
            "upperletter" -> "upper-alpha"
            "lowerroman" -> "lower-roman"
            "upperroman" -> "upper-roman"
            "decimalzero" -> "decimal-leading-zero"
            else -> "decimal"
        }
    }

    fun escapeCssContent(text: String): String {
        val sb = StringBuilder()
        for (c in text) {
            when (c) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\'' -> sb.append("\\'")
                '\n' -> sb.append("\\a ")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    fun buildCssCounterContent(lvlText: String, numId: String, currentIlvl: Int, levels: Map<Int, DocNumLevel>): String {
        val tokens = mutableListOf<String>()
        var i = 0
        val sb = StringBuilder()

        while (i < lvlText.length) {
            if (lvlText[i] == '%' && i + 1 < lvlText.length && lvlText[i + 1].isDigit()) {
                if (sb.isNotEmpty()) {
                    tokens.add("\"" + escapeCssContent(sb.toString()) + "\"")
                    sb.setLength(0)
                }
                val refLvl = lvlText[i + 1].digitToInt() - 1
                val refDef = levels[refLvl]
                val cssFmt = toCssCounterStyle(refDef?.format ?: "decimal")
                tokens.add("counter(cnt-${numId}-${refLvl}, $cssFmt)")
                i += 2
            } else {
                sb.append(lvlText[i])
                i++
            }
        }
        if (sb.isNotEmpty()) {
            tokens.add("\"" + escapeCssContent(sb.toString()) + "\"")
        }

        if (tokens.isEmpty()) {
            val cssFmt = toCssCounterStyle(levels[currentIlvl]?.format ?: "decimal")
            tokens.add("counter(cnt-${numId}-${currentIlvl}, $cssFmt)")
            tokens.add("\".\"")
        }
        return tokens.joinToString(" ")
    }

    fun isBulletLevel(lvl: DocNumLevel?): Boolean {
        if (lvl == null) return false
        if (lvl.format.lowercase(Locale.ROOT) == "bullet") return true
        val text = lvl.lvlText
        if (text.isBlank()) return false
        val firstCode = text.first().code
        return firstCode in 0xF000..0xF0FF || text == "o" || text == "▪" || text == "•" || text == "◦" || text == "–" || text == "—"
    }

    fun extractNumberingDefinitions(document: XWPFDocument): Map<String, DocNumDefinition> {
        val result = mutableMapOf<String, DocNumDefinition>()

        // 1. Primary: parse word/numbering.xml directly from package relationships (fast, complete, and robust)
        try {
            val rels = document.packagePart.getRelationshipsByType("http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering")
            for (rel in rels) {
                val part = document.packagePart.getRelatedPart(rel)
                part.inputStream.use { stream ->
                    val xml = stream.bufferedReader(Charsets.UTF_8).readText()
                    val absMap = mutableMapOf<String, MutableMap<Int, DocNumLevel>>()
                    val absMatches = Regex("""<w:abstractNum\s+[^>]*w:abstractNumId=["']([^"']+)["'][^>]*>([\s\S]*?)</w:abstractNum>""").findAll(xml)
                    for (am in absMatches) {
                        val absId = am.groupValues[1]
                        val block = am.groupValues[2]
                        val lvlMap = mutableMapOf<Int, DocNumLevel>()
                        val lvlMatches = Regex("""<w:lvl\s+[^>]*w:ilvl=["']([^"']+)["'][^>]*>([\s\S]*?)</w:lvl>""").findAll(block)
                        for (lm in lvlMatches) {
                            val ilvl = lm.groupValues[1].toIntOrNull() ?: 0
                            val lBlock = lm.groupValues[2]
                            val fmt = Regex("""<w:numFmt\s+[^>]*w:val=["']([^"']+)["']""").find(lBlock)?.groupValues?.get(1)?.lowercase(Locale.ROOT) ?: "decimal"
                            val txt = Regex("""<w:lvlText\s+[^>]*w:val=["']([^"']*)["']""").find(lBlock)?.groupValues?.get(1) ?: "%${ilvl + 1}."
                            val start = Regex("""<w:start\s+[^>]*w:val=["'](\d+)["']""").find(lBlock)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                            lvlMap[ilvl] = DocNumLevel(ilvl, fmt, txt, start)
                        }
                        absMap[absId] = lvlMap
                    }

                    val numMatches = Regex("""<w:num\s+[^>]*w:numId=["']([^"']+)["'][^>]*>([\s\S]*?)</w:num>""").findAll(xml)
                    for (nm in numMatches) {
                        val numId = nm.groupValues[1]
                        val block = nm.groupValues[2]
                        val absRef = Regex("""<w:abstractNumId\s+[^>]*w:val=["']([^"']+)["']""").find(block)?.groupValues?.get(1) ?: ""
                        val baseLevels = absMap[absRef] ?: emptyMap()
                        val merged = baseLevels.toMutableMap()

                        // Apply lvlOverride / startOverride if present in this <w:num>
                        val ovMatches = Regex("""<w:lvlOverride\s+[^>]*w:ilvl=["']([^"']+)["'][^>]*>([\s\S]*?)</w:lvlOverride>""").findAll(block)
                        for (om in ovMatches) {
                            val ovIlvl = om.groupValues[1].toIntOrNull() ?: continue
                            val startOv = Regex("""<w:startOverride\s+[^>]*w:val=["'](\d+)["']""").find(om.groupValues[2])?.groupValues?.get(1)?.toIntOrNull()
                            if (startOv != null && merged.containsKey(ovIlvl)) {
                                merged[ovIlvl] = merged[ovIlvl]!!.copy(start = startOv)
                            }
                        }

                        result[numId] = DocNumDefinition(numId, absRef, merged)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error parsing numbering.xml part", e)
        }

        // 2. Auto-synthesize default definitions for any numId used in document paragraphs but missing from numbering.xml
        for (p in document.paragraphs) {
            val numId = try { p.numID?.toString() } catch (_: Exception) { null } ?: continue
            if (numId == "0") continue
            if (!result.containsKey(numId)) {
                val levels = mutableMapOf<Int, DocNumLevel>()
                val fmt = try { p.numFmt?.lowercase(Locale.ROOT) ?: "decimal" } catch (_: Exception) { "decimal" }
                for (l in 0..8) {
                    val isBul = fmt == "bullet"
                    levels[l] = DocNumLevel(
                        ilvl = l,
                        format = fmt,
                        lvlText = if (isBul) mapBulletChar("", l) else "%${l + 1}.",
                        start = 1
                    )
                }
                result[numId] = DocNumDefinition(numId, "synth_$numId", levels)
            }
        }

        return result
    }

    fun generateNumberingCss(numberingMap: Map<String, DocNumDefinition>): String {
        if (numberingMap.isEmpty()) return ""
        val css = StringBuilder()
        css.append("\n/* === DYNAMIC CSS COUNTERS FOR MULTI-LEVEL LISTS === */\n")

        val rootResets = mutableListOf<String>()

        for ((numId, def) in numberingMap) {
            for (ilvl in 0..8) {
                val lvl = def.levels[ilvl]
                val startVal = (lvl?.start ?: 1) - 1
                val isBullet = isBulletLevel(lvl)

                if (!isBullet) {
                    rootResets.add("cnt-${numId}-${ilvl} ${startVal}")
                }

                val selector = ".doc-num-${numId}-${ilvl}"
                css.append("$selector {\n")
                // Child levels reset when this level appears
                if (ilvl < 8) {
                    val childResets = (ilvl + 1..8).mapNotNull { childIlvl ->
                        val childLvl = def.levels[childIlvl]
                        val childIsBullet = isBulletLevel(childLvl)
                        if (!childIsBullet) {
                            val childStart = (childLvl?.start ?: 1) - 1
                            "cnt-${numId}-${childIlvl} ${childStart}"
                        } else null
                    }
                    if (childResets.isNotEmpty()) {
                        css.append("  counter-reset: ${childResets.joinToString(" ")};\n")
                    }
                }
                css.append("}\n")

                css.append("$selector > .doc-list-bullet::before {\n")
                if (isBullet) {
                    val bulletChar = mapBulletChar(lvl?.lvlText ?: "", ilvl)
                    css.append("  content: \"${escapeCssContent(bulletChar)}\";\n")
                } else {
                    val contentExpr = if (lvl != null && lvl.lvlText.isNotBlank()) {
                        buildCssCounterContent(lvl.lvlText, numId, ilvl, def.levels)
                    } else {
                        val cssFmt = toCssCounterStyle(lvl?.format ?: "decimal")
                        "counter(cnt-${numId}-${ilvl}, $cssFmt) \".\""
                    }
                    css.append("  counter-increment: cnt-${numId}-${ilvl};\n")
                    css.append("  content: $contentExpr;\n")
                }
                css.append("}\n")
            }
        }

        if (rootResets.isNotEmpty()) {
            css.append("body.mode-page, body.mode-reading {\n")
            css.append("  counter-reset: ${rootResets.joinToString(" ")};\n")
            css.append("}\n")
        }

        return css.toString()
    }

    data class DocParagraphStyleProps(
        val marginTopPt: Double? = null,
        val marginBottomPt: Double? = null,
        val lineSpacingPt: Double? = null,
        val alignment: String? = null,
        val indentLeftPt: Double? = null
    )

    data class DocRunStyleProps(
        val fontFamily: String? = null,
        val fontSizePt: Double? = null,
        val isBold: Boolean? = null,
        val isItalic: Boolean? = null,
        val isUnderline: Boolean? = null,
        val isStrike: Boolean? = null,
        val colorHex: String? = null
    )

    data class DocStyle(
        val styleId: String,
        val type: String = "paragraph",
        val name: String? = null,
        val basedOn: String? = null,
        val pPr: DocParagraphStyleProps = DocParagraphStyleProps(),
        val rPr: DocRunStyleProps = DocRunStyleProps()
    )

    fun sanitizeCssClass(raw: String): String {
        return raw.replace(Regex("""[^a-zA-Z0-9\-_]"""), "_")
    }

    fun mergeParagraphProps(parent: DocParagraphStyleProps, child: DocParagraphStyleProps): DocParagraphStyleProps {
        return DocParagraphStyleProps(
            marginTopPt = child.marginTopPt ?: parent.marginTopPt,
            marginBottomPt = child.marginBottomPt ?: parent.marginBottomPt,
            lineSpacingPt = child.lineSpacingPt ?: parent.lineSpacingPt,
            alignment = child.alignment ?: parent.alignment,
            indentLeftPt = child.indentLeftPt ?: parent.indentLeftPt
        )
    }

    fun mergeRunProps(parent: DocRunStyleProps, child: DocRunStyleProps): DocRunStyleProps {
        return DocRunStyleProps(
            fontFamily = child.fontFamily ?: parent.fontFamily,
            fontSizePt = child.fontSizePt ?: parent.fontSizePt,
            isBold = child.isBold ?: parent.isBold,
            isItalic = child.isItalic ?: parent.isItalic,
            isUnderline = child.isUnderline ?: parent.isUnderline,
            isStrike = child.isStrike ?: parent.isStrike,
            colorHex = child.colorHex ?: parent.colorHex
        )
    }

    fun extractDocumentStyles(
        document: XWPFDocument,
        themeMap: Map<String, String>
    ): Pair<Pair<DocRunStyleProps, DocParagraphStyleProps>, Map<String, DocStyle>> {
        var defaultRun = DocRunStyleProps()
        var defaultPara = DocParagraphStyleProps()
        val styles = mutableMapOf<String, DocStyle>()

        try {
            val rels = document.packagePart.getRelationshipsByType("http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles")
            for (rel in rels) {
                val part = document.packagePart.getRelatedPart(rel)
                part.inputStream.use { stream ->
                    val xml = stream.bufferedReader(Charsets.UTF_8).readText()

                    // 1. docDefaults
                    val docDefMatch = Regex("""<w:docDefaults>([\s\S]*?)</w:docDefaults>""").find(xml)
                    if (docDefMatch != null) {
                        val defBlock = docDefMatch.groupValues[1]

                        // rPrDefault
                        val rPrDefMatch = Regex("""<w:rPrDefault>([\s\S]*?)</w:rPrDefault>""").find(defBlock)
                        if (rPrDefMatch != null) {
                            val rb = rPrDefMatch.groupValues[1]
                            val sz = Regex("""<w:sz\s+[^>]*w:val=["'](\d+)["']""").find(rb)?.groupValues?.get(1)?.toDoubleOrNull()?.div(2.0)
                            val font = Regex("""<w:rFonts\s+[^>]*w:ascii=["']([^"']+)["']""").find(rb)?.groupValues?.get(1)
                            val fontTheme = Regex("""<w:rFonts\s+[^>]*w:asciiTheme=["']([^"']+)["']""").find(rb)?.groupValues?.get(1)
                            val resolvedFont = font ?: fontTheme
                            defaultRun = DocRunStyleProps(fontFamily = resolvedFont, fontSizePt = sz)
                        }

                        // pPrDefault
                        val pPrDefMatch = Regex("""<w:pPrDefault>([\s\S]*?)</w:pPrDefault>""").find(defBlock)
                        if (pPrDefMatch != null) {
                            val pb = pPrDefMatch.groupValues[1]
                            val after = Regex("""<w:spacing\s+[^>]*w:after=["'](\d+)["']""").find(pb)?.groupValues?.get(1)?.toDoubleOrNull()?.div(20.0)
                            val before = Regex("""<w:spacing\s+[^>]*w:before=["'](\d+)["']""").find(pb)?.groupValues?.get(1)?.toDoubleOrNull()?.div(20.0)
                            val jc = Regex("""<w:jc\s+[^>]*w:val=["']([^"']+)["']""").find(pb)?.groupValues?.get(1)
                            defaultPara = DocParagraphStyleProps(marginTopPt = before, marginBottomPt = after, alignment = jc)
                        }
                    }

                    // 2. w:style tags
                    val styleMatches = Regex("""<w:style\s+([^>]+)>([\s\S]*?)</w:style>""").findAll(xml)
                    for (sm in styleMatches) {
                        val attrs = sm.groupValues[1]
                        val body = sm.groupValues[2]

                        val sid = Regex("""w:styleId=["']([^"']+)["']""").find(attrs)?.groupValues?.get(1) ?: continue
                        val stype = Regex("""w:type=["']([^"']+)["']""").find(attrs)?.groupValues?.get(1) ?: "paragraph"
                        val sname = Regex("""<w:name\s+[^>]*w:val=["']([^"']+)["']""").find(body)?.groupValues?.get(1)
                        val basedOn = Regex("""<w:basedOn\s+[^>]*w:val=["']([^"']+)["']""").find(body)?.groupValues?.get(1)

                        // Parse pPr
                        var pProps = DocParagraphStyleProps()
                        val pPrMatch = Regex("""<w:pPr>([\s\S]*?)</w:pPr>""").find(body)
                        if (pPrMatch != null) {
                            val pb = pPrMatch.groupValues[1]
                            val before = Regex("""<w:spacing\s+[^>]*w:before=["'](\d+)["']""").find(pb)?.groupValues?.get(1)?.toDoubleOrNull()?.div(20.0)
                            val after = Regex("""<w:spacing\s+[^>]*w:after=["'](\d+)["']""").find(pb)?.groupValues?.get(1)?.toDoubleOrNull()?.div(20.0)
                            val jc = Regex("""<w:jc\s+[^>]*w:val=["']([^"']+)["']""").find(pb)?.groupValues?.get(1)
                            val ind = Regex("""<w:ind\s+[^>]*w:left=["'](\d+)["']""").find(pb)?.groupValues?.get(1)?.toDoubleOrNull()?.div(20.0)
                            pProps = DocParagraphStyleProps(
                                marginTopPt = before,
                                marginBottomPt = after,
                                alignment = jc,
                                indentLeftPt = ind
                            )
                        }

                        // Parse rPr
                        var rProps = DocRunStyleProps()
                        val rPrMatch = Regex("""<w:rPr>([\s\S]*?)</w:rPr>""").find(body)
                        if (rPrMatch != null) {
                            val rb = rPrMatch.groupValues[1]
                            val sz = Regex("""<w:sz\s+[^>]*w:val=["'](\d+)["']""").find(rb)?.groupValues?.get(1)?.toDoubleOrNull()?.div(2.0)
                            val font = Regex("""<w:rFonts\s+[^>]*w:ascii=["']([^"']+)["']""").find(rb)?.groupValues?.get(1)
                                ?: Regex("""<w:rFonts\s+[^>]*w:hAnsi=["']([^"']+)["']""").find(rb)?.groupValues?.get(1)

                            val isBold = if (Regex("""<w:b(\s+[^>]*)?/>""").containsMatchIn(rb)) {
                                !Regex("""<w:b\s+[^>]*w:val=["'](0|false)["']""").containsMatchIn(rb)
                            } else null

                            val isItalic = if (Regex("""<w:i(\s+[^>]*)?/>""").containsMatchIn(rb)) {
                                !Regex("""<w:i\s+[^>]*w:val=["'](0|false)["']""").containsMatchIn(rb)
                            } else null

                            val isUnderline = if (Regex("""<w:u(\s+[^>]*)?/>""").containsMatchIn(rb)) {
                                !Regex("""<w:u\s+[^>]*w:val=["'](none|0|false)["']""").containsMatchIn(rb)
                            } else null

                            val isStrike = if (Regex("""<w:strike(\s+[^>]*)?/>""").containsMatchIn(rb)) {
                                !Regex("""<w:strike\s+[^>]*w:val=["'](0|false)["']""").containsMatchIn(rb)
                            } else null

                            // Color resolution
                            var colorHex: String? = null
                            val colorTag = Regex("""<w:color\s+[^>]*/>""").find(rb)?.value
                            if (colorTag != null) {
                                val directVal = Regex("""w:val=["']([^"']+)["']""").find(colorTag)?.groupValues?.get(1)
                                if (!directVal.isNullOrBlank() && directVal != "auto" && directVal.length == 6) {
                                    colorHex = directVal
                                } else {
                                    val themeAttr = Regex("""w:themeColor=["']([^"']+)["']""").find(colorTag)?.groupValues?.get(1)
                                    if (!themeAttr.isNullOrBlank()) {
                                        val base = resolveThemeColor(themeAttr, themeMap)
                                        if (!base.isNullOrBlank()) {
                                            val tint = Regex("""w:themeTint=["']([^"']+)["']""").find(colorTag)?.groupValues?.get(1)
                                            val shade = Regex("""w:themeShade=["']([^"']+)["']""").find(colorTag)?.groupValues?.get(1)
                                            colorHex = applyTintOrShade(base, tint, shade)
                                        }
                                    }
                                }
                            }

                            rProps = DocRunStyleProps(
                                fontFamily = font,
                                fontSizePt = sz,
                                isBold = isBold,
                                isItalic = isItalic,
                                isUnderline = isUnderline,
                                isStrike = isStrike,
                                colorHex = colorHex
                            )
                        }

                        styles[sid] = DocStyle(
                            styleId = sid,
                            type = stype,
                            name = sname,
                            basedOn = basedOn,
                            pPr = pProps,
                            rPr = rProps
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error extracting styles.xml", e)
        }

        return Pair(Pair(defaultRun, defaultPara), styles)
    }

    fun resolveStyleCascade(
        docDefaults: Pair<DocRunStyleProps, DocParagraphStyleProps>,
        styles: Map<String, DocStyle>
    ): Map<String, DocStyle> {
        val (defaultRun, defaultPara) = docDefaults
        val resolved = mutableMapOf<String, DocStyle>()

        fun resolve(sid: String, visited: MutableSet<String>): DocStyle {
            resolved[sid]?.let { return it }
            val raw = styles[sid] ?: return DocStyle(styleId = sid)
            if (sid in visited) return raw // Prevent infinite cycles

            visited.add(sid)
            val parent = if (!raw.basedOn.isNullOrBlank()) {
                resolve(raw.basedOn, visited)
            } else null
            visited.remove(sid)

            val basePara = parent?.pPr ?: if (raw.type == "paragraph") defaultPara else DocParagraphStyleProps()
            val baseRun = parent?.rPr ?: if (raw.type == "paragraph") defaultRun else DocRunStyleProps()

            val mergedP = mergeParagraphProps(basePara, raw.pPr)
            val mergedR = mergeRunProps(baseRun, raw.rPr)

            val effective = raw.copy(pPr = mergedP, rPr = mergedR)
            resolved[sid] = effective
            return effective
        }

        for (sid in styles.keys) {
            resolve(sid, mutableSetOf())
        }

        return resolved
    }

    fun generateStylesCss(
        docDefaults: Pair<DocRunStyleProps, DocParagraphStyleProps>,
        cascadedStyles: Map<String, DocStyle>
    ): String {
        val (defaultRun, defaultPara) = docDefaults
        val css = StringBuilder()
        css.append("\n/* === DOCUMENT DEFAULTS & STYLE HIERARCHY CASCADE === */\n")

        // Base document typography from docDefaults
        val baseRules = StringBuilder()
        if (!defaultRun.fontFamily.isNullOrBlank()) {
            baseRules.append("  font-family: '${escapeHtml(defaultRun.fontFamily)}', sans-serif;\n")
        }
        if (defaultRun.fontSizePt != null && defaultRun.fontSizePt > 0) {
            baseRules.append("  font-size: ${defaultRun.fontSizePt}pt;\n")
        }
        if (defaultPara.marginBottomPt != null && defaultPara.marginBottomPt > 0) {
            baseRules.append("  margin-bottom: ${defaultPara.marginBottomPt.coerceAtMost(36.0)}pt;\n")
        }
        if (baseRules.isNotEmpty()) {
            css.append("body.mode-page .doc-paper, body.mode-reading .doc-reading-card {\n")
            css.append(baseRules)
            css.append("}\n")
        }

        // Styles
        for ((sid, style) in cascadedStyles) {
            val rules = StringBuilder()
            val p = style.pPr
            val r = style.rPr

            if (!r.fontFamily.isNullOrBlank()) {
                rules.append("  font-family: '${escapeHtml(r.fontFamily)}', sans-serif;\n")
            }
            if (r.fontSizePt != null && r.fontSizePt > 0) {
                rules.append("  font-size: ${r.fontSizePt.coerceAtMost(72.0)}pt;\n")
            }
            if (r.isBold == true) rules.append("  font-weight: 700;\n")
            else if (r.isBold == false) rules.append("  font-weight: 400;\n")

            if (r.isItalic == true) rules.append("  font-style: italic;\n")
            else if (r.isItalic == false) rules.append("  font-style: normal;\n")

            if (r.isUnderline == true && r.isStrike == true) rules.append("  text-decoration: underline line-through;\n")
            else if (r.isUnderline == true) rules.append("  text-decoration: underline;\n")
            else if (r.isStrike == true) rules.append("  text-decoration: line-through;\n")

            if (!r.colorHex.isNullOrBlank()) {
                rules.append("  color: #${r.colorHex};\n")
            }

            if (p.marginTopPt != null && p.marginTopPt > 0) {
                rules.append("  margin-top: ${p.marginTopPt.coerceAtMost(36.0)}pt;\n")
            }
            if (p.marginBottomPt != null && p.marginBottomPt >= 0) {
                rules.append("  margin-bottom: ${p.marginBottomPt.coerceAtMost(36.0)}pt;\n")
            }
            if (!p.alignment.isNullOrBlank()) {
                val align = when (p.alignment.lowercase(Locale.ROOT)) {
                    "center" -> "center"
                    "right" -> "right"
                    "both" -> "justify"
                    else -> "left"
                }
                rules.append("  text-align: $align;\n")
            }
            if (p.indentLeftPt != null && p.indentLeftPt > 0) {
                rules.append("  padding-left: ${p.indentLeftPt.coerceAtMost(72.0)}pt;\n")
            }

            if (rules.isNotEmpty()) {
                val cls = sanitizeCssClass(sid)
                css.append(".doc-style-$cls {\n")
                css.append(rules)
                css.append("}\n")
            }
        }

        return css.toString()
    }

    private fun extractSdtBodyElements(sdt: org.apache.poi.xwpf.usermodel.XWPFSDT): List<IBodyElement> {
        val result = mutableListOf<IBodyElement>()
        val content = sdt.content ?: return result
        try {
            val field = content.javaClass.getDeclaredField("bodyElements")
            field.isAccessible = true
            val list = field.get(content) as? List<*> ?: return result
            for (item in list) {
                when (item) {
                    is IBodyElement -> result.add(item)
                    is org.apache.poi.xwpf.usermodel.XWPFSDT -> result.addAll(extractSdtBodyElements(item))
                }
            }
        } catch (_: Exception) {}
        return result
    }

    private fun flattenBodyElements(elements: List<IBodyElement>): List<IBodyElement> {
        val flat = mutableListOf<IBodyElement>()
        for (elem in elements) {
            if (elem.elementType == BodyElementType.CONTENTCONTROL && elem is org.apache.poi.xwpf.usermodel.XWPFSDT) {
                flat.addAll(flattenBodyElements(extractSdtBodyElements(elem)))
            } else {
                flat.add(elem)
            }
        }
        return flat
    }

    /**
     * Converts OOXML Word (.docx) with full styling, headers, footers, lists, colors, font sizes, tables, hyperlinks, and images.
     */
    fun convertDocx(inputStream: InputStream, title: String): OfficeConvertResult {
        return try {
            val document = XWPFDocument(inputStream)
            val html = StringBuilder()

            val themeMap = extractThemeColors(document)
            val numberingMap = extractNumberingDefinitions(document)
            val numberingCss = generateNumberingCss(numberingMap)
            val (docDefaults, stylesMap) = extractDocumentStyles(document, themeMap)
            val cascadedStyles = resolveStyleCascade(docDefaults, stylesMap)
            val stylesCss = generateStylesCss(docDefaults, cascadedStyles)

            // Flatten body elements to include Table of Contents and Content Controls (SDT)
            val flattenedElements = flattenBodyElements(document.bodyElements)

            // Partition body elements into sections
            data class SectionBucket(val props: DocSectionProps, val elements: List<IBodyElement>)
            val sections = mutableListOf<SectionBucket>()
            var currentElements = mutableListOf<IBodyElement>()

            for (element in flattenedElements) {
                currentElements.add(element)
                if (element.elementType == BodyElementType.PARAGRAPH) {
                    val p = element as? XWPFParagraph
                    val pSectPr = p?.ctp?.pPr?.sectPr
                    if (pSectPr != null) {
                        val props = parseSectionProps(pSectPr)
                        val isContinuous = props.sectionType.equals("continuous", ignoreCase = true) ||
                                           props.sectionType.equals("nextColumn", ignoreCase = true)
                        if (!isContinuous) {
                            sections.add(SectionBucket(props, currentElements))
                            currentElements = mutableListOf()
                        }
                    }
                }
            }

            val bodySectPr = document.document?.body?.sectPr
            val finalProps = parseSectionProps(bodySectPr)
            if (currentElements.isNotEmpty() || sections.isEmpty()) {
                sections.add(SectionBucket(finalProps, currentElements))
            }

            val maxDocWidth = sections.maxOfOrNull { it.props.widthPx } ?: DEFAULT_SECTION_PROPS.widthPx
            val bodyWidth = maxDocWidth + 34

            html.append("<!DOCTYPE html><html><head>")
            html.append("<meta id='doc-viewport' name='viewport' content='width=").append(bodyWidth).append(", user-scalable=yes'>")
            html.append("<title>").append(escapeHtml(title)).append("</title>")
            html.append(BASE_CSS)
            if (numberingCss.isNotBlank()) {
                html.append("<style>").append(numberingCss).append("</style>")
            }
            if (stylesCss.isNotBlank()) {
                html.append("<style>").append(stylesCss).append("</style>")
            }
            html.append("</head><body class='mode-page' data-doc-width='").append(bodyWidth).append("'>")

            fun renderHeaderBlock(): String {
                if (document.headerList.isEmpty()) return ""
                val headerSb = StringBuilder()
                for (header in document.headerList) {
                    val elements = flattenBodyElements(header.bodyElements)
                    for (element in elements) {
                        when (element.elementType) {
                            BodyElementType.PARAGRAPH -> {
                                val p = element as? XWPFParagraph ?: continue
                                renderParagraph(p, headerSb, document, themeMap)
                            }
                            BodyElementType.TABLE -> {
                                val table = element as? XWPFTable ?: continue
                                renderTable(table, headerSb, document, themeMap)
                            }
                            else -> {}
                        }
                    }
                }
                val content = headerSb.toString().trim()
                return if (content.isNotEmpty()) "<div class='doc-header'>$content</div>" else ""
            }

            fun renderFooterBlock(pageNum: Int): String {
                if (document.footerList.isEmpty()) return ""
                val footerSb = StringBuilder()
                for (footer in document.footerList) {
                    val elements = flattenBodyElements(footer.bodyElements)
                    for (element in elements) {
                        when (element.elementType) {
                            BodyElementType.PARAGRAPH -> {
                                val p = element as? XWPFParagraph ?: continue
                                renderParagraph(p, footerSb, document, themeMap)
                            }
                            BodyElementType.TABLE -> {
                                val table = element as? XWPFTable ?: continue
                                renderTable(table, footerSb, document, themeMap)
                            }
                            else -> {}
                        }
                    }
                }
                var content = footerSb.toString().trim()
                if (content.isEmpty()) return ""
                // Substitute dynamic page number in footer
                content = content.replace(Regex("""(>)\s*\d+\s*(<)"""), "$1$pageNum$2")
                                 .replace(Regex("""(\bpage\s+)\d+""", RegexOption.IGNORE_CASE), "$1$pageNum")
                return "<div class='doc-footer'>$content</div>"
            }

            val headerHtml = renderHeaderBlock()
            var globalPageNumber = 1

            for ((sectionIdx, section) in sections.withIndex()) {
                val paperStyle = section.props.toPaperInlineStyle()
                var pageHasMeaningfulContent = false

                val emitPageStart = {
                    html.append("<div class='doc-paper' style='").append(paperStyle).append("'>")
                    if (headerHtml.isNotEmpty()) {
                        html.append(headerHtml)
                    }
                    html.append("<div class='doc-page-content'>")
                }

                val emitPageEnd = {
                    html.append("</div>") // close doc-page-content
                    val footerHtml = renderFooterBlock(globalPageNumber)
                    if (footerHtml.isNotEmpty()) {
                        html.append(footerHtml)
                    }
                    html.append("</div>") // close doc-paper
                    globalPageNumber++
                }

                emitPageStart()

                val onContentRendered: () -> Unit = {
                    pageHasMeaningfulContent = true
                }
                val triggerPageBreak: () -> Unit = {
                    if (pageHasMeaningfulContent) {
                        emitPageEnd()
                        emitPageStart()
                        pageHasMeaningfulContent = false
                    }
                }

                for (element in section.elements) {
                    when (element.elementType) {
                        BodyElementType.PARAGRAPH -> {
                            val p = element as? XWPFParagraph ?: continue
                            renderParagraph(p, html, document, themeMap, triggerPageBreak, onContentRendered)
                        }
                        BodyElementType.TABLE -> {
                            val table = element as? XWPFTable ?: continue
                            renderTable(table, html, document, themeMap)
                            pageHasMeaningfulContent = true
                        }
                        else -> {}
                    }
                }

                emitPageEnd()
            }

            html.append("</body></html>")
            document.close()
            OfficeConvertResult.Success(html.toString())
        } catch (e: Exception) {
            Log.w(TAG, "Error in convertDocx, falling back to convertDoc", e)
            try {
                convertDoc(inputStream, title)
            } catch (e2: Exception) {
                OfficeConvertResult.Error("Failed to parse Word document: ${e.message}", e)
            }
        }
    }

    private fun renderParagraph(
        paragraph: XWPFParagraph,
        html: StringBuilder,
        document: XWPFDocument,
        themeMap: Map<String, String>,
        onPageBreak: (() -> Unit)? = null,
        onContentRendered: (() -> Unit)? = null
    ): Boolean {
        val iRuns = try { paragraph.getIRuns() } catch (_: Exception) { emptyList() }
        val rawRuns = paragraph.runs

        // Check if paragraph has text or embedded pictures (inline or anchored)
        val hasAnyPictures = rawRuns.any { run ->
            try {
                !run.embeddedPictures.isNullOrEmpty() ||
                (run.ctr?.drawingList?.any { it.anchorList.isNotEmpty() } == true)
            } catch (_: Exception) { false }
        }
        val hasAnyBreak = onPageBreak != null && rawRuns.any { run ->
            getRunPageBreak(run) != DocPageBreakType.NONE
        }
        val pPrXml = try { paragraph.ctp?.pPr?.xmlText() ?: "" } catch (_: Exception) { "" }
        val hasPageBreakBefore = onPageBreak != null && pPrXml.contains("<w:pageBreakBefore")

        val text = paragraph.text
        if (text.isNullOrBlank() && !hasAnyPictures && !hasAnyBreak && !hasPageBreakBefore) {
            return false
        }

        if (hasPageBreakBefore) {
            onPageBreak?.invoke()
        }

        val alignClass = when (paragraph.alignment) {
            ParagraphAlignment.CENTER -> "align-center"
            ParagraphAlignment.RIGHT -> "align-right"
            ParagraphAlignment.BOTH -> "align-both"
            else -> "align-left"
        }

        val styleBuilder = StringBuilder()
        if (paragraph.spacingBefore > 0) {
            styleBuilder.append("margin-top:${(paragraph.spacingBefore / 20).coerceAtMost(36)}pt;")
        }
        if (paragraph.spacingAfter > 0) {
            styleBuilder.append("margin-bottom:${(paragraph.spacingAfter / 20).coerceAtMost(36)}pt;")
        }
        if (paragraph.indentationLeft > 0 && paragraph.numID == null) {
            styleBuilder.append("padding-left:${(paragraph.indentationLeft / 20).coerceAtMost(72)}pt;")
        }

        val pStyle = paragraph.style?.lowercase(Locale.ROOT) ?: ""
        val tag = when {
            pStyle.contains("heading 1") || pStyle.contains("heading1") || pStyle == "title" -> "h1"
            pStyle.contains("heading 2") || pStyle.contains("heading2") -> "h2"
            pStyle.contains("heading 3") || pStyle.contains("heading3") -> "h3"
            else -> "p"
        }

        // List / Numbering Handling (numId == "0" indicates no list in OOXML)
        val numId = try { paragraph.numID?.toString() } catch (_: Exception) { null }
        val isList = !numId.isNullOrBlank() && numId != "0"

        val styleId = paragraph.styleID ?: paragraph.style
        val styleClass = if (!styleId.isNullOrBlank()) " doc-style-${sanitizeCssClass(styleId)}" else ""

        val rawPlainText = paragraph.text ?: ""
        val isDiagram = isDiagramLike(rawPlainText)
        val isCode = !isDiagram && isCodeLike(rawPlainText)
        val isToc = pStyle.contains("toc")

        val emitContentBlock = { content: String ->
            val hasVisibleText = content.replace(Regex("<[^>]+>"), "").any { !it.isWhitespace() } || content.contains("<img")
            if (hasVisibleText) {
                onContentRendered?.invoke()
            }

            if (isList) {
                val level = try { paragraph.numIlvl?.toInt() ?: 0 } catch (_: Exception) { 0 }
                val indentPx = 20 * level
                val classAttr = "$alignClass$styleClass".trim()
                html.append("<div class='doc-list-item doc-num-${numId}-${level}' style='margin-left:${indentPx}px;'>")
                html.append("<span class='doc-list-bullet'></span>")
                html.append("<div class='doc-list-content'>")
                html.append("<").append(tag).append(" class='").append(classAttr).append("'>")
                html.append(content)
                html.append("</").append(tag).append(">")
                html.append("</div></div>")
            } else if (isDiagram) {
                html.append("<p class='doc-diagram-line'>").append(content).append("</p>")
            } else if (isCode) {
                html.append("<p class='doc-code-line'>").append(content).append("</p>")
            } else if (isToc) {
                html.append("<div class='doc-toc-line").append(styleClass).append("'>").append(content).append("</div>")
            } else {
                val classAttr = "$alignClass$styleClass".trim()
                val styleAttr = if (styleBuilder.isNotEmpty()) " style='$styleBuilder'" else ""
                html.append("<").append(tag).append(" class='").append(classAttr).append("'$styleAttr>")
                html.append(content)
                html.append("</").append(tag).append(">")
            }
        }

        // Bookmark anchors for TOC jump links
        val bmList = try { paragraph.ctp?.bookmarkStartList } catch (_: Exception) { null }
        if (!bmList.isNullOrEmpty()) {
            for (bm in bmList) {
                val bmName = bm.name
                if (!bmName.isNullOrBlank() && !bmName.startsWith("_GoBack")) {
                    html.append("<a id='").append(escapeHtml(bmName)).append("'></a>")
                }
            }
        }

        var hasEmittedAny = false
        val runsContent = StringBuilder()
        val runsToProcess = if (iRuns.isNotEmpty()) iRuns else rawRuns

        for (item in runsToProcess) {
            val run = item as? XWPFRun ?: continue

            // Run-level page break detection:
            // 1. Explicit hard page breaks: <w:br w:type="page"/>
            // 2. Cached layout page breaks: <w:lastRenderedPageBreak/>
            // Note: <w:lastRenderedPageBreak> is a cached, non-authoritative hint per the OOXML spec —
            // pagination will be substantially improved but not pixel-perfect for documents where these hints
            // are stale or missing, and that's an accepted, permanent limitation, not a bug to keep chasing.
            val breakType = getRunPageBreak(run)
            if (breakType == DocPageBreakType.LAST_RENDERED_BREAK && isDiagram) {
                // Suppress soft cached break inside an ASCII diagram to keep it whole
            } else if (breakType != DocPageBreakType.NONE && onPageBreak != null) {
                if (runsContent.isNotEmpty()) {
                    emitContentBlock(runsContent.toString())
                    runsContent.setLength(0)
                    hasEmittedAny = true
                }
                onPageBreak.invoke()
            }

            val hyperlinkUrl = if (run is XWPFHyperlinkRun) {
                try {
                    val link = run.getHyperlink(document)
                    link?.url ?: run.anchor ?: ""
                } catch (_: Exception) { "" }
            } else ""

            val runContent = renderRun(run, document, styleId, themeMap)
            if (runContent.isNotEmpty()) {
                if (hyperlinkUrl.isNotBlank()) {
                    runsContent.append("<a href='").append(escapeHtml(hyperlinkUrl))
                        .append("' target='_blank'>").append(runContent).append("</a>")
                } else {
                    runsContent.append(runContent)
                }
            }
        }

        if (runsContent.isNotEmpty()) {
            emitContentBlock(runsContent.toString())
            hasEmittedAny = true
        }

        return hasEmittedAny
    }

    private fun renderPictureData(picData: XWPFPictureData?, out: StringBuilder) {
        val data = picData?.data ?: return
        if (data.isEmpty()) return
        val ext = try { picData.suggestFileExtension() ?: "png" } catch (_: Exception) { "png" }
        val mime = when (ext.lowercase(Locale.ROOT)) {
            "jpeg", "jpg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            else -> "image/png"
        }
        val b64 = Base64.getEncoder().encodeToString(data)
        out.append("<img class='doc-image' src='data:$mime;base64,$b64' alt='Image' />")
    }

    private fun renderRun(
        run: XWPFRun,
        document: XWPFDocument,
        parentParagraphStyle: String?,
        themeMap: Map<String, String>
    ): String {
        val out = StringBuilder()

        // 1. Embedded Pictures (POI 5.2.2 traverses both inline and anchored drawings)
        val runPics = try { run.embeddedPictures } catch (_: Exception) { null }
        var hasRenderedPics = false
        if (!runPics.isNullOrEmpty()) {
            for (pic in runPics) {
                if (pic.pictureData != null) {
                    renderPictureData(pic.pictureData, out)
                    hasRenderedPics = true
                }
            }
        }

        // 2. Anchored Pictures (<wp:anchor>) fallback - ONLY if embeddedPictures returned empty
        if (!hasRenderedPics) {
            try {
                val ctr = run.ctr
                if (ctr != null) {
                    for (drawing in ctr.drawingList) {
                        for (anchor in drawing.anchorList) {
                            val xml = anchor.xmlText()
                            val rIdMatch = Regex("""embed=["']([^"']+)["']""").find(xml)
                            val rId = rIdMatch?.groupValues?.get(1)
                            if (!rId.isNullOrBlank()) {
                                val picData = document.getPictureDataByID(rId)
                                if (picData != null) {
                                    renderPictureData(picData, out)
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        // 3. Tab handling (<w:tab/>)
        val hasTab = try {
            run.ctr?.tabList?.isNotEmpty() == true || run.ctr?.xmlText()?.contains("<w:tab") == true
        } catch (_: Exception) { false }
        if (hasTab) {
            out.append("<span class='doc-tab-leader'></span>")
        }

        // 4. Text Content & Styling
        val runText = run.text()
        if (!runText.isNullOrEmpty()) {
            val spanStyles = StringBuilder()
            val charStyleId = try {
                run.style ?: Regex("""<w:rStyle\s+[^>]*w:val=["']([^"']+)["']""").find(run.ctr?.rPr?.xmlText() ?: "")?.groupValues?.get(1)
            } catch (_: Exception) { null }
            val charStyleClass = if (!charStyleId.isNullOrBlank()) "doc-style-${sanitizeCssClass(charStyleId)}" else ""

            val fontSize = try { run.fontSizeAsDouble ?: run.fontSize.toDouble() } catch (_: Exception) { -1.0 }
            if (fontSize > 0) {
                spanStyles.append("font-size:${fontSize.coerceAtMost(36.0)}pt;")
            }

            // Resolve effective color: literal RGB, theme color with tint/shade, or style inheritance
            val effectiveColor = getEffectiveRunColor(run, parentParagraphStyle, document, themeMap)
            if (!effectiveColor.isNullOrBlank()) {
                spanStyles.append("color:#$effectiveColor;")
            }

            val fontFamily = run.fontFamily
            if (!fontFamily.isNullOrBlank()) {
                val isMonospace = fontFamily.contains("Courier", ignoreCase = true) ||
                                  fontFamily.contains("Consolas", ignoreCase = true) ||
                                  fontFamily.contains("Mono", ignoreCase = true) ||
                                  fontFamily.contains("Code", ignoreCase = true)
                if (isMonospace) {
                    spanStyles.append("font-family:'${escapeHtml(fontFamily)}', 'Courier New', Courier, monospace !important;")
                    spanStyles.append("white-space:pre-wrap !important;")
                } else {
                    spanStyles.append("font-family:'${escapeHtml(fontFamily)}', sans-serif;")
                }
            }

            var formatted = escapeHtml(runText).replace("\n", "<br>")
            if (run.isBold) formatted = "<b>$formatted</b>"
            if (run.isItalic) formatted = "<i>$formatted</i>"
            if (run.underline != null && run.underline != UnderlinePatterns.NONE) formatted = "<u>$formatted</u>"
            if (run.isStrikeThrough) formatted = "<s>$formatted</s>"

            if (spanStyles.isNotEmpty() || charStyleClass.isNotEmpty()) {
                val classAttr = if (charStyleClass.isNotEmpty()) " class='$charStyleClass'" else ""
                val styleAttr = if (spanStyles.isNotEmpty()) " style='$spanStyles'" else ""
                out.append("<span$classAttr$styleAttr>").append(formatted).append("</span>")
            } else {
                out.append(formatted)
            }
        }

        return out.toString()
    }

    private fun renderTable(
        table: XWPFTable,
        html: StringBuilder,
        document: XWPFDocument,
        themeMap: Map<String, String>
    ) {
        html.append("<div class='table-container'><table>")
        for ((rowIndex, row) in table.rows.withIndex()) {
            html.append("<tr>")
            val isHeader = rowIndex == 0
            for (cell in row.tableCells) {
                val tag = if (isHeader) "th" else "td"
                val cellStyles = StringBuilder()

                val cellColor = try {
                    var c = cell.color
                    if (c.isNullOrBlank() || c == "auto") {
                        val tcPr = cell.ctTc?.tcPr
                        val shd = tcPr?.shd
                        if (shd != null) {
                            val xml = shd.xmlText()
                            val themeMatch = Regex("""w:themeColor=["']([^"']+)["']""").find(xml)
                            val themeColorAttr = themeMatch?.groupValues?.get(1)
                            if (!themeColorAttr.isNullOrBlank()) {
                                val baseHex = resolveThemeColor(themeColorAttr, themeMap)
                                if (!baseHex.isNullOrBlank()) {
                                    val tintMatch = Regex("""w:themeTint=["']([^"']+)["']""").find(xml)
                                    val shadeMatch = Regex("""w:themeShade=["']([^"']+)["']""").find(xml)
                                    c = applyTintOrShade(baseHex, tintMatch?.groupValues?.get(1), shadeMatch?.groupValues?.get(1))
                                }
                            }
                        }
                    }
                    c
                } catch (_: Exception) { null }

                if (!cellColor.isNullOrBlank() && cellColor != "auto") {
                    cellStyles.append("background-color:#$cellColor;")
                }

                val vAlign = try { cell.verticalAlignment?.name?.lowercase(Locale.ROOT) } catch (_: Exception) { null }
                if (!vAlign.isNullOrBlank()) {
                    val cssAlign = when (vAlign) {
                        "center" -> "middle"
                        "bottom" -> "bottom"
                        else -> "top"
                    }
                    cellStyles.append("vertical-align:$cssAlign;")
                }

                val styleAttr = if (cellStyles.isNotEmpty()) " style='$cellStyles'" else ""
                html.append("<$tag$styleAttr>")

                val cellContent = StringBuilder()
                for (p in cell.paragraphs) {
                    val pSb = StringBuilder()
                    if (renderParagraph(p, pSb, document, themeMap)) {
                        cellContent.append(pSb)
                    }
                }

                // If cell has nested tables
                for (nestedTable in cell.tables) {
                    renderTable(nestedTable, cellContent, document, themeMap)
                }

                html.append(if (cellContent.isNotEmpty()) cellContent else "&nbsp;")
                html.append("</$tag>")
            }
            html.append("</tr>")
        }
        html.append("</table></div>")
    }

    /**
     * Converts legacy Word 97-2003 (.doc) using HWPFDocument with embedded picture extraction and field code cleaning.
     */
    fun convertDoc(inputStream: InputStream, title: String): OfficeConvertResult {
        return try {
            val doc = HWPFDocument(inputStream)
            val range = doc.range
            val picTable = doc.picturesTable
            val html = StringBuilder()

            val secProps = try {
                if (range.numSections() > 0) {
                    val sec = range.getSection(0)
                    val rawW = sec.pageWidth.toLong()
                    val rawH = sec.pageHeight.toLong()
                    val wPx = if (rawW > 0) Math.round(rawW / 15.0).toInt() else DEFAULT_SECTION_PROPS.widthPx
                    val hPx = if (rawH > 0) Math.round(rawH / 15.0).toInt() else DEFAULT_SECTION_PROPS.heightPx
                    val topPx = Math.round(sec.marginTop.toDouble() / 15.0).toInt()
                    val rightPx = Math.round(sec.marginRight.toDouble() / 15.0).toInt()
                    val bottomPx = Math.round(sec.marginBottom.toDouble() / 15.0).toInt()
                    val leftPx = Math.round(sec.marginLeft.toDouble() / 15.0).toInt()
                    DocSectionProps(
                        widthPx = wPx.coerceIn(200, 4000),
                        heightPx = hPx.coerceIn(200, 4000),
                        isLandscape = wPx > hPx,
                        marginTopPx = topPx.coerceIn(0, 400),
                        marginRightPx = rightPx.coerceIn(0, 400),
                        marginBottomPx = bottomPx.coerceIn(0, 400),
                        marginLeftPx = leftPx.coerceIn(0, 400)
                    )
                } else {
                    DEFAULT_SECTION_PROPS
                }
            } catch (_: Exception) {
                DEFAULT_SECTION_PROPS
            }

            val bodyWidth = secProps.widthPx + 34
            html.append("<!DOCTYPE html><html><head>")
            html.append("<meta id='doc-viewport' name='viewport' content='width=").append(bodyWidth).append(", user-scalable=yes'>")
            html.append("<title>").append(escapeHtml(title)).append("</title>")
            html.append(BASE_CSS)
            html.append("</head><body class='mode-page' data-doc-width='").append(bodyWidth).append("'><div class='doc-paper' style='").append(secProps.toPaperInlineStyle()).append("'>")

            val tableIterator = org.apache.poi.hwpf.usermodel.TableIterator(range)
            var currentTable = if (tableIterator.hasNext()) tableIterator.next() else null

            fun renderHwpfParagraph(p: org.apache.poi.hwpf.usermodel.Paragraph, out: StringBuilder) {
                var inFieldInstruction = false
                val currentFieldInstruction = StringBuilder()
                var inFieldResult = false
                var currentFieldType = ""
                var currentFieldArg = ""
                val currentFieldResultBuilder = StringBuilder()

                fun finishField(target: StringBuilder) {
                    when (currentFieldType) {
                        "HYPERLINK" -> {
                            val text = currentFieldResultBuilder.toString().ifEmpty { escapeHtml(currentFieldArg) }
                            if (currentFieldArg.isNotBlank()) {
                                target.append("<a href='").append(escapeHtml(currentFieldArg))
                                    .append("' target='_blank'>").append(text).append("</a>")
                            } else {
                                target.append(text)
                            }
                        }
                        "INCLUDEPICTURE" -> {
                            val resultStr = currentFieldResultBuilder.toString()
                            if (!resultStr.contains("<img") && currentFieldArg.isNotBlank()) {
                                if (currentFieldArg.startsWith("http://") || currentFieldArg.startsWith("https://")) {
                                    val resolved = resolveImageUrl(currentFieldArg)
                                    target.append("<img class='doc-image' src='")
                                        .append(escapeHtml(resolved))
                                        .append("' alt='Image' />")
                                }
                            } else {
                                target.append(resultStr)
                            }
                        }
                        else -> {
                            target.append(currentFieldResultBuilder)
                        }
                    }
                    inFieldInstruction = false
                    inFieldResult = false
                    currentFieldInstruction.clear()
                    currentFieldResultBuilder.clear()
                    currentFieldType = ""
                    currentFieldArg = ""
                }

                val pSb = StringBuilder()
                for (j in 0 until p.numCharacterRuns()) {
                    val cr = p.getCharacterRun(j)

                    // 1. Embedded Picture in character run
                    if (picTable.hasPicture(cr)) {
                        try {
                            val pic = picTable.extractPicture(cr, true)
                            val b64 = java.util.Base64.getEncoder().encodeToString(pic.content)
                            val mime = pic.mimeType ?: "image/png"
                            val imgTag = "<img class='doc-image' src='data:$mime;base64,$b64' alt='Image' />"
                            if (inFieldResult) {
                                currentFieldResultBuilder.append(imgTag)
                            } else {
                                pSb.append(imgTag)
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to extract HWPF picture", e)
                        }
                        continue
                    }

                    // 2. Character-by-character scan for field markers and text
                    val raw = cr.text()?.replace("\r", "")?.replace("\u0007", "")?.replace("\u000c", "") ?: ""
                    var k = 0
                    while (k < raw.length) {
                        val ch = raw[k]
                        when (ch) {
                            '\u0013' -> { // Field Begin
                                inFieldInstruction = true
                                inFieldResult = false
                                currentFieldInstruction.clear()
                                currentFieldResultBuilder.clear()
                                currentFieldType = ""
                                currentFieldArg = ""
                            }
                            '\u0014' -> { // Field Separator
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
                                finishField(pSb)
                            }
                            '\u0001' -> {
                                // Picture placeholder char (already processed by hasPicture)
                            }
                            else -> {
                                if (inFieldInstruction) {
                                    currentFieldInstruction.append(ch)
                                } else if (inFieldResult) {
                                    var esc = escapeHtml(ch.toString())
                                    if (cr.isBold) esc = "<b>$esc</b>"
                                    if (cr.isItalic) esc = "<i>$esc</i>"
                                    currentFieldResultBuilder.append(esc)
                                } else {
                                    var esc = escapeHtml(ch.toString())
                                    if (cr.isBold) esc = "<b>$esc</b>"
                                    if (cr.isItalic) esc = "<i>$esc</i>"
                                    pSb.append(esc)
                                }
                            }
                        }
                        k++
                    }
                }

                if (inFieldInstruction || inFieldResult) {
                    finishField(pSb)
                }

                val content = pSb.toString().trim()
                if (content.isNotEmpty()) {
                    val rawPlainText = p.text() ?: ""
                    if (isCodeLike(rawPlainText) || isCodeLike(content)) {
                        out.append("<p class='doc-code-line'>").append(content).append("</p>")
                    } else {
                        val alignClass = when (p.justification) {
                            1 -> "align-center"
                            2 -> "align-right"
                            3 -> "align-both"
                            else -> "align-left"
                        }
                        val styleBuilder = StringBuilder()
                        if (p.spacingBefore > 0) {
                            styleBuilder.append("margin-top:${(p.spacingBefore / 20).coerceAtMost(36)}pt;")
                        }
                        if (p.spacingAfter > 0) {
                            styleBuilder.append("margin-bottom:${(p.spacingAfter / 20).coerceAtMost(36)}pt;")
                        }
                        val styleAttr = if (styleBuilder.isNotEmpty()) " style='$styleBuilder'" else ""
                        out.append("<p class='").append(alignClass).append("'$styleAttr>").append(content).append("</p>")
                    }
                }
            }

            for (i in 0 until range.numParagraphs()) {
                val p = range.getParagraph(i)

                if (p.isInTable) {
                    if (currentTable != null && currentTable.numRows() > 0) {
                        html.append("<div class='table-container'><table>")
                        for (r in 0 until currentTable.numRows()) {
                            val row = currentTable.getRow(r)
                            html.append("<tr>")
                            val isHeader = r == 0
                            for (c in 0 until row.numCells()) {
                                val cell = row.getCell(c)
                                val tag = if (isHeader) "th" else "td"
                                val cellSb = StringBuilder()
                                for (cpIdx in 0 until cell.numParagraphs()) {
                                    renderHwpfParagraph(cell.getParagraph(cpIdx), cellSb)
                                }
                                html.append("<$tag>").append(if (cellSb.isNotEmpty()) cellSb.toString() else "&nbsp;").append("</$tag>")
                            }
                            html.append("</tr>")
                        }
                        html.append("</table></div>")
                        currentTable = if (tableIterator.hasNext()) tableIterator.next() else null
                    }
                    continue
                }

                renderHwpfParagraph(p, html)
            }

            html.append("</div></body></html>")
            doc.close()
            OfficeConvertResult.Success(html.toString())
        } catch (e: Exception) {
            Log.w(TAG, "HWPFDocument failed, falling back to WordExtractor", e)
            try {
                val extractor = WordExtractor(inputStream)
                val html = StringBuilder()

                html.append("<!DOCTYPE html><html><head>")
                html.append("<meta id='doc-viewport' name='viewport' content='width=850, user-scalable=yes'>")
                html.append("<title>").append(escapeHtml(title)).append("</title>")
                html.append(BASE_CSS)
                html.append("</head><body class='mode-page'><div class='doc-paper'>")

                for (paragraph in extractor.paragraphText) {
                    val clean = paragraph.replace("\r", "").replace("\u0007", "").replace("\u000c", "").trim()
                    if (clean.isNotEmpty()) {
                        html.append("<p>").append(escapeHtml(clean)).append("</p>")
                    }
                }

                html.append("</div></body></html>")
                extractor.close()
                OfficeConvertResult.Success(html.toString())
            } catch (e2: Exception) {
                Log.e(TAG, "Error converting Word document", e2)
                OfficeConvertResult.Error("Failed to parse Word document: ${e2.message}", e2)
            }
        }
    }


    /**
     * Converts Excel (.xlsx or .xls) with evaluated formulas, merged cells, and clean top styling (no black bar).
     */
    fun convertExcel(inputStream: InputStream, title: String): OfficeConvertResult {
        return try {
            val workbook = WorkbookFactory.create(inputStream)
            convertWorkbook(workbook, title)
        } catch (e: Exception) {
            Log.e(TAG, "Error opening Excel workbook", e)
            OfficeConvertResult.Error("Failed to parse Excel document: ${e.message}", e)
        }
    }

    private fun getColumnLetter(colIndex: Int): String {
        var col = colIndex
        var result = ""
        while (col >= 0) {
            result = ('A' + (col % 26)) + result
            col = (col / 26) - 1
        }
        return result
    }

    private fun convertWorkbook(workbook: Workbook, title: String): OfficeConvertResult {
        val sheetCount = workbook.numberOfSheets
        if (sheetCount == 0) {
            workbook.close()
            return OfficeConvertResult.Error("The Excel workbook does not contain any sheets.")
        }

        val html = StringBuilder()
        html.append("<!DOCTYPE html><html><head>")
        html.append("<meta id='doc-viewport' name='viewport' content='width=850, user-scalable=yes'>")
        html.append("<title>").append(escapeHtml(title)).append("</title>")
        html.append(BASE_CSS)
        html.append("</head><body class='mode-page excel-body'><div class='doc-paper excel-paper'>")

        // Sheet Selector Tabs
        if (sheetCount > 1) {
            html.append("<div class='sheet-tabs'>")
            for (i in 0 until sheetCount) {
                val sheetName = workbook.getSheetName(i)
                val activeClass = if (i == 0) "active" else ""
                html.append("<button class='sheet-tab-btn $activeClass' onclick='selectSheet($i)'>")
                html.append(escapeHtml(sheetName))
                html.append("</button>")
            }
            html.append("</div>")
        }

        val dataFormatter = DataFormatter(Locale.getDefault())
        val evaluator = try { workbook.creationHelper.createFormulaEvaluator() } catch (_: Exception) { null }

        for (sheetIndex in 0 until sheetCount) {
            val sheet = workbook.getSheetAt(sheetIndex)
            val activeClass = if (sheetIndex == 0) "active" else ""
            html.append("<div id='sheet-$sheetIndex' class='sheet-view $activeClass'>")
            html.append("<div class='table-container'><table class='excel-grid'>")

            val lastRow = sheet.lastRowNum
            var maxCol = 0
            for (r in 0..lastRow) {
                val row = sheet.getRow(r) ?: continue
                if (row.lastCellNum > maxCol) {
                    maxCol = row.lastCellNum.toInt()
                }
            }

            // Collect Merged Cell Ranges
            val mergedRegions = mutableListOf<CellRangeAddress>()
            for (m in 0 until sheet.numMergedRegions) {
                mergedRegions.add(sheet.getMergedRegion(m))
            }

            // Render Column Headers (A, B, C, D...)
            html.append("<tr><th class='excel-header-corner'>&nbsp;</th>")
            for (c in 0 until maxCol) {
                html.append("<th class='excel-col-header'>").append(getColumnLetter(c)).append("</th>")
            }
            html.append("</tr>")

            // Render Data Rows with Row Numbers (1, 2, 3...)
            for (rowIndex in 0..lastRow) {
                val row = sheet.getRow(rowIndex)
                html.append("<tr>")
                html.append("<td class='excel-row-header'>").append(rowIndex + 1).append("</td>")

                for (colIndex in 0 until maxCol) {
                    // Check if cell is covered by a merged region
                    var isCovered = false
                    var rowspan = 1
                    var colspan = 1

                    for (range in mergedRegions) {
                        if (range.isInRange(rowIndex, colIndex)) {
                            if (rowIndex == range.firstRow && colIndex == range.firstColumn) {
                                rowspan = range.lastRow - range.firstRow + 1
                                colspan = range.lastColumn - range.firstColumn + 1
                            } else {
                                isCovered = true
                            }
                            break
                        }
                    }

                    if (isCovered) {
                        continue
                    }

                    val cell = row?.getCell(colIndex)
                    val spanAttrs = StringBuilder()
                    if (rowspan > 1) spanAttrs.append(" rowspan='$rowspan'")
                    if (colspan > 1) spanAttrs.append(" colspan='$colspan'")

                    val cellStyles = StringBuilder()
                    var isBold = false
                    var isItalic = false

                    if (cell != null) {
                        val cellStyle = cell.cellStyle
                        if (cellStyle != null) {
                            when (cellStyle.alignment) {
                                HorizontalAlignment.CENTER -> cellStyles.append("text-align:center;")
                                HorizontalAlignment.RIGHT -> cellStyles.append("text-align:right;")
                                HorizontalAlignment.LEFT -> cellStyles.append("text-align:left;")
                                else -> {}
                            }
                            try {
                                val font = workbook.getFontAt(cellStyle.fontIndex)
                                if (font != null) {
                                    if (font.bold) isBold = true
                                    if (font.italic) isItalic = true
                                }
                            } catch (_: Exception) {}
                        }
                    }

                    val styleAttr = if (cellStyles.isNotEmpty()) " style='$cellStyles'" else ""
                    html.append("<td class='excel-cell'$spanAttrs$styleAttr>")

                    if (cell == null) {
                        html.append("&nbsp;")
                    } else {
                        var cellVal = try {
                            if (cell.cellType == CellType.FORMULA) {
                                var formatted = ""
                                if (evaluator != null) {
                                    try {
                                        formatted = dataFormatter.formatCellValue(cell, evaluator)
                                    } catch (_: Exception) {}
                                }
                                if (formatted.isBlank() || formatted.startsWith("=") || formatted.contains("+") || formatted.contains("SUM(")) {
                                    when (cell.cachedFormulaResultType) {
                                        CellType.NUMERIC -> {
                                            if (DateUtil.isCellDateFormatted(cell)) {
                                                val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
                                                try { cell.dateCellValue?.let { sdf.format(it) } ?: "" } catch (_: Exception) { "" }
                                            } else {
                                                val num = cell.numericCellValue
                                                if (num == num.toLong().toDouble()) num.toLong().toString() else String.format(Locale.US, "%.2f", num)
                                            }
                                        }
                                        CellType.STRING -> cell.stringCellValue
                                        CellType.BOOLEAN -> cell.booleanCellValue.toString()
                                        else -> cell.cellFormula
                                    }
                                } else {
                                    formatted
                                }
                            } else {
                                dataFormatter.formatCellValue(cell)
                            }
                        } catch (_: Exception) {
                            ""
                        }
                        if (cellVal.isBlank()) {
                            cellVal = "&nbsp;"
                        } else {
                            cellVal = escapeHtml(cellVal)
                            if (isBold) cellVal = "<b>$cellVal</b>"
                            if (isItalic) cellVal = "<i>$cellVal</i>"
                        }
                        html.append(cellVal)
                    }

                    html.append("</td>")
                }
                html.append("</tr>")
            }

            html.append("</table></div></div>")
        }

        html.append("</div></body></html>")
        workbook.close()
        return OfficeConvertResult.Success(html.toString())
    }

    /**
     * Plain text viewer (.txt).
     */
    fun convertTxt(inputStream: InputStream, title: String): OfficeConvertResult {
        return try {
            val text = inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val html = StringBuilder()
            html.append("<!DOCTYPE html><html><head>")
            html.append("<meta id='doc-viewport' name='viewport' content='width=850, user-scalable=yes'>")
            html.append("<title>").append(escapeHtml(title)).append("</title>")
            html.append(BASE_CSS)
            html.append("</head><body class='mode-page'><div class='doc-paper'><pre>")
            html.append(escapeHtml(text))
            html.append("</pre></div></body></html>")
            OfficeConvertResult.Success(html.toString())
        } catch (e: Exception) {
            Log.e(TAG, "Error reading TXT", e)
            OfficeConvertResult.Error("Failed to read text file: ${e.message}", e)
        }
    }
}
