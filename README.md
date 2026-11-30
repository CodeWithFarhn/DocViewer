# DocViewer

**DocViewer** is a native Android document hub and multi-format viewer engineered around a **zero idle RAM footprint** architecture. It provides instant on-device document discovery and full-fidelity viewing for **PDF**, **Word (`.docx`, `.doc`)**, **Excel (`.xlsx`, `.xls`)**, and **plain-text** files—without background services, broadcast receivers, alarms, ad SDKs, or telemetry.

> **Status:** Active development. Core discovery, PDF rendering, and Office-to-HTML conversion are functional, while DOCX layout fidelity and pagination continue to be actively refined.

---

## Table of Contents

- [Design Philosophy](#design-philosophy)
- [Features](#features)
- [Architecture & Technical Overview](#architecture--technical-overview)
- [Project Structure](#project-structure)
- [Tech Stack & Dependencies](#tech-stack--dependencies)
- [Build & Run](#build--run)
- [Known Limitations & Trade-Offs](#known-limitations--trade-offs)
- [Current Work & Roadmap](#current-work--roadmap)
- [Documentation](#documentation)

---

## Design Philosophy

Many mobile office suites maintain resident background processes (push daemons, telemetry, ad SDKs) that consume RAM even when closed. On memory-constrained devices (e.g., 2 GB RAM / Android 10), this degrades overall system responsiveness.

DocViewer follows a **"zero RAM at rest"** model:
- **No persistent background components:** [AndroidManifest.xml](app/src/main/AndroidManifest.xml) registers zero `<service>` or `<receiver>` components and schedules no `WorkManager` or `AlarmManager` jobs.
- **OS-managed process reclamation:** Once the user leaves the app, Android's Low Memory Killer can reclaim the process cleanly without forced `System.exit()` calls.
- **Active-use trade-off:** Memory and CPU are allocated only while a document is actively open in order to preserve rendering fidelity.

---

## Features

### 1. Unified Document Hub (`MainActivity`)
- **Instant Discovery:** Queries `MediaStore.Files` (sorted by `DATE_MODIFIED DESC`) instead of crawling the filesystem recursively.
- **OEM-Resilient Matching:** Matches documents by **both** MIME type and filename extension to handle inconsistent `MediaStore` categorization across OEM Android builds.
- **Category Filtering:** Filter chips for `All`, `PDF`, `Word`, and `Excel`, plus pull-to-refresh (`SwipeRefreshLayout`) and live search.

### 2. PDF Viewer (`PdfViewerActivity`)
- **Native Pdfium Rendering:** Uses `pdfium-android` via [`PdfEngine`](app/src/main/java/com/example/docviewer/pdf/PdfEngine.kt) to render pages into a `RecyclerView` ([`PdfPageAdapter`](app/src/main/java/com/example/docviewer/ui/PdfPageAdapter.kt)).
- **Memory Optimization:** Renders page bitmaps using `Bitmap.Config.RGB_565` (halving per-bitmap memory compared to `ARGB_8888`) and recycles off-screen page bitmaps.
- **Interactive Controls:** Pinch-to-zoom via [`ZoomableRecyclerViewContainer`](app/src/main/java/com/example/docviewer/ui/ZoomableRecyclerViewContainer.kt), in-document text search, text selection/copy, and PDF-only freehand annotation.

### 3. Office & Text Viewer (`OfficeViewerActivity`)
- **Format Detection:** [`OfficeHtmlConverter`](app/src/main/java/com/example/docviewer/office/OfficeHtmlConverter.kt) inspects `FileMagic` headers to dispatch between:
  - **OOXML** (`.docx`, `.xlsx`) via Apache POI `XWPF` / `XSSF`
  - **OLE2 Binary** (`.doc`, `.xls`) via Apache POI `HWPF` / `HSSF`
  - **Plain Text**
- **HTML + WebView Pipeline:** Converts parsed document structures into styled HTML rendered inside an Android `WebView`, providing native text selection/copy, in-document search, and dual viewing modes (**Page Mode** vs. **Reading Mode**) with auto-hiding controls.
- **Advanced DOCX Features:** Supports OpenXML style hierarchy cascading (`basedOn`), theme color resolution (with tint/shade), multi-level list numbering via CSS counters, image deduplication, TOC content controls, page borders, ASCII diagrams, and per-page footers with page numbers.

### 4. Quick Sharing (`ShareHelper`)
- Shares documents via Android's `FileProvider` (`${applicationId}.fileprovider`), including direct one-tap sharing to WhatsApp / WhatsApp Business.

---

## Architecture & Technical Overview

```text
+-------------------------------------------------------------------+
|                         MainActivity                              |
|  MediaStore.Files Query -> Filter Chips (All/PDF/Word/Excel)      |
+---------------------------------+---------------------------------+
                                  |
             +--------------------+--------------------+
             v                                         v
+---------------------------+           +---------------------------+
|     PdfViewerActivity     |           |   OfficeViewerActivity    |
|                           |           |                           |
|  - PdfEngine (Pdfium)     |           |  - Dispatchers.IO stream  |
|  - PdfPageAdapter         |           |  - OfficeHtmlConverter    |
|  - RGB_565 bitmaps        |           |    (FileMagic -> POI)     |
|  - ZoomableRecyclerView   |           |  - Styled HTML -> WebView |
|  - Search & Annotations   |           |  - Page vs Reading Mode   |
+---------------------------+           +---------------------------+
```

---

## Project Structure

```text
DocViewer/
├── app/
│   ├── build.gradle.kts                  # App module Gradle config (compileSdk 37, min/targetSdk 29)
│   ├── libs/
│   │   └── poishadow-all.jar             # Shaded Apache POI runtime for Android
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml       # Permissions, Activities, FileProvider (no services/receivers)
│       │   ├── assets/sample.pdf         # Bundled sample PDF
│       │   ├── keepRules/rules.keep      # ProGuard/R8 keep rules
│       │   ├── java/com/example/docviewer/
│       │   │   ├── DocViewerApp.kt       # Application entry point
│       │   │   ├── MainActivity.kt       # Document hub UI, search, filter chips
│       │   │   ├── data/
│       │   │   │   └── DocumentRepository.kt   # MediaStore.Files querying & filtering
│       │   │   ├── model/
│       │   │   │   └── DocumentItem.kt         # Document metadata model
│       │   │   ├── office/
│       │   │   │   └── OfficeHtmlConverter.kt  # POI (XWPF/HWPF/XSSF/HSSF) -> HTML engine
│       │   │   ├── pdf/
│       │   │   │   └── PdfEngine.kt            # Pdfium wrapper for page rendering & text
│       │   │   ├── ui/
│       │   │   │   ├── DocumentAdapter.kt
│       │   │   │   ├── OfficeViewerActivity.kt
│       │   │   │   ├── PdfPageAdapter.kt
│       │   │   │   ├── PdfViewerActivity.kt
│       │   │   │   └── ZoomableRecyclerViewContainer.kt
│       │   │   ├── util/
│       │   │   │   └── ShareHelper.kt          # FileProvider & WhatsApp share intents
│       │   │   └── test/                       # Internal dev/Room test activities
│       │   └── res/                            # Layouts, drawables, color selectors, themes
│       ├── test/                               # JVM unit tests (OfficeHtmlConverterTest, etc.)
│       └── androidTest/                        # Instrumented tests
├── docs/
│   ├── document-hub-project-spec.md
│   └── office-viewer-architecture-and-findings-report.md
├── gradle/
│   └── libs.versions.toml                # Centralized dependency version catalog
├── build.gradle.kts
├── settings.gradle.kts
└── gradlew / gradlew.bat
```

---

## Tech Stack & Dependencies

| Category | Technology / Version |
| :--- | :--- |
| **Language & JVM** | Kotlin, Java 17 (`sourceCompatibility` / `targetCompatibility`) |
| **Build System** | Android Gradle Plugin `9.4.0`, Gradle Version Catalog (`libs.versions.toml`), KSP `2.2.10-2.0.2` |
| **Android SDK** | `compileSdk` 37, `minSdk` 29 (Android 10), `targetSdk` 29 (with `requestLegacyExternalStorage="true"`) |
| **UI & Architecture** | AndroidX (`appcompat 1.8.0`, `core-ktx 1.19.0`, `activity-ktx 1.8.0`, `constraintlayout 2.1.4`, `swiperefreshlayout 1.1.0`), Material Components `1.14.0`, ViewBinding, Coroutines `1.9.0`, Multidex `2.0.1` |
| **Local Storage** | Room `2.6.1` (`room-runtime`, `room-ktx`, `room-compiler` via KSP) |
| **PDF Engine** | `io.github.oothp:pdfium-android:1.9.5-beta01` |
| **Office Parsing** | Shaded Apache POI (`app/libs/poishadow-all.jar`) |
| **Testing** | JUnit `4.13.2`, AndroidX Test JUnit `1.3.0`, Espresso `3.7.0` |

---

## Build & Run

You can open the project directly in **Android Studio** (**File → Open** on the `DocViewer` root directory) or build via the Gradle wrapper:

```powershell
# Windows (PowerShell / CMD)
.\gradlew.bat assembleDebug          # Build debug APK
.\gradlew.bat assembleRelease        # Build release APK
.\gradlew.bat installDebug           # Build and install on connected device/emulator
.\gradlew.bat testDebugUnitTest      # Run JVM unit tests
```

```bash
# macOS / Linux
./gradlew assembleDebug
./gradlew installDebug
./gradlew testDebugUnitTest
```

---

## Known Limitations & Trade-Offs

- **POI-to-HTML Layout Approximations:** Apache POI parses document structure rather than performing Word's exact page-layout math. Complex features such as floating images (`wp:anchor` EMU positioning with `square`/`tight`/`through` wrapping), multi-column layouts, custom tab stops, and deeply nested table borders may exhibit formatting discrepancies compared to desktop Word.
- **Android AWT Gaps in POI:** Because Android lacks `java.awt`, certain POI features (such as automatic Excel column width sizing and some embedded drawing primitives) are limited or approximated.
- **Scoped Storage Target (`targetSdk 29`):** Currently targets API 29 with `requestLegacyExternalStorage="true"` for broad `MediaStore.Files` access; targeting Android 11+ (`API 30+`) in the future will require `MANAGE_EXTERNAL_STORAGE` or Storage Access Framework (SAF) adjustments.
- **PDF-Only Annotations:** Freehand pen/eraser annotations are supported only in the PDF viewer; Office documents are read-only with native text selection.
- **No Print Support:** Printing is intentionally omitted from scope.
- **Release Optimization Disabled:** `buildTypes.release` currently has `optimization.enable = false` in [app/build.gradle.kts](app/build.gradle.kts).

---

## Current Work & Roadmap

### Currently in Progress
- **DOCX Pagination & Fidelity:** Refining hard page breaks, cached rendering breaks, continuous section breaks, dynamic section dimensions/margins, TOC content controls, page borders, and per-page footers in [`OfficeHtmlConverter`](app/src/main/java/com/example/docviewer/office/OfficeHtmlConverter.kt).

### Planned Future Improvements
- **Higher-Fidelity DOCX Rendering:** Evaluating a hybrid pipeline (e.g., `docx-preview` / `docxjs` inside `WebView` for `.docx` while retaining Apache POI for legacy `.doc` and `.xlsx`/`.xls`) vs. expanding the pure-Kotlin OpenXML CSS translator.
- **Performance & Memory Tuning:** Faster parsing/streaming for large Office files on low-RAM devices.
- **Android Storage Modernization:** Migrating storage permissions to support newer Android target SDKs cleanly.
- **UI/UX & Stability:** Continued edge-case fixes across real-world documents and expanded unit/instrumented test coverage.

---

## Documentation

Additional architectural notes and specifications are available in [`docs/`](docs/):
- [Master Project Specification](docs/document-hub-project-spec.md)
- [Office Viewer Architecture & Findings Report](docs/office-viewer-architecture-and-findings-report.md)
