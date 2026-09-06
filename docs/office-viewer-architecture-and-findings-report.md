# Office Viewer: Architecture, Implementation History & Technical Findings

**Date:** September 6, 2026  
**Module:** `com.example.docviewer` (Office Viewer Subsystem)  
**Target Files:**
- Core Converter: [`OfficeHtmlConverter.kt`](file:///c:/Disk%20D/Projects/Personal/DocViewer/app/src/main/java/com/example/docviewer/office/OfficeHtmlConverter.kt)
- Viewer Activity: [`OfficeViewerActivity.kt`](file:///c:/Disk%20D/Projects/Personal/DocViewer/app/src/main/java/com/example/docviewer/ui/OfficeViewerActivity.kt)
- Viewer Layout: [`activity_office_viewer.xml`](file:///c:/Disk%20D/Projects/Personal/DocViewer/app/src/main/res/layout/activity_office_viewer.xml)
- Test Suite: [`OfficeHtmlConverterTest.kt`](file:///c:/Disk%20D/Projects/Personal/DocViewer/app/src/test/java/com/example/docviewer/OfficeHtmlConverterTest.kt)

---

## 1. Executive Summary

This document provides a comprehensive technical overview of the Office Viewer subsystem built inside the DocViewer Android application. It documents:
1. The background architecture and runtime flow.
2. The specific parsing and conversion logic for Excel (`.xlsx`, `.xls`), modern Word (`.docx`), and legacy Word (`.doc`).
3. The chronological issues encountered during testing, what solutions were tried, what succeeded, and what inherent friction points remain.
4. An in-depth technical comparison between our current Apache POI-to-HTML conversion pipeline and the client-side `docx-preview` (`docxjs`) library found in `docx-preview-github/docxjs`.
5. Recommendations and architectural options for the next phase.

---

## 2. System Architecture & Runtime Flow

```
+-----------------------------------------------------------------------------+
|                            OfficeViewerActivity                             |
|                                                                             |
|  1. Parses Intent (URI, Document Title, MIME Type)                          |
|  2. UI Shell: Immersive Top Bar, Auto-hiding Controls (3.5s), Mode Pill     |
|  3. Background Coroutine (Dispatchers.IO): Streams File & Calls Converter   |
+-----------------------------------------------------------------------------+
                                       |
                                       v
+-----------------------------------------------------------------------------+
|                             OfficeHtmlConverter                             |
|                                                                             |
|  Input: InputStream + Document Title                                        |
|  FileMagic Inspection: OLE2 (.doc, .xls) vs OOXML (.docx, .xlsx) vs Plain   |
|                                                                             |
|  +----------------------+  +---------------------+  +---------------------+ |
|  |     convertExcel     |  |     convertDocx     |  |     convertDoc      | |
|  | Apache POI XSSF/HSSF |  |   Apache POI XWPF   |  |   Apache POI HWPF   | |
|  +----------------------+  +---------------------+  +---------------------+ |
+-----------------------------------------------------------------------------+
                                       |
                                       v
+-----------------------------------------------------------------------------+
|                          HTML/CSS Document Output                           |
|                                                                             |
|  - Viewport Meta: width=850 (Page) vs width=device-width (Reading)          |
|  - Embedded BASE_CSS: Dual-mode CSS rules (body.mode-page vs mode-reading)  |
|  - Inlined Base64 Assets: Images (data:image/png;base64,...)                |
|  - JavaScript Bridge: window.setViewMode(mode), selectSheet(index)          |
+-----------------------------------------------------------------------------+
                                       |
                                       v
+-----------------------------------------------------------------------------+
|                         Android WebView Rendering                           |
|                                                                             |
|  - loadDataWithBaseURL("https://localhost/", html, "text/html", "UTF-8", -) |
|  - Settings: loadWithOverviewMode=true, useWideViewPort=true                |
|  - Single-tap gesture detection for immersive toggle                        |
+-----------------------------------------------------------------------------+
```

---

## 3. Detailed Component Breakdown

### 3.1. UI Layer (`OfficeViewerActivity`)
- **Immersive Controls**: Floating top bar (`#D916181D`) and bottom share capsule auto-hide after 3.5 seconds of inactivity. A `GestureDetector` on the WebView intercepts single taps to toggle visibility without interfering with zoom or scrolling.
- **View Mode Toggle**: A dedicated pill button (`bg_mode_pill.xml`) in the top bar displays current mode state:
  - **Page Mode**: Blue icon + "Page" label (`#60A5FA`).
  - **Reading Mode**: Green icon + "Reading" label (`#34D399`).
- **WebView Setup**:
  - `loadWithOverviewMode = true` and `useWideViewPort = true`: Forces WebView to scale wide viewports (850px) to fit mobile screen width on initial load.
  - `loadDataWithBaseURL("https://localhost/", ...)`: Solves the Android security sandbox issue where a `null` base URL blocks remote and cross-origin resource loads.

---

### 3.2. Excel Conversion Pipeline (`convertExcel` & `convertWorkbook`)
*Status: Verified Working & Stable*

- **Library**: Apache POI `WorkbookFactory` (`XSSFWorkbook` for `.xlsx`, `HSSFWorkbook` for `.xls`).
- **Formula Evaluation**:
  - Utilizes `workbook.creationHelper.createFormulaEvaluator()`.
  - When encountering `CellType.FORMULA`, evaluates cached or calculated formula values dynamically using `evaluator.evaluateInCell(cell)`.
  - Formats numbers, dates, currency, and percentages using `DataFormatter(Locale.getDefault())`.
- **Sheet Navigation**:
  - Workbooks with multiple sheets generate tab buttons:
    ```html
    <div class='sheet-tabs'>
      <button class='sheet-tab-btn active' onclick='selectSheet(0)'>Sheet1</button>
      <button class='sheet-tab-btn' onclick='selectSheet(1)'>Sheet2</button>
    </div>
    ```
  - JavaScript toggles `.sheet-view.active` visibility instantaneously with zero reload overhead.
- **Grid Layout**:
  - Renders row numbers (`1, 2, 3...`) and column letters (`A, B, C...`).
  - Merged cells are detected via `sheet.mergedRegions` and mapped to HTML `rowspan` and `colspan`.
  - Background gap fix: `body.excel-body` eliminates the top dark gap, using a clean `#E2E4E8` canvas.

---

### 3.3. Modern Word Pipeline (`convertDocx`)
*Status: Feature-Rich, Approximation-Based*

- **Library**: Apache POI `XWPFDocument`.
- **Paragraphs & Runs**:
  - Extracts text runs (`XWPFRun`) with font size, bold, italic, underline, strike-through, colors, and background highlights.
  - Detects alignment (`LEFT`, `CENTER`, `RIGHT`, `BOTH`).
- **Header & Footer Extraction**:
  - Iterates `document.headerList` and `document.footerList` to render document headers (e.g., University logos, title tables) into `.doc-header` and `.doc-footer`.
- **Lists and Multi-level Numbering**:
  - Parses `numID` and `numIlvl` from paragraph XML.
  - Maintains `listCounters: MutableMap<String, Int>` to compute dynamic counters (`1.`, `a.`, `i.`, `•`).
- **Tables**:
  - Iterates `XWPFTable`, `XWPFTableRow`, and `XWPFTableCell`.
  - Extracts cell background colors (`cell.color`), column widths, and cell borders.
- **Images**:
  - Extracts `run.embeddedPictures` and anchored drawings (`run.ctr.drawingList`).
  - Looks up picture binary data via `document.getPictureDataByID(rId)` and inlines as Base64.

---

### 3.4. Legacy Word Pipeline (`convertDoc`)
*Status: Solved Field Leaks & Embedded Picture Inlining*

- **Library**: Apache POI `HWPFDocument`.
- **The Binary Field Challenge**:
  - Word 97–2003 `.doc` files store hyperlinks and images as dynamic Word fields using ASCII control characters:
    - `\u0013` (Field Begin)
    - `\u0014` (Field Separator)
    - `\u0015` (Field End)
  - In basic extraction, raw field instructions (`HYPERLINK "http..."`, `INCLUDEPICTURE "http..." \* MERGEFORMATINET`) bleed directly into the visible document text.
- **State Machine Solution**:
  - We implemented a character-by-character parser that intercepts field markers:
    - Buffers field instructions between `\u0013` and `\u0014`.
    - Captures field display text between `\u0014` and `\u0015`.
    - Parses `HYPERLINK` to produce clean `<a href="...">text</a>`.
    - Parses `INCLUDEPICTURE` to prefetch and inline images.
- **Embedded Binary Pictures**:
  - Utilizes POI's `PicturesTable`:
    ```kotlin
    if (picTable.hasPicture(cr)) {
        val pic = picTable.extractPicture(cr, true)
        val b64 = Base64.getEncoder().encodeToString(pic.content)
        val mime = pic.mimeType ?: "image/png"
        target.append("<img class='doc-image' src='data:$mime;base64,$b64' alt='' />")
    }
    ```
  - Extracts all embedded binary pictures directly from the document stream.

---

## 4. Problems Faced During Testing, Experiments & Results

| Problem | Root Cause Identified | Experiment / Solution Attempted | Result / Current Status |
| :--- | :--- | :--- | :--- |
| **1. Leaking Field Codes (`MERGEFORMAT`)** | HWPF stores field definitions inside regular run text. | Built a character-by-character state machine tracking `\u0013`, `\u0014`, `\u0015`. | **Solved**: Clean text output; unit test verifies 0 leaked field codes. |
| **2. Images Showing Broken Placeholder `[Image]`** | (a) Remote `INCLUDEPICTURE` URLs were output as `<img src='http...'>` while WebView had a `null` base URL sandbox.<br>(b) Remote host (`javatpoint`) DNS was offline.<br>(c) `alt='Image'` caused WebView to draw the broken icon + text. | (a) Changed WebView base URL to `"https://localhost/"`.<br>(b) Implemented `resolveImageUrl()` to prefetch and Base64 inline images.<br>(c) Suppressed broken placeholders with `alt=''` and `onerror="this.style.display='none'"`. | **Solved in code**: Base64 inlining eliminates WebView network dependencies. |
| **3. Unprocessed Code Blocks Spaced Out** | In `.doc` files, every XML tag and Java line is an individual `Paragraph`. Standard paragraph margins (12-14pt) separated lines with large vertical gaps. | (a) Created an extensive `isCodeLike()` detector covering XML tags, Android attributes (`android:`, `xmlns:`), Java keywords, and statement terminators.<br>(b) Styled `<p class='doc-code-line'>` with `margin: 0 !important;`, light background `#F1F5F9`, and left blue border `#3B82F6`. | **Solved**: Adjacent code lines collapse into single continuous IDE-style blocks. |
| **4. Page Mode Looked Like Reading Mode** | Reading Mode CSS had a fixed `width: 850px; font-size: 26px;`. Because both modes were 850px wide, toggling did not feel like a distinct mobile reflow view. | (a) Page Mode: 816px A4 card on `#26282E` dark desk, drop shadow, viewport `width=850`.<br>(b) Reading Mode: `width: 100% !important; font-size: 16.5px;`, viewport `width=device-width, initial-scale=1.0`.<br>(c) Dynamic viewport meta switching in JS. | **Solved in code**: Distinct desktop A4 view vs reflowing mobile view. |
| **5. Old Code Running on Physical Device** | In a previous turn, execution was interrupted before `gradlew installDebug` was executed. The connected phone retained the APK built at 15:29:54. | Verified via `adb shell dumpsys package com.example.docviewer` that package update time lagged behind source edits. | **Identified**: Need fresh build deployment. |

---

## 5. Architectural Analysis: Why Our Current Setup Causes Issues

### 5.1. The "Approximation" Barrier of Apache POI
Apache POI is a file format manipulation library, **not a rendering engine**.
- It tells us: *"Here is a paragraph, here is a run with bold text, here is a table."*
- It does **not** compute:
  - Page layout math (e.g., text pagination, line-breaking across pages).
  - Floating image geometry (Word's `wp:anchor` specifies coordinate offsets in EMUs, 1/360,000 cm, with wrapping modes like `square`, `tight`, or `through`).
  - Word styles cascade (styles based on other styles, theme font overrides, default table styles).

When we convert POI structures to HTML, we are essentially **re-inventing a Word layout engine from scratch in Kotlin**:
- We approximate lists with `<div class='doc-list-item'>`.
- We approximate tables with `<table>`.
- We approximate code with `<p class='doc-code-line'>`.
- We approximate page size with fixed CSS widths (`816px`).

Whenever a document uses an advanced Word feature (floating images, multi-column sections, nested table borders, custom tab stops), our approximation inevitably encounters edge-case formatting discrepancies.

---

## 6. Analysis of `docx-preview` (`docxjs`)

In `docx-preview-github/docxjs`, Volodymyr Baydalka took a fundamentally different approach: **Direct OpenXML-to-CSS/HTML Translation**.

### 6.1. How `docxjs` Works
Instead of guessing styles, `docxjs` runs inside the browser/WebView and translates OpenXML structures directly into native browser primitives:
1. **Styles (`styles.xml`)**:
   Reads Word's style hierarchy and generates actual CSS classes in `<style>`:
   ```css
   p.docx_Normal { font-family: 'Calibri'; font-size: 11pt; margin-bottom: 8pt; }
   p.docx_Heading1 { font-family: 'Calibri Light'; font-size: 16pt; color: #2F5496; }
   ```
2. **Page Sections (`w:sectPr`)**:
   Measures `pageSize.width`, `pageSize.height`, and `pageMargins` in points, rendering each page as an independent `<section class="docx">` element with exact margins.
3. **Numbering (`numbering.xml`)**:
   Translates numbering levels into CSS counters (`counter-reset`, `counter-increment`, `::before` content).
4. **Themes (`theme1.xml`)**:
   Converts Word theme colors into CSS variables (`--docx-accent1-color`, etc.).

### 6.2. Why `docxjs` Still Has Flaws (From its Source Code)
Inspection of `docxjs/src/html-renderer.ts` revealed the exact technical causes of its known issues:
1. **Floating Images Colliding with Content**:
   In `html-renderer.ts` line 1010:
   ```typescript
   renderDrawing(elem: OpenXmlElement) {
       var result = this.toHTML(elem, ns.html, "div");
       result.style.display = "inline-block";
       result.style.position = "relative";
       return result;
   }
   ```
   `docxjs` ignores floating text wrap (`wrapSquare`, `wrapTight`). It forces drawings to be `inline-block`. When Word expects text to flow *around* an image, `docxjs` treats it as an inline block, displacing paragraphs or causing overlaps.
2. **Content Colliding with Borders**:
   `section.docx` uses `overflow: hidden; display: flex; flex-flow: column nowrap;`. If a table has fixed column widths wider than the printable area, `docxjs` does not apply `max-width: 100%` or responsive scroll wrappers. The table simply collides with the right border and gets clipped.
3. **No Support for Legacy `.doc`**:
   `docxjs` parses JSZip / OpenXML XML files. It has **zero support** for legacy binary `.doc` files (Word 97–2003 OLE2).

---

## 7. Strategic Options Moving Forward

### Option A: Hybrid Architecture (Recommended)
Use each tool where it is strongest:
1. **For `.docx` (Modern Word)**:
   Integrate `docx-preview.min.js` (75 KB) + `jszip.min.js` into Android `assets/`.
   - Host it inside WebView.
   - Inject a custom CSS overlay to fix `docxjs`'s known flaws:
     - Constrain drawings: `max-width: 100% !important; height: auto !important;`
     - Enable table scrolling: `article { overflow-x: auto; } table { max-width: 100% !important; }`
     - Provide Page Mode vs Reading Mode via `inWrapper` and `ignoreWidth` toggles.
   - *Advantage:* Desktop-identical Word fidelity with minimal custom code.
2. **For `.doc` (Legacy Word)**:
   Keep our optimized Apache POI HWPF converter (with Base64 image extraction, field code stripping, and joined code blocks).
3. **For `.xlsx` / `.xls` (Excel)**:
   Keep our verified Apache POI spreadsheet engine (formula evaluation, sheet tabs, clean grid).

### Option B: Pure Kotlin POI Engine Enhancement
Keep the entire converter in Kotlin:
- Port `docxjs`'s style translation ideas into `convertDocx`: parse `styles.xml` into a `<style>` block rather than hardcoding run styles.
- *Advantage:* No JavaScript dependencies or WebView bridging required for parsing.
- *Disadvantage:* High engineering effort to replicate OpenXML stylesheet cascade and coordinate math.

---

## 8. Verification & Next Steps
1. User review of this architecture document.
2. Decision on whether to proceed with **Option A** (Hybrid with `docx-preview` integration for `.docx`) or **Option B** (Continue refining pure Kotlin POI).
3. Deploy current fixes to physical device for testing.
