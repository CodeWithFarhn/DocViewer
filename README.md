# DocViewer

A lightweight native Android document hub and viewer built around a **zero idle RAM footprint** philosophy. DocViewer discovers and renders PDF, Word, Excel, and text documents without running background services, broadcast receivers, alarms, telemetry, or ad SDKs—allowing Android to cleanly reclaim the process when not in use.

## Current Features

- **Unified Document Hub:** Instant on-device discovery via `MediaStore.Files` (sorted by most recently modified) with quick filter chips (`All`, `PDF`, `Word`, `Excel`).
- **PDF Viewer:** Powered by `pdfium-android` with pinch-to-zoom, smooth multi-page `RecyclerView` scrolling, memory-efficient `RGB_565` page bitmaps, in-document search, text selection/copy, and freehand annotations.
- **Office & Text Viewer:** Parses `.docx`, `.doc`, `.xlsx`, `.xls`, and plain-text files using Apache POI (`XWPF`, `HWPF`, `XSSF`, `HSSF`) into styled HTML rendered inside a `WebView`, supporting native text selection, in-document search, and page/reading viewing modes.
- **One-Tap Sharing:** Share documents directly via Android's `FileProvider` (including quick sharing to WhatsApp / WhatsApp Business).

## What Is Currently Being Worked On

Active development is focused on improving **DOCX layout and pagination fidelity** in [`OfficeHtmlConverter`](app/src/main/java/com/example/docviewer/office/OfficeHtmlConverter.kt), including:

- Style hierarchy cascading (`basedOn` resolution)
- Image deduplication and embedded media handling
- Visual page partitioning (hard page breaks, cached rendering breaks, continuous section breaks)
- Table of Contents (TOC) content controls, page borders, ASCII diagrams, and per-page footers with page numbers

## Future Plans

This project is a work in progress and **will continue to be improved in the future**, with planned work around:

- Richer DOCX/XLSX formatting and layout accuracy
- Faster parsing and rendering performance on low-RAM devices
- UI/UX polish and broader format edge-case handling

## Tech Stack

- **Language:** Kotlin (Java 17 target)
- **Android SDK:** `minSdk 29`, `targetSdk 29`
- **Libraries:** AndroidX (AppCompat, Material, ConstraintLayout, SwipeRefreshLayout, Room + KSP, Coroutines), `pdfium-android`, shaded Apache POI

## Building & Running

You can open the project directly in **Android Studio** (**File → Open** on the repository root) or build from the command line using the Gradle wrapper:

```powershell
# Windows (PowerShell / CMD)
.\gradlew.bat assembleDebug
.\gradlew.bat installDebug
```

```bash
# macOS / Linux
./gradlew assembleDebug
./gradlew installDebug
```
