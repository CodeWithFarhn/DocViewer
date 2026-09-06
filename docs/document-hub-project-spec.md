# Lightweight Android Document Hub & Viewer — Master Project Specification

**Target device:** Infinix X612B, 2GB RAM, Android 10 (API 29)
**Course context:** Mobile app development semester project
**Core design philosophy:** Zero RAM footprint at idle. Heavy resource use while a document is actively open (RAM, APK size, startup time) is an accepted trade-off in exchange for full rendering fidelity and features. This is a "zero RAM at rest" project, not a "low RAM everywhere" project.

---

## 1. Background & Problem Statement

WPS Office has the ideal mobile document workflow: automatic file discovery across formats, fast multi-format previews, and one-tap sharing. But it holds a heavy resident memory footprint at idle, caused by background push daemons, embedded ad SDKs, and telemetry that never fully release memory even when the app isn't in use. On a 2GB RAM device, this measurably degrades everything else running on the phone.

Existing FOSS alternatives fail differently:
- **OnlyOffice / LibreOffice Viewer / Collabora Office** — heavy web-engine or desktop-port architectures, large storage footprints, sluggish on weak processors.
- **Fossify Suite / Material Files** — lightweight and clean, but lack unified automatic document discovery (forces manual directory navigation) and lack integrated quick-action toolbars.
- **MJ PDF** — good for PDFs only, disconnected from a unified multi-format workflow.

**The gap:** no lightweight option combines WPS's discovery/viewing convenience with a genuine zero-idle-footprint architecture.

---

## 2. Core Objective

Build a native Android app that:
1. Instantly discovers all PDF/DOCX/XLSX/TXT documents on-device without directory crawling.
2. Renders each format with full fidelity while open (not a stripped-down preview).
3. Supports text selection and copy in PDFs, plus freehand pen/eraser annotation (PDF only).
4. Shares documents directly to WhatsApp/WhatsApp Business in one tap.
5. Leaves **no trace in memory** once closed — no services, receivers, alarms, or background work of any kind.

---

## 3. Explicitly Out of Scope

Keep these excluded — they were deliberately cut during design and should not creep back in:

- **Print functionality** — not wanted, dropped entirely.
- **Annotation (pen/eraser) on DOCX/XLSX** — annotation is PDF-only. DOCX/XLSX get read-only viewing (with WebView-native text selection/copy, but no drawing layer).
- **Bookmarks / saved-location markers** — not wanted (clarified early: "marker" meant freehand doodle, not a saved location).
- **Forced process termination via `System.exit()`** — rejected as non-idiomatic. Rely on having zero services/receivers/alarms so Android's own Low Memory Killer reclaims the process naturally.
- **Commercial PDF SDKs** (e.g. Nutrient/PSPDFKit) — excellent text-selection UX, but rejected for cost and to keep the stack open-source.
- **No-code / drag-and-drop app builders** (Thunkable, Kodular, MIT App Inventor) — incompatible with the native PdfRenderer/Pdfium/MediaStore access this project requires.

---

## 4. Feature Requirements

### 4.1 Instant File Discovery
- Query `MediaStore.Files` (never manual filesystem/directory crawling).
- Populate a unified "All Documents" home feed on launch, sorted `DATE_MODIFIED DESC`.
- Filter chips: `All`, `PDF`, `Word`, `Excel`.
- Match documents by **both** MIME type and filename extension — OEM builds (e.g. Infinix's XOS) can categorize file types inconsistently in `MediaStore`.
- Set `android:requestLegacyExternalStorage="true"` for correct behavior on API 29's scoped storage rules.

### 4.2 PDF Viewing, Text Selection & Search
- Render pages via a Pdfium-based engine (see Section 5) into a `RecyclerView` of page bitmaps.
- Support pinch-to-zoom and smooth multi-page scrolling.
- Support **text selection**: drag handles, highlighted selection rectangles, copy-to-clipboard.
- Support **in-document text search** (find next/previous match).
- Use `Bitmap.Config.RGB_565` (not ARGB_8888) for page bitmaps — roughly halves memory with no visible quality loss for text-heavy pages.
- Keep only 3–4 adjacent pages rendered at once; recycle bitmaps via `onViewRecycled()`.

### 4.3 PDF Freehand Annotation (Pen + Eraser)
- Transparent, touch-drawable overlay on top of each rendered page.
- Pen mode: draw `Path` strokes with touch input.
- Eraser mode: remove strokes (hit-test nearest path, or `PorterDuff.Mode.CLEAR`).
- Persist strokes as **normalized PDF-coordinate points** (not screen pixels, not baked into the bitmap) so annotations stay correctly positioned across zoom levels and orientation changes.
- **PDF only** — do not extend this to DOCX/XLSX in this version.

### 4.4 DOCX / XLSX Viewing
- Parse using `poi-on-android` (centic9 fork of Apache POI).
- Convert the parsed document model into styled HTML.
- Render the HTML inside a `WebView` — gives tables, merged cells, alignment, typography, and **native text selection/copy for free**, without a hand-built layout engine.
- Accept known gaps: column autosizing and embedded picture rendering don't work reliably (POI's Android port lacks some `java.awt`-dependent functionality) — treat as "not supported in v1" rather than a blocker.

### 4.5 WPS-Style Bottom Action Bar
- Persistent bottom toolbar inside the viewer.
- **Direct WhatsApp / WhatsApp Business share**: `ACTION_SEND` intent targeted at `com.whatsapp` or `com.whatsapp.w4b` using a `FileProvider` content URI.
- **In-document text search** (see 4.2).
- No print button.

### 4.6 Zero Idle Footprint
- No background services, broadcast receivers, alarms, WorkManager jobs, telemetry, or ad SDKs anywhere in the codebase.
- Correct framing of the goal (more accurate than "guaranteed zero RAM"): *the app must not register or maintain any component whose purpose is to keep the process alive or perform work after the UI is closed. After leaving the app, the process must be fully reclaimable by Android's Low Memory Killer.* Android controls actual process lifetime — the app's job is to give it no reason to hold on.

---

## 5. Finalized Library & Tooling Decisions

| Component | Choice | Rationale | Known Risks |
|---|---|---|---|
| PDF render + text extraction | `io.github.oothp/pdfium-android` | Maintained fork of the now-stale `barteksc/PdfiumAndroid`; targets 16KB page-size alignment for modern Android/Play compatibility; one native engine gives both bitmap rendering and character-position data for selection | JNI memory discipline is critical (see Section 6) |
| PDF text selection / annotation UI | Custom `InteractivePageOverlayView` (no library) | Single overlay view per page, mode-driven (`NONE` / `PEN` / `ERASER` / `TEXT_SELECTION`); no mature open-source library handles both freehand paths and character-level hit-testing over a plain RecyclerView | Fully custom touch logic; coordinate-space transforms must be handled explicitly |
| Annotation persistence | `Room` (Jetpack) | Official, lightweight SQLite wrapper; single small table (document URI, page number, points, color, timestamp); coroutine-based queries avoid hanging threads | None significant if queries are `suspend fun` |
| DOCX/XLSX parsing | `poi-on-android` (centic9 fork) | Most actively maintained Android port of Apache POI, tracking POI 5.2.2 / XMLBeans 5.1.0 | Community fork, not official; missing `java.awt`-dependent features (autosizing, embedded images); triggers multidex + duplicate-class build issues (see Section 6) |
| DOCX/XLSX rendering | `WebView` (native, no dependency) | POI output → generated HTML → WebView; free text selection/copy, correct table/merge/alignment rendering | Coordinate mapping for any future WebView-based annotation would be messy — hence annotation stays PDF-only |
| File discovery | `MediaStore.Files` (native) | Avoids directory crawling; respects scoped storage | OEM MIME-type inconsistencies — match by extension too |
| Sharing | Native `Intent.ACTION_SEND` + `FileProvider` | Zero dependency, standard Android pattern | None significant |
| UI layer | XML layouts + Android Studio Layout Editor + ViewBinding | Matches course curriculum; mature, well-documented | None — deliberate choice |
| IDE / environment | Android Studio (not Google Antigravity) | Provides Logcat, Memory Profiler, Layout Inspector, APK Analyzer — all directly needed for this project's actual risk areas (JNI crashes, PSS benchmarking, dependency conflicts) | Antigravity is a general-purpose agent-first IDE undergoing active architecture changes (2.0 rebuild, May 2026) — not a safe or necessary substitute here |

---

## 6. Known Risks & How to Avoid Them

### 6.1 JNI Memory Leaks (Pdfium) — Highest Native-Code Risk
Every `FPDFText_LoadPage()` call **must** be paired with `FPDFText_CloseTextPage()`. On a 2GB device, leaking native C++ text-page handles across repeated page flings can trigger a SIGSEGV or OOM crash that bypasses the JVM garbage collector entirely — Android Studio's memory tools won't necessarily show this as a normal Java heap leak.
- **Mitigation:** wrap all Pdfium JNI calls behind a single lifecycle-managed wrapper class. Never call FPDFText functions directly from Activity/Fragment/Adapter code.
- Clean up Pdfium page/text handles inside `RecyclerView.Adapter.onViewRecycled()`, not just `onDestroy()`.

### 6.2 Build Conflicts: POI + Multidex + Room
Combining these will fail the build unless configured explicitly:
- `poi-on-android` pulls in POI, XMLBeans, and large XML schema definitions — this pushes past the 65,536 method limit. `multiDexEnabled = true` is mandatory.
- Transitive dependencies (`stax:stax-api`, `org.apache.geronimo.specs:geronimo-stax-api`, older `xml-apis`) cause D8 "duplicate class" errors — must be excluded explicitly.
- POI jars include `META-INF/services/*`, license, and notice files that conflict with Jetpack/Kotlin packaging — must be excluded via `packagingOptions`.

Required `build.gradle` skeleton:
```groovy
android {
    defaultConfig {
        minSdkVersion 29
        targetSdkVersion 29 // or 34+
        multiDexEnabled true
    }
    packagingOptions {
        resources {
            excludes += [
                'META-INF/DEPENDENCIES', 'META-INF/LICENSE', 'META-INF/LICENSE.txt',
                'META-INF/license.txt', 'META-INF/NOTICE', 'META-INF/NOTICE.txt',
                'META-INF/notice.txt', 'META-INF/INDEX.LIST', 'META-INF/*.kotlin_module'
            ]
        }
    }
}

dependencies {
    implementation "androidx.room:room-runtime:2.6.1"
    kapt "androidx.room:room-compiler:2.6.1"
    implementation "androidx.room:room-ktx:2.6.1"
    implementation "androidx.multidex:multidex:2.0.1"

    implementation('com.github.centic9:poi-on-android:5.2.2-1') {
        exclude group: 'stax', module: 'stax-api'
        exclude group: 'xml-apis', module: 'xml-apis'
    }
}
```

### 6.3 Touch-Event Conflicts (Overlay vs. RecyclerView Scroll)
When the page overlay is in `PEN` or `TEXT_SELECTION` mode, the outer RecyclerView will intercept vertical drag gestures as a scroll unless told not to.
- **Mitigation:** call `parent.requestDisallowInterceptTouchEvent(true)` on `ACTION_DOWN` whenever the overlay is in an active (non-`NONE`) mode.

### 6.4 Coordinate-Space Mismatch (The Coordinate Trap)
Pdfium reports text bounds in **PDF points** (origin bottom-left). Android `Canvas` operates in **screen pixels** (origin top-left). Mixing these silently causes selections/strokes to drift out of alignment on zoom or rotation.
- **Mitigation:** write one explicit two-way matrix transform between pixel-space and PDF-point-space. Store all Room-persisted strokes/selections as **normalized coordinates** (ratios of page width/height, or raw PDF points) — never raw screen pixels.

### 6.5 OEM MediaStore Inconsistency
Infinix's XOS (and other OEM Android skins) can categorize non-media file types inconsistently in `MediaStore`.
- **Mitigation:** filter by MIME type **and** filename extension (`LIKE '%.docx'`, etc.) in the same query, not MIME type alone.

### 6.6 Overreliance on `System.exit()` for "Proof" of Zero Footprint
Forcing process death is not idiomatic Android and can produce abrupt, unpolished UX.
- **Mitigation:** trust the architecture (no services/receivers/alarms) to make the process naturally reclaimable, and verify this via **benchmarking**, not by forcing termination.

---

## 7. Architecture Overview

```
                ┌───────────────┐
                │  MediaStore   │
                └───────┬───────┘
                        ▼
                DocumentRepository
                        ▼
                  DocumentItem (list)
                        │
             ┌──────────┼──────────┐
             ▼          ▼          ▼
           PDF         DOCX       XLSX
             │          │          │
             ▼          ▼          ▼
     Pdfium Engine   POI parse → HTML → WebView
             │
             ▼
   RecyclerView of page ViewHolders
   ┌─────────────────────────────────┐
   │ FrameLayout (per page)          │
   │  [ImageView] ← rendered bitmap  │
   │  [InteractivePageOverlayView]   │
   │    modes: NONE / PEN / ERASER / │
   │           TEXT_SELECTION        │
   └─────────────────────────────────┘
             │
             ▼
        Room (annotations, normalized coords)
```

Key architectural principles:
- Home screen doesn't know or care how documents are rendered.
- Viewers don't know or care where documents came from.
- No persistent state duplicating what `MediaStore` already provides — stay close to stateless except for the small annotation table.
- One shared overlay view class handles both text selection and pen annotation via a mode enum, rather than two separate overlay views stacked on each page.

---

## 8. Benchmark Methodology (Do Not Skip)

Don't compare single arbitrary numbers ("WPS = 150MB, mine = 80MB"). Use a repeatable procedure and multiple memory states:

**Procedure:**
1. Reboot device.
2. Wait for system to settle.
3. Record baseline idle memory.
4. Launch WPS, use it briefly, close it, wait 30 seconds, record memory.
5. Repeat identically with this app.
6. Compare.

**Metrics to record** (via `adb shell dumpsys meminfo <package>`):
- PSS (Proportional Set Size) — more meaningful than RSS for attribution.
- Private Dirty / Private Clean.
- Process state (cached-empty vs. active).

**Test states, not just one:**
- **A — Active use:** document open, scrolling, zooming, searching. No meaningful ceiling expected or required.
- **B — Recently closed:** 30 seconds after backing out. This is the primary target state.
- **C — Long idle:** 5–10 minutes after closing. Catches any delayed/leaked work.
- **D — Under system pressure:** other apps open concurrently, confirming Android can reclaim the process normally under real conditions.

**Success criterion:** app's idle-state PSS should approach the baseline cost of an empty Android process — not an arbitrary fixed number like "<50MB."

---

## 9. Build Order (Recommended Sequence)

**Phase 0 — Environment & Risk Validation (before any UI work):**
1. Install Android Studio (latest stable), JDK 17, SDK Platform 29 (+ a newer platform for `targetSdkVersion`).
2. Enable USB debugging on the Infinix X612B; use it as the primary test device (not an emulator) since the entire project is about real device memory behavior.
3. Create a new Kotlin project: min SDK 29, ViewBinding enabled, XML layouts.
4. Add Room + multidex + `poi-on-android` with the exact exclusions/packagingOptions from Section 6.2.
5. Build a throwaway `TestActivity` that instantiates a Room DAO and parses one sample `.docx` and `.xlsx` file, logging results. Run on the real device. Fix any dexing/duplicate-class errors here, cheaply, before building anything else.
6. Separately, add `io.github.oothp/pdfium-android` and build a second throwaway test: open one sample PDF, render page 1 to a bitmap, display in a plain `ImageView`. Confirm no crashes.

**Phase 1 — Core (MVP):**
- `MediaStore` file discovery + filter chips + RecyclerView home screen.
- PDF viewer: paged rendering, zoom, scroll (no selection/annotation yet).
- DOCX/XLSX viewer: POI parse → HTML → WebView.
- WhatsApp share action.
- Verify clean process behavior (no services/receivers) and run the Phase-0-style memory benchmark from Section 8 as a baseline.

**Phase 2 — PDF Text Selection & Search:**
- Implement `InteractivePageOverlayView` with `TEXT_SELECTION` mode.
- Character bounding-box hit-testing, drag handles, copy-to-clipboard.
- In-document search (next/previous match).

**Phase 3 — PDF Freehand Annotation:**
- Add `PEN` / `ERASER` modes to the same overlay view.
- Room table for stroke persistence (normalized coordinates).
- Confirm annotations survive zoom/rotation correctly.

**Phase 4 — Stretch Goals (only if time allows):**
- DOCX/XLSX text selection refinement (largely free via WebView already).
- Any additional formats (e.g. `.txt`) if not already trivially covered.

---

## 10. Open Questions for Ongoing Review

- Confirm `io.github.oothp/pdfium-android` remains actively maintained as development progresses — it's a community fork, not an official Google artifact, so periodically check for newer forks or upstream changes.
- Watch for any changes to Google Play's 16KB page-size alignment enforcement timeline, since this directly affects the choice of Pdfium fork.
- Re-verify multidex/dependency exclusion configuration whenever POI or Room versions are upgraded — these conflicts are version-sensitive.
