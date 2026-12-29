# Audit 7 — Video and Books

## 1. Verdict

1. **Video & books domain models**: take the **IDEA** from V3's tiny typed Blood models (`video_catalog`, `video_tracks`, `books`, `reading`, `bookmarks`, ~650 LOC total), not V4's 56k-LOC Dart stack.
2. **Desktop video (`libmpv`)**: V1's `spikes/m2-desktop` proves fenced GPU-to-Skia zero-CPU-copy playback + ASS works on macOS, but its AWT/`SkiaLayer` reflection and JDK FFM glue break under Nucleus/Tao + GraalVM CE; **port the ring/fence protocol**, rebuild the Skiko/OS surface adapter and bindings (SW fallback first).
3. **Android video**: Media3 + `peerless2012/libass-android` inside `MediaSessionService` (V1 `spikes/m5-checks` Check A), with explicit R8 keep rules and gapless period preloading disabled until upstream resets `AssTrack`.
4. **Books readers & parsers**: **drop V4's hand-rolled EPUB widget renderer, regex CSS sanitizer, and libarchive/subprocess CBR/CB7 stack.** Use **Readium** on Android EPUB, evaluate **KitePDF `0.14+` core+skia** (or PDFium) for PDF, own a small Kotlin **CBZ** pager + `ComicInfo.xml`, and defer CBR/CB7/MOBI or isolate them behind native/JVM libraries — never port V4's 10k-LOC archive/MOBI code.
5. **Music-first scope**: lock only 5 minimal invariants now (polymorphic media kind + slot-keyed progress, canonical IDs separated from file paths, single playback focus/coexistence rule, `libmpv` lockdown options, plugin contract `book`/`video` types); everything else waits for Milestones 8–9.

## 2. Comparison Table

| Building block | Best version | Why | Runner-up |
|---|---|---|---|
| Video catalog model (film/series/season/episode/cut) | **V3** (`core/video_catalog.blood`, 195 LOC) | Typed flat IDs, single `CutOwner`, whole-list atomic validation, explicit ordering | V4 (`local_video_models.dart`, 625 LOC) — string kinds in `metadataJson` |
| Track selection (audio/sub) | **V3** (`core/video_tracks.blood`, 93 LOC) | Load-fenced, separate ID namespaces per kind, keeps surviving selections on refresh | V4 (`video_player_controller.dart`) — mixed embedded/external lists in 2,862-LOC class |
| Music/video coexistence | **V3** (`core/sessions.blood:88-205`) | Explicit rule: video keeps selected music entry, never auto-resumes music on end | V4 (`video_player_controller.dart:1189,2541`) — best-effort callback + optional resume flag |
| Desktop `libmpv` video bridge | **V1** (`spikes/m2-desktop`, 2,803 LOC bridge) | Fenced IOSurface ring, async Metal completion, generational resize drain, auto SW fallback, 0 leaks across 200 cycles | V1 (`spikes/v2-gpui`) — SW-only 720p60 prototype (wrong UI stack: GPUI/Rust) |
| Desktop `libmpv` audio/security lockdown | **V2** (`crates/vehicoule-playback-desktop/src/backend.rs`) | Cleanest `vehicoule://` `mpv_stream_cb` + lockdown options + single-active `SeekQueue` | V1 `app/playback/.../LibMpvPlayer.kt` (not read line-by-line; referenced in `PLAN.md:295,301`) |
| Android ASS subtitles | **V1** (`spikes/m5-checks/check-a-ass`) | Verified on API 37 incl. R8 release APK, seek sync, audio switch, exact `proguard-rules.pro` | None (V4 uses `media_kit` / bundled mpv) |
| PiP aspect ratio clamping + Android channel | **V4** (`video_pip_channel.dart:9-83`, `MainActivity.kt:68-120`) | Pure rational `[42:100, 238:100]` clamping avoids `PictureInPictureParams` ULP rejection | None (macOS `MainFlutterWindow.swift:83-113` is just always-on-top window level) |
| Local video filename parser | **V4** (`local_video_filename_parser.dart`, 937 LOC) | Rich test suite (`local_video_test.dart`) covering years-in-titles, release tags, sidecar sub flags | None |
| Video skip segments (intro/outro) | **V4** (`video_models.dart:68-180`) | Bounded (`maxSegments=32`), strict `(startMs, endMs)` validation, untrusted JSON parsing | None |
| Book work/edition/locator/bookmark model | **V3** (`core/books.blood`, `reading.blood`, `bookmarks.blood`, 218 LOC) | Clean split: `BookWork` vs `Edition`, UTF-8 byte `Passage` vs fixed `Layout+page`, stable `BookmarkId` | V4 (`book_progress_store.dart`, 903 LOC) — shoehorned into music Drift tables |
| EPUB rendering | **None in repos — adopt Readium / KitePDF `0.14+`** | V1 `m5-checks` proves KitePDF `0.13.0` fails Thai/Hangul/vertical-rl; V4 surface drops SVG & flattens tables | V4 (`epub_reader_surface.dart`, 1,974 LOC) — too limited |
| PDF rendering | **V1 spike candidate: KitePDF `core`+`skia` or PDFium** | Zero Compose dep avoids CMP alpha conflict (`m5-checks/RESULTS.md:104,193`); PDFium (`pdfrx` in V4) is battle-tested | V4 (`pdf_document.dart`, 1,362 LOC) — thin Dart wrapper over `pdfrx`/PDFium |
| CBZ + `ComicInfo.xml` + natural sort + img headers | **V4** (`cbz_comic_info.dart`, `cbz_natural_sort.dart`, `cbz_image_header.dart`, 1,033 LOC) | Small, pure, bounded XML/depth/DOCTYPE-rejecting, overflow-free natural sort, magic-byte + pixel limits | V1 `m5-checks` (`07_manga_rtl.cbz`) — KitePDF core test only |
| CBR / CB7 / MOBI | **None worth porting** | V4 CBR/CB7 wrap `libarchive`/CLI tools + `koni_*` Dart libs; MOBI rejects HUFF/CDIC & DRM | V4 tests/adversarial limits only (IDEA) |
| Paginated / Webtoon / RTL manga reader views | **V4** (`paginated_reader_view.dart`, `webtoon_reader_view.dart`, 1,683 LOC) | Clean design ideas: 3-slot spread window, two-sliver centered anchor for webtoon | None |
| Video/Books plugins & contract | **Plugins** (`vehicoule-plugins/contract/contract.d.ts`, `openvideo`, `openbooks`, `opencomics`) | Clean TS contract v1.0, QuickJS-ready (`host.fetch`), strict CC/PD filters, OPDS + IA parsers | None |

Note: V5 (`~/Developer/new/vehicoule-v2`) adds C23 core only for music playback (`core/src/playback/`); `docs/IMPLEMENTATION.md:64` defers video/books to Wave 5. V4 `app/` was not double-counted. Mockups (`~/Developer/new/designs/_work/renders_audit_v11/manifest.json`) define 20 video/books page groups (148 frames across mobile/desktop, Zinc/Graphite, incl. Cinema player, Episodes, Reader typography sheet, Manga overlay) — visual PNGs were not inspected.

## 3. Take

| Item | Mode | Source | Rough size | Dependencies to cut | Problems found while reading |
|---|---|---|---|---|---|
| Video catalog hierarchy (`Film`/`Series`/`Season`/`Episode`/`Cut`) | **IDEA** | `~/Developer/vehicoule-blood/core/video_catalog.blood:1-196` | ~195 LOC | Blood `Set`/`Map`/`from { c }` | No metadata fields (title, year, artwork, cut label) — add in pure Kotlin data classes; atomic whole-list replace is worth preserving |
| Load-fenced track model | **IDEA** | `~/Developer/vehicoule-blood/core/video_tracks.blood:1-94` | ~93 LOC | Blood types | Only stores `id: u64`; add language/label/forced/SDH/external metadata in host/UI layer |
| Music/video session coexistence & per-cut progress | **IDEA** | `~/Developer/vehicoule-blood/core/sessions.blood:16-205` | ~120 LOC subset | Blood JSON codec | `sessions.blood:200-202` **deletes** video progress on natural end instead of setting a `watched` flag (unlike V4 `video_progress_store.dart` / `MUSIC_PILOT.md:38`); choose `watched=true, pos=0` so rewatches stay tracked |
| `libmpv` fenced ring + generational drain + auto SW fallback | **IDEA** | `~/Documents/vehicoule-v1/spikes/m2-desktop/cmp-app/src/main/kotlin/vehicoule/m2/VideoEngine.kt:199-1880` | ~1,880 LOC (shrinks without duplicate telemetry/modes) | `java.lang.foreign` FFM, AWT `ComposeWindow`, `SkikoMetalBridge`, `SwingUtilities` | `VideoEngine.kt:1200-1205` uses a **5s drain deadline** then releases wrappers & sets `consumerShutdownDrained=true` even if `hasAnyActiveReadersLocked()` is still true; `RESULTS.md:339` notes 1 GPU-to-GPU blit/frame (`makeImageSnapshot()`) because Skiko 0.150.2 lacks `GrBackendTextures::MakeMtl` |
| `libmpv` lockdown + single-active `SeekQueue` | **IDEA** | `~/Developer/vehicoule/crates/vehicoule-playback-desktop/src/backend.rs:1-120` | ~120 LOC | Rust/tokio/FFI | V1 `spikes/v2-gpui/RESULTS.md:45` notes trimmed LGPL `libmpv` returns `-5` (`MPV_ERROR_OPTION_NOT_FOUND`) for `ytdl`/`load-scripts`; treat `-5` as satisfied |
| Android `libass-android` ProGuard rules | **COPY** | `~/Documents/vehicoule-v1/spikes/m5-checks/check-a-ass/androidApp/proguard-rules.pro:1-18` | 18 lines | None | Must re-verify on every Media3 bump (`AssMatroskaExtractor` reflects into `MatroskaExtractor.extractorOutput` / `subtitleSample`) |
| `libass-android` Android integration pattern | **PORT** | `~/Documents/vehicoule-v1/spikes/m5-checks/check-a-ass/androidApp/src/main/java/org/vehicoule/spike/ass/MainActivity.kt:38-120` | ~100 LOC | Broadcast test harness, `c2.goldfish.*` deprioritization | Keep `ExoPlayer`+`AssHandler` in `MediaSessionService`, default `OVERLAY_OPEN_GL` with `OVERLAY_CANVAS` fallback; disable `REPEAT_MODE_ALL`/gapless MKV preload |
| PiP rational aspect-ratio clamping | **PORT** | `~/Developer/new/vehicoule/app/lib/data/video/video_pip_channel.dart:9-83` | ~75 LOC | Flutter `MethodChannel` | Pure math; macOS `MainFlutterWindow.swift:83-113` is only floating window level (not true AVKit PiP) |
| Android `PictureInPictureParams` bridge | **COPY** (adapt) | `~/Developer/new/vehicoule/app/android/app/src/main/kotlin/org/vehicoule/vehicoule/MainActivity.kt:68-120` | ~55 LOC | Flutter `MethodChannel`/`AudioServiceActivity` | Uses `FLAG_ACTIVITY_REORDER_TO_FRONT` on exit; verify PiP surface reattach with `MediaSessionService` + `OVERLAY_OPEN_GL` on real hardware |
| Video skip-segment parser + validator | **PORT** | `~/Developer/new/vehicoule/app/lib/data/video/video_models.dart:68-180` | ~110 LOC | Flutter `@immutable` | Clean bounds validation & `maxSegments=32` / `_maxRawEntries=256` cap |
| Local video filename & subtitle sidecar parser | **PORT** | `~/Developer/new/vehicoule/app/lib/data/local_video/local_video_filename_parser.dart:1-937` | ~937 LOC | `package:path`, `flutter/foundation` | Only lines 1-150 read directly; lines 151-937 **not checked** — review regexes for ReDoS and port selectively alongside `local_video_test.dart` |
| Book work/edition/passage/layout/bookmark model | **IDEA** | `~/Developer/vehicoule-blood/core/books.blood:1-102`, `reading.blood:1-48`, `bookmarks.blood:1-71` | ~220 LOC | Blood types | `Passage(section, byte_offset)` requires UTF-8 boundary checks in content adapter (`books.blood:88`); add optional CFI string field if Readium is used on Android |
| `ComicInfo.xml` safe parser | **PORT** | `~/Developer/new/vehicoule/app/lib/data/books/paged/cbz_comic_info.dart:1-357` | ~357 LOC | `package:xml` | Rejects `<!DOCTYPE`/`<!ENTITY`, caps byte size & XML depth before DOM build; use Kotlin pull parser (`XmlPullParser`/Woodstox) with DTD/external entities disabled |
| Natural path sort + parasitic-file filter | **PORT** | `~/Developer/new/vehicoule/app/lib/data/books/paged/cbz_natural_sort.dart:1-211` | ~211 LOC | None | Only lines 1-120 read; overflow-free ASCII digit run comparator + ignores `__MACOSX`, dotfiles, `Thumbs.db` |
| Magic-byte image header & pixel-bomb validator | **PORT** | `~/Developer/new/vehicoule/app/lib/data/books/paged/cbz_image_header.dart:1-467` | ~467 LOC | `flutter/foundation` | Only lines 1-120 read (PNG/JPEG/WebP + EXIF orientation + overflow-safe `width > maxPixels / height`) |
| Safe bounded ZIP reader rules | **IDEA** | `~/Developer/new/vehicoule/app/lib/data/books/epub_zip_archive.dart:1-100` | ~100 LOC spec | `package:archive` | Only header/constructor read; copy the *invariants* (ratio + cumulative bytes + symlink/drive/`..`/encrypted rejection) onto JVM/Kotlin `ZipFile` |
| Paginated 3-slot spread & webtoon centered-anchor concepts | **IDEA** | `~/Developer/new/vehicoule/app/lib/ui/reader/paginated_reader_view.dart:1-100`, `webtoon_reader_view.dart:1-100` | ~200 LOC concept | Flutter widgets/slivers | Compose `HorizontalPager` (RTL via `reverseLayout`) + `LazyColumn` keyed by page index handles this cleanly |
| `openvideo`, `openbooks`, `opencomics` plugins & contract v1.0 | **COPY** | `~/Developer/new/vehicoule-plugins/{contract/contract.d.ts,plugins/{openvideo,openbooks,opencomics}}` | ~4,936 LOC TS | Bun build tooling (target is QuickJS) | Only `index.ts`/`opds.ts` headers + `manifest.json` + `contract.d.ts` read; `parsers.ts`/`client.ts` **not checked** — verify QuickJS compatibility (no `setTimeout` reliance: `opds.ts:143` guards it) and host `fetch` allowlist |

### Deep-Dive: V1 `libmpv` → Compose Bridge on macOS (Nucleus/Tao + GraalVM CE Impact)

**How V1 works** (`~/Documents/vehicoule-v1/spikes/m2-desktop/cmp-app/`):
1. Dedicated producer thread creates a headless **CGL OpenGL 3.2 Core** context (`mac_gl_metal_bridge.m:58-82`) and allocates a 4-slot ring of **BGRA `IOSurface`s** bound to `GL_TEXTURE_RECTANGLE` FBOs (`mac_gl_metal_bridge.m:147-292`).
2. `libmpv` renders via `MPV_RENDER_API_TYPE_OPENGL` into the active slot FBO (`VideoEngine.kt:405,509`), waits on `glFenceSync`+`glClientWaitSync` (or `glFinish`) (`mac_gl_metal_bridge.m:116-145`; `VideoEngine.kt:521`), and atomically publishes `latestSlot` + triggers event-driven redraw (`VideoEngine.kt:529-534`).
3. On Skiko's render pass, `SkikoMetalBridge.kt:135-210` reflects **7 private fields** (`SkiaLayer.redrawerManager` → `redrawer` [`MetalRedrawer`] → `adapter.ptr` [`MTLDevice`], `contextHandler` → `context` [`DirectContext`] & `device` [`MetalDevice*`], `drawLock`, `isDisposed`) and calls ObjC `-queue` via `objc_msgSend` (`mac_gl_metal_bridge.m:345-361`) to extract `id<MTLCommandQueue>`.
4. Wraps the `IOSurface` into a retained `id<MTLTexture>` (`mac_gl_metal_bridge.m:308-331`), wraps it via Skia `BackendRenderTarget.makeMetal` → `Surface.makeFromBackendRenderTarget` → `makeImageSnapshot()` (1 GPU-to-GPU Metal blit per new frame; cached across UI redraws, `VideoEngine.kt:978-1015`), flushes via an isolated **1×1 offscreen anchor Surface** (`VideoEngine.kt:1020-1027`) so Skiko's live `CAMetalDrawable` is untouched, then enqueues a FIFO Metal completion fence (`mac_gl_metal_bridge.m:369-391`) whose callback releases `activeReaders[slot]`.
5. Resizes retire the old `RingGeneration` and free GL/IOSurface/MTL objects only after readers drain (`VideoEngine.kt:618-720`). `closeAsync()` drains on a background executor (`VideoEngine.kt:1170-1280`).
6. Verified on macOS (`RESULTS.md:370-384`): 1080p60 at **27.4% mean CPU** (after dropping 60 Hz polling), 640–644 MB `phys_footprint` (+125 MB warm retention over 200 cycles, 0 leaked IOSurfaces/FDs/MTLTextures), seamless auto-fallback to `SW_FALLBACK`.

**What depends on AWT / Skiko internals / JDK FFM:**
- **AWT**: `findSkiaLayer(window: ComposeWindow)` (`SkikoMetalBridge.kt:3,111-122`), `SwingUtilities.invokeLater` redraw scheduling (`RESULTS.md:384`), and `SkiaLayer` class hierarchy. **100% broken under Nucleus/Tao (no-AWT).**
- **Skiko internals**: all 7 private fields in `SkikoMetalBridge.kt:24-30` + ObjC `MetalDevice -queue` selector (`mac_gl_metal_bridge.m:349`). **High upgrade/breakage risk** on every Skiko bump (and Nucleus/Tao replaces `SkiaLayer`/`MetalRedrawer` with its own Tao loop — **not checked** in repo).
- **JDK FFM (`java.lang.foreign`)**: `MacGlMetalBridgeFfm.kt` + `MpvFfm.kt` use `Linker.nativeLinker()` downcalls and `upcallStub` (`MacGlMetalBridgeFfm.kt:155-162`). **GraalVM CE native-image friction**: FFM downcalls/upcalls require explicit native-image foreign-registration metadata (or replacing with C/JNI shim via Nucleus).

**What changes per platform (honest effort & risk in components, not time):**
- **macOS (Nucleus/Tao + GraalVM CE)** — *Medium-high risk, 4 components*: (1) replace `MpvFfm`/`MacGlMetalBridgeFfm` with a small C/JNI shim (avoids GraalVM FFM edge cases), (2) write a Nucleus/Tao render-context accessor replacing `SkikoMetalBridge` (or request public Skiko/Nucleus hook + `BackendTexture.makeMetal`), (3) keep the IOSurface+CGL ring initially (CGL is deprecated on macOS — long-term component: evaluate `libplacebo`/MoltenVK or native `CAMetalLayer` underlay), (4) ship `SW_FALLBACK` first so video unblocks independently of GPU interop.
- **Windows** — *High risk, 4 new components + HW test matrix*: (1) LGPL `mpv-2.dll` packaging & ABI, (2) D3D11→D3D12 interop (`MPV_RENDER_API_TYPE_D3D11` → `SHARED_NTHANDLE` → `ID3D12Device::OpenSharedHandle` + shared fence → `BackendRenderTarget.makeDirect3D`, per `RESULTS.md:399`), (3) Nucleus/Tao D3D12 device/queue accessor, (4) Intel/AMD/NVIDIA mixed-DPI barcode + resize + 200× teardown test pass.
- **Linux (X11 + Wayland)** — *High risk, 4 new components + driver matrix*: (1) EGL/GBM headless context + DMA-BUF export (`vaapi`/`nvdec` → `EGLImage` → Skiko GL `BackendRenderTarget.makeGL`), (2) Nucleus/Tao GL context accessor, (3) NVIDIA proprietary driver modifier fallback → `SW_FALLBACK` (`RESULTS.md:297,400`), (4) X11/XWayland + native Wayland test pass.

### Books Format & Engine Comparison (Kotlin Multiplatform)

**Real quality & safety verdict on V4's custom code:**
- **EPUB surface** (`epub_reader_surface.dart`, 1,974 LOC): Flutter `ListView` of `Text.rich`/`SelectableText.rich`. **Drops all vector `<svg>`** (`epub_reader_surface.dart:1690-1704`), **flattens `<table>`** into equal-width `Expanded` rows ignoring `colspan`/`rowspan`/borders (`:1706-1759`), has **no vertical-rl**, **no CSS layout/footnotes/math**, and enabling selection breaks inline link taps (`flutter/flutter#50870`, `:28-32`). Verdict: **not shippable as a serious EPUB reader.**
- **EPUB sanitizer** (`epub_sanitizer.dart`, 1,217 LOC): regex-based CSS scrubbing (`:521-555`) strips `@import`/`url()`/`expression` but does **not** parse CSS grammar (vulnerable to escapes/malformed tokens; lacks property allowlist outside `_sanitizeInlineStyle:906-944`). Safe only because V4 never fed it to a WebView — **unsafe to reuse in front of a WebView.**
- **CBR** (`cbr_archive.dart`, 3,856 LOC + `cbr_portable_worker.dart`, 770 LOC + `libarchive_ffi.dart`, 1,405 LOC): only parses **stored (uncompressed)** RAR4/RAR5 directly; compressed RAR shells out to `bsdtar`/`unrar`/`7z` (`cbr_archive.dart:208-218,479`), calls system `libarchive` via FFI, or delegates to `koni_rar` Dart package (`portable_archive.dart:5`). Huge complexity for a format better handled by one sandboxed native library (or dropped).
- **CB7** (`cb7_document.dart`, 1,914 LOC): **does not parse 7z itself** — delegates to `libarchive` FFI or `koni_sevenz` (`portable_archive.dart:6`) plus `CbzZipArchive` if ZIP-in-`.cb7`. Way over-engineered for a thin wrapper.
- **MOBI** (`mobi_parser.dart`, 2,842 LOC): supports uncompressed/PalmDOC LZ77 MOBI + unprotected combo KF8 (prefers MOBI6 stream at `:1256-1262` to avoid `SKEL`/`FRAG`), **rejects DRM and HUFF/CDIC** (`:748,1277-1285`), rewrites HTML via regexes (`:77-112`). Reasonable for simple legacy files, not full KF8/AZW3; poor ROI vs supporting EPUB well.

| Option | Android | Desktop (Nucleus/Tao + GraalVM CE) | Verdict |
|---|---|---|---|
| Port V4 custom parsers/EPUB surface | Poor EPUB fidelity; huge port cost | Same + no `koni_rar`/`koni_sevenz` in Kotlin | **No** (port only CBZ helpers) |
| **Readium `kotlin-toolkit`** (BSD-3, WebView) | Full EPUB 3, CSS, RTL, `vertical-rl`, shaping, TalkBack, CFI | Android-only | **Yes for Android EPUB** (`m5-checks/RESULTS.md:195`) |
| **WebView + `foliate-js`** | Unnecessary (Readium exists) | Heavy/fragile WebView embedding under no-AWT Tao; untested in repos | **Not checked** — fallback if KitePDF `0.14+` stalls |
| **KitePDF `0.13.0` (`compose-viewer`)** | Pulls CMP `1.13.0-alpha02`, `minCompileSdk=37.2`, Thai/Hangul bugs, +118 MB native heap | 757–820 MB footprint, `vertical-rl` clip/punct bugs | **No** (`m5-checks/RESULTS.md:171-176,192`) |
| **KitePDF `0.14+` (`core`+`skia`, no viewer)** | Avoids CMP alpha conflict; pending `minCompileSdk` & `#635–#637` fixes | Cleanest headless desktop EPUB/PDF engine if mem/shaping fixed | **Re-evaluate before Milestone 9** |
| **PDFium** (native) / Android `PdfRenderer` | `PdfRenderer` built-in (limited text/annotations); PDFium full-featured | PDFium via JNI (GraalVM-safe); needs native binary per OS | **Fallback/primary for PDF** |
| **Own CBZ + Kotlin `ZipFile`** | ~200 LOC `HorizontalPager` (RTL) / `LazyColumn` (webtoon) | Same Compose UI | **Yes — own directly** |

## 4. Drop

- **V4 `epub_reader_surface.dart` (1,974 LOC)** — drops SVG, flattens tables, no `vertical-rl`, broken selection+links.
- **V4 `epub_sanitizer.dart` regex CSS scrubber (1,217 LOC)** — unsafe before a WebView; use Readium's sandbox or real CSS/HTML parser.
- **V4 `cbr_archive.dart` / `cbr_portable_worker.dart` / `cb7_document.dart` / `libarchive_ffi.dart` (7,944 LOC)** — massively over-engineered wrappers around `libarchive`/CLI/Dart `koni_*`; defer CBR/CB7 or use one tiny native `libarchive` shim with safe limits.
- **V4 `mobi_parser.dart` (2,842 LOC)** — rejects DRM & HUFF/CDIC, regex-based HTML rewriting; low ROI vs EPUB/CBZ/PDF.
- **V4 `series_library.dart` (2,549 LOC) & `book_progress_store.dart` (903 LOC) schema hacking** — crammed into music Drift tables via `metadataJson` & `seriescat:` prefixes; design real SQLite tables when Milestone 9 starts.
- **V4 `video_player_controller.dart` (2,862 LOC) monolith** — couples `media_kit_video` directly into controller; replace with coordinator + narrow backend interface.
- **V4 `MethodChannel` + `MainFlutterWindow.swift` fake PiP** — only toggles `NSWindow.level = .floating`; build real desktop floating mini-window or platform PiP directly in Nucleus.
- **V1 `SkikoMetalBridge.kt` AWT reflection verbatim** — tied to `ComposeWindow`/`SkiaLayer` and pinned Skiko `0.150.2`.
- **V1 `spikes/v2-gpui` (Rust GPUI)** — wrong stack; keep only the trimmed-LGPL `-5` lesson.
- **V1 `kitepdf-compose-viewer:0.13.0`** — alpha CMP conflict, `minCompileSdk=37.2`, broken Thai/Hangul shaping.
- **V1 `MpvFfm.kt` / `MacGlMetalBridgeFfm.kt` raw JDK FFM** — avoid GraalVM CE native-image foreign-registration pain unless explicitly benchmarked/validated on GraalVM CE first.

## 5. Bugs and Traps (as Test Cases)

1. **R8 strips `libass-android` reflective fields**: Build release APK with R8+shrinker, play MKV with ASS; assert `MatroskaExtractor.extractorOutput` & `subtitleSample` survive and 5 ASS layers render (`m5-checks/RESULTS.md:71,75-77`).
2. **Gapless MKV preload blanks ASS subtitles**: Play two MKVs with `REPEAT_MODE_ALL`/preload sharing one `AssHandler`; assert active episode's subtitles do NOT disappear (`m5-checks/RESULTS.md:78-80`).
3. **Mid-event ASS seek drops active cue**: Seek into the middle of a 10s ASS sign or rotate Activity with player recreation; assert service-owned player avoids re-seek and keeps cue visible (`m5-checks/RESULTS.md:70,81-82`).
4. **Trimmed LGPL `libmpv` returns `-5` on lockdown options**: Set `ytdl=no`, `load-scripts=no`, `access-references=no` on LGPL `libmpv`; assert `MPV_ERROR_OPTION_NOT_FOUND (-5)` is accepted as safe, never aborting startup (`v2-gpui/RESULTS.md:45`).
5. **Stale async video load / audio+subtitle ID collision**: Emit track list where audio track ID `1` == subtitle track ID `1` and fire a stale-load refresh; assert stale events are ignored, IDs stay namespaced, and missing selections reset audio→default / sub→off (`video_tracks.blood:3-93`).
6. **Video finishing must not auto-resume music**: Start music (entry E @ 42s), start video (suspends music), let video reach EOF; assert music entry E stays selected @ 42s and remains **paused** (`sessions.blood:88,189-204`).
7. **Unbounded consumer drain race on GPU close**: Simulate blocked Metal fence >5s during `closeAsync()`; assert IOSurfaces are **never** destroyed while `activeReaders > 0` (fixes `VideoEngine.kt:1200-1205` 5s timeout bug).
8. **Skiko GPU snapshot race / context loss**: Trigger redrawer loss or non-Metal fallback mid-playback; assert engine falls back to `SW_FALLBACK` without crashing or losing playhead (`m2-desktop/RESULTS.md:370`).
9. **Android PiP extreme aspect ratio crash**: Request PiP for `1:4` or `4:1` video or `100000x50000` dims; assert rational is clamped strictly to `[42:100, 238:100]` (`video_pip_channel.dart:6-71`).
10. **Non-Compose `KiteDocViewState.nextPage()` crash**: Call `nextPage()` from `Dispatchers.Main.immediate`; assert no `MonotonicFrameClock` crash (`m5-checks/RESULTS.md:173`).
11. **EPUB shaping / CJK vertical / author `font-size` trap**: Open Thai, Hangul-NFD, and Japanese `vertical-rl` (`html { font-size: 14pt }`) EPUBs and raise font to 18pt; assert no colliding/stretched glyphs, no bottom clipping, vertical punctuation, and page count increases (`m5-checks/RESULTS.md:151-152,174-175`).
12. **Zip/ComicInfo bombs & traversal**: Open archive with `../` entry, symlink, encrypted flag, duplicate NFD/NFC names, cumulative-ratio bomb, or UTF-16 `<!DOCTYPE` `ComicInfo.xml`; assert structured rejection before unbounded allocation (`archive_limits_test.dart`, `cbz_comic_info.dart:42-90`).
13. **Regex CSS sanitizer bypass**: Pass `@\69mport` or unclosed quotes/comments inside CSS to any custom sanitizer; assert external URLs never load (`epub_sanitizer.dart:521-555`).

## 6. Tests, Fixtures and Corpora Worth Porting

- **V1 `m2-desktop` sequence-barcode test**: `~/Documents/vehicoule-v1/spikes/m2-desktop/tools/generate_seq_clip.py` + `SequenceBarcodeVerifier.kt` (187 LOC) — catches tearing, partial writes, and non-monotonic frame handoff at any scaled resolution (`SequenceBarcodeVerifier.kt:13-45`).
- **V1 `m5-checks` CC0 reader corpus (12 files + generator)**: `~/Documents/vehicoule-v1/spikes/m5-checks/check-b-kitepdf/corpus/generate_corpus.py` — covers Moby Dick, tables/CSS grid/footnotes, accessible EPUB3, scrolled flow, Arabic RTL, Japanese `vertical-rl` + ruby, Thai/Hangul-NFD shaping, FXL manga/comic, RTL CBZ + `ComicInfo.xml`, 3-col newspaper PDF, ArXiv PDF.
- **V4 book hardening test specs** (port as JUnit tests, not Dart): `app/test/books/archive_limits_test.dart` (truncation, zip bombs, UTF-16 DOCTYPE, depth cap), `app/test/books/cbr_hardening_test.dart` (NFC/NFD dupes, close races, cumulative budget), `app/test/books/cb7_hardening_test.dart`, `app/test/books/epub_parser_test.dart` (not read in full), `app/test/books/synthetic_epub_fixtures.dart`.
- **V4 video test specs**: `app/test/local_video/local_video_test.dart` (year-in-title cases like `2001 A Space Odyssey (1968)` and `Blade Runner 2049`), `app/test/video/video_skip_and_pip_test.dart`, `app/test/video/video_lifecycle_test.dart` (not read), `app/test/video/video_error_retry_test.dart` (not read).
- **V3 core unit tests**: `~/Developer/vehicoule-blood/core/{video_catalog_tests,video_tracks_tests,video_snapshot_tests,books_tests,books_snapshot_tests}.blood` — tiny invariant specs for atomic ownership, track namespacing, and snapshot rejection.
- **Plugin tests**: `~/Developer/new/vehicoule-plugins/tests/{openvideo,openbooks,opencomics}.test.ts` (not read in full).

## 7. Decisions: Now (Music-First) vs Later

### Take NOW (strict minimum)
1. **Canonical IDs + `media_kind` + slot-keyed progress table**: Key progress by `(media_id, slot_key)` (e.g., `'default'` for music, `cut_id` for video, `edition_id`/`layout_id` for books) with `position_ms`/`locator_json`/`watched` — avoids V4's `metadataJson` hacks and migration pain. Never use file path or provider ID as canonical ID.
2. **Media-agnostic playback focus/coexistence rule**: Reserve a single active session slot so video can later pause music while keeping music's selected entry & position intact and **never** auto-resuming music on video EOF.
3. **Hardened `libmpv` initialization & C/JNI boundary**: Keep desktop `libmpv` locked down (`config=no`, `load-scripts=no`, `access-references=no`, `protocol_whitelist=vehicoule`, tolerate `-5` on LGPL builds) and decide early whether GraalVM CE uses **C/JNI** vs **FFM** (prefer C/JNI so video/PDFium/libarchive fit cleanly).
4. **Plugin contract v1.0 stays universe-aware**: Keep `universes`, `MediaKind`, `book-content`, and host `fetch` allowlist intact in QuickJS host so `openvideo`/`openbooks`/`opencomics` drop in later without breaking v1 plugins.
5. **Local file ownership separated from catalog identity**: Store local paths/SAF URIs/bookmarks in a separate source binding table so cuts, editions, and relinking work cleanly across video & books.

### Wait (do NOT decide or build now)
- Desktop GPU zero-copy video bridge (IOSurface/CGL vs MoltenVK/`CAMetalLayer` vs D3D12 vs DMA-BUF) — design a thin `VideoSurface` interface later; ship SW fallback first in M8.
- KitePDF `0.14+` vs Readium vs PDFium vs `foliate-js` WebView (decide right before M9 after re-testing KitePDF `0.14+`).
- CBR/CB7/MOBI support (decide in M9 whether real demand justifies bundling `libarchive` or dropping them).
- Book series/Kotatsu inbox, auto-download rules, annotations sync/Connect, skip-segment UI, PiP mini-window UX, and `watched` threshold percent tuning.

## 8. Open Questions

1. **Nucleus/Tao render-loop hooks**: Does Nucleus 3.0.4 expose Skiko's `DirectContext`, `MTLDevice`/`MTLCommandQueue`, D3D12 device, or GL context — or a native child view/underlay (`CAMetalLayer`/`HWND`/Wayland subsurface) — without private-field reflection? *(Not checked: Nucleus source is outside audited repos.)*
2. **GraalVM CE native-image + FFM vs JNI**: Does the pinned GraalVM CE version compile `java.lang.foreign` upcalls cleanly (needed by `mpv_render_context_set_update_callback` and Metal completion handlers), or is a ~200-LOC C/JNI bridge mandatory? *(Not checked.)*
3. **KitePDF `0.14+` status**: Did upstream release `0.14+` with `#635–#637` shaping fixes, `vertical-rl` clipping/punctuation, author `font-size` override, `minCompileSdk` fix, and bounded native memory? *(No network; only `0.13.0` spike verified.)*
4. **Desktop EPUB fallback**: If KitePDF `0.14+` still fails shaping/memory, is an embedded WebView (`foliate-js`) acceptable on desktop under Nucleus/Tao, or is WebView memory/packaging too heavy? *(Not checked.)*
5. **Real Android hardware validation for `libass-android`**: Check A only ran on `vehicoule_api37` emulator; physical Adreno/Mali testing (HDR/10-bit HEVC, heavy `\clip`/`\blur` fansub ASS, sidecar fonts, PiP detach/reattach) is still pending (`m5-checks/RESULTS.md:86-92`).
6. **CBR/CB7/MOBI real-world priority**: Are stored/compressed RAR, 7z, and non-DRM MOBI required for v1 of Books, or are EPUB + PDF + CBZ sufficient?
7. **Unchecked files in scope**: V4 `epub_parser.dart`, `book_importer.dart`, `local_video_repository.dart`, `video_source_resolver.dart`, `pdf_png_encoder.dart`, `local_video_filename_parser.dart:151-937`, `cbz_natural_sort.dart:121-211`, `cbz_image_header.dart:121-467`, V1 `app/playback/.../LibMpvPlayer.kt`, plugin `parsers.ts`/`client.ts`, and mockup PNGs were not inspected line-by-line.
