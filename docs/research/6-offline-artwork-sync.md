# Audit 6 — Downloads & Offline, Artwork & Performance, Sync & Social

## 1. Verdict

No single version is worth copying wholesale; cherry-pick small, proven pieces and cut >85% of the line count.
For **downloads**, build a ~600–800 line Kotlin manager combining V1's generation/throttled-progress simplicity with V2's durability (SHA-256 before rename, dir `fsync`, inode aliasing checks) and V4's HTTP Range/`If-Range`/re-resolve semantics plus its tiny `offline_asset_refs` SQL idea.
For **artwork**, keep V1's `ArtworkBounds` + `FileArtworkCacheStore` (minus `java.awt`), adopt V2's waiter-counted singleflight, `.accent` sidecar, and pure-math OkLab `palette.rs` (drop Material Color Utilities and desktop `ImageIO`), and keep decoded/compressed image bytes strictly **off** the Kotlin heap (Skia/GPU + Android `Bitmap` + disk).
For **sync & social**, **drop all 46,713 lines** of V4 `connect/`, `social/`, `public_social/`, `sharing/` and the BoringSSL SPAKE2+ prototype: zero UI screens consume them (`main.dart:14` only imports `share_inbox.dart`) and production pairing is disabled.
Only reserve 5 minimal schema rules on day one (opaque IDs, `version` vs `work` split, occurrence-keyed playlist rows, device-local table separation, `updated_at_ms` + tombstones) so backup/sync/handoff remain possible later.

## 2. Comparison Table

| Building block | Best | Why | Runner-up |
|---|---|---|---|
| **HTTP Range / ETag / resume** | V4 `http_range_downloader.dart` | Only one sending `If-Range`, rejecting weak ETags, setting `autoUncompress=false`, handling multi-slice `206`, `416`, and `401/403/410` `needsReResolve`. | V1 `EgressRangeStream.kt` + `EgressRangeDownloadReader.kt` (chunked parallel 512 KiB slices for throttled CDNs like `googlevideo.com`). |
| **Atomic publish & crash recovery** | V2 `downloads.rs` | Persists SHA-256 *before* `rename`, `sync_all`s file and parent dir, verifies size+hash on recovery, refuses symlinks, gates rename with `begin_commit`. | V4 `_tryRecoverJournaledPublication` (same idea, lacks parent-dir `fsync` and runs `flushSync` on Dart event loop). |
| **Deletion safety / aliasing** | V2 `downloads.rs` | Checks active map + DB downloads + local refs using `(dev, ino)` `FileIdentity` (`symlink_metadata`) before unlinking. | V4 `download_storage.dart` (strict containment + no-symlink check, no inode aliasing check). |
| **Re-resolving expired URLs** | V4 `download_manager.dart` | Typed `needsReResolve` on `401/403/410`, bounded `maxUrlReResolves`, clears stale source in loop. | V1 `FileDownloadManager.kt` (re-resolves on retry only because it never caches URLs; buggy resume comparison). |
| **Quotas & multi-rule offline refs** | V4 `policy_schema.dart` + `asset_schema.dart` | Tiny clean SQL: ref-counted `offline_asset_refs`, `origin` (`managed`/`cache`/`imported`), `offline_policy_suppressions` tombstones. | V1 `FileDownloadManager.kt` (per-file 2 GiB cap only; no disk quota). |
| **Android background execution** | V4 `native_background_downloader.dart` (idea) | Only version wired to Android WorkManager (`SystemForegroundService`) via `background_downloader` plugin; strips transport headers. | None (V1 and V2 have no Android background service). |
| **Progress reporting cost** | V1 `FileDownloadManager.kt` | Throttles UI emissions (200 ms or 5% step) and **never** writes progress to disk on hot path. | V2 `downloads.rs` (zero mid-transfer progress reporting at all). |
| **Play-while-downloading** | None | None of V1, V2, or V4 plays an in-progress `.part` file from disk. V1's `prefetch.partial_handoff` is an in-memory streaming head buffer only. | V1 `RemoteStreamPrefetcher.kt` (256 KiB head prefetch for instant next-track start). |
| **Artwork decode bounds & safety** | V1 `ArtworkBounds.kt` | Pure Kotlin, zero platform deps: byte/dim/pixel/aspect-ratio caps, power-of-2 subsampling, SHA-256 key & safe backup URL validators. | V2 `palette.rs` (`Limits` max_alloc 16 MiB, max_dim 8192). |
| **Artwork disk cache & dedup** | V2 `artwork.rs` + V1 `FileArtworkCacheStore.kt` | V2 has waiter-counted, grant-scoped singleflight + `.accent` sidecar + atomic replace. V1 has async startup hydration, bounded coalesced LRU touches, and resized JPEG thumbnails. | V4 `local_artwork_store.dart` (129 lines, magic-byte sniffing, no LRU/quota/dedup). |
| **Dynamic accent extraction** | V2 `palette.rs` | Pure math OkLab/OkLCh 36-bin hue histogram, WCAG 3.0/4.5:1 binary-search clamp, `on_play` ink contrast ≥ 4.5:1, zero external lib. | V1 `ArtworkPalette.kt` (depends on Material Color Utilities `QuantizerCelebi` + `Score`). |
| **Sync / pairing / social** | V4 `identity/portable_library.dart` (ID model only) | Clean work/version/source/occurrence split and frozen description rule; everything else (46.7k lines) has 0 UI screens and disabled pairing. | V1 / V2 / V3 / V5 (none implement sync/social; V5 `core/src/playback/` is playback-only). |

*Not checked:* V3 `vehicoule-blood` internals; V4 `connect/` subdirs `playback/`, `pairing/` (except `pairing_pake.dart` + grep on `pairing_coordinator.dart` + native README), `deferred/`, `annotations/`, `originals/`, `streaming/`, `history/`, `rotation/`, `live/`, `scheduler/` beyond directory/line-count scans.

## 3. Take

| Tag | Item | Source (abs path & lines) | Rough size | Dependencies to cut | Problems found while reading |
|---|---|---|---|---|---|
| **COPY** | `ArtworkBounds` | `~/Documents/vehicoule-v1/app/data/src/commonMain/kotlin/org/vehicoule/data/storage/ArtworkBounds.kt:1-118` | 118 LOC | None (pure Kotlin) | None; add `webp` note if pairing with Skia. |
| **COPY** | `FileArtworkCacheStore` | `~/Documents/vehicoule-v1/app/data/src/jvmCommonMain/kotlin/org/vehicoule/data/storage/FileArtworkCacheStore.kt:1-433` | 433 LOC | `java.awt`/`javax.imageio` encoder (`ArtworkCache.jvm.kt`); `org.vehicoule.net.sha256Hex` (replace w/ small helper) | `inFlight` uses blocking `CountDownLatch.await()` (`:185`), so cancelling one waiter blocks its thread. `loadExistingEntries()` only accepts `.jpg` (`:124`). Add parent-dir `fsync` on publish. |
| **COPY** | `artworkDecodeTargetPx` & `isSafeArtworkModel` | `~/Documents/vehicoule-v1/app/ui/src/commonMain/kotlin/org/vehicoule/ui/design/artwork/MediaArtwork.kt:256-301` | ~45 LOC | Coil3 types (adapt to chosen loader) | Good HiDPI bounds: THUMB 160–256, ALBUM 420–640, POSTER 480–768, PLAYER_DISC 640–1024. |
| **COPY** | `ArtworkPrefetch` index math | `~/Documents/vehicoule-v1/app/ui/src/commonMain/kotlin/org/vehicoule/ui/design/artwork/ArtworkPrefetch.kt:21-33` | 15 LOC | Coil3 | Keep pure range math (`aheadCount = 6`). |
| **PORT** | OkLab accent extractor & WCAG clamper | `~/Developer/vehicoule/crates/vehicoule-core/src/palette.rs:16-290` | ~220 LOC Kotlin | Rust `image` crate (pass pre-downscaled 32×32 ARGB pixels from platform decoder) | Check floating-point rounding matches Rust tests (`#RRGGBB` ±1). |
| **PORT** | Waiter-counted singleflight + `.accent` sidecar | `~/Developer/vehicoule/crates/vehicoule-core/src/artwork.rs:52-134, 240-353, 419-435` | ~120 LOC Kotlin | Tokio `watch`, `Arc<Mutex>`, `GrantToken` (use coroutine `Deferred` + `AtomicInteger` waiter count) | Clears old `.accent` sidecar before replacing image (`:419`). |
| **PORT** | HTTP Range / `If-Range` / multi-slice rules | `~/Developer/new/vehicoule/app/lib/data/downloads/http_range_downloader.dart:194-350, 850-975` | ~200 LOC Kotlin | `dart:io` `HttpClient`, Flutter `TransferCancelToken` (use coroutines + Ktor/OkHttp) | V4 sets `autoUncompress=false` (`:198`) — mandatory on JVM/Android HTTP clients (`Accept-Encoding: identity`)! Avoid V4's synchronous `raf.writeFromSync` + `flushSync` on UI/event loop. |
| **PORT** | Asset ref-counting & policy SQL schema | `~/Developer/new/vehicoule/app/lib/data/downloads/asset_schema.dart:19-50`, `~/Developer/new/vehicoule/app/lib/data/offline_policy/policy_schema.dart:16-81` | ~60 SQL lines | Drift, Dart engine (1.6k LOC) | Keep `offline_assets`, `offline_asset_refs`, `offline_policy_suppressions`, `origin` column. Defer `smart/` and `collections/` engines until needed. |
| **IDEA** | Crash-recoverable finalize + inode aliasing | `~/Developer/vehicoule/crates/vehicoule-core/src/downloads.rs:1786-2133, 2552-2660, 2769-2943` | ~150 LOC Kotlin | Rust/Tokio/`LibraryStore` | V2 requires `record.source_url == params.source_url` (`:1790`) before resuming — too strict when signed CDN URL rotates but strong `ETag` matches. Also add throttled progress callback. |
| **IDEA** | Chunked parallel Range reader (512 KiB slices) | `~/Documents/vehicoule-v1/app/playback/src/jvmCommonMain/kotlin/org/vehicoule/playback/egress/EgressRangeDownloadReader.kt:23-69` | ~180 LOC Kotlin | `Executors.newFixedThreadPool`, V1 `EgressClient` | Only turn on for throttled CDNs returning `206` + known `totalLength`; use coroutines on shared IO pool, not per-download thread pools (native image thread stack cost!). |
| **IDEA** | Portable IDs & 4-level model | `~/Developer/new/vehicoule/app/lib/data/identity/portable_library.dart:1-160`, `~/Developer/new/vehicoule/docs/CONNECT_DESIGN.md:192-215` | Concept only | Drift, workspace/sync tables | Just 5 schema rules now (see §7). |
| **IDEA** | Desktop JVM/memory lessons | `~/Documents/vehicoule-v1/spikes/desktop-perf/RESULTS.md:79-195` | Config only | JBR/AOT flags where inapplicable to GraalVM CE | Key numbers still apply to Skiko/Metal: **`-Dskiko.buffering=DOUBLE` (−14–22 MB)**, **`skiko.gpu.resourceCacheLimit=32M`** (16M/8M caused +43 MB scroll churn!). |

*Note on V1 `FileDownloadManager.kt`:* good ideas (monotonic generation counter `:445`, corrupt-manifest quarantine `:1111-1118`, sanitization with SHA-256 suffix `:1151-1162`, byte ceiling `:595-601`, EOF truncation check `:657-667`), but **do not COPY** its `downloads_manifest.json` approach — the rewrite already has SQLite.

## 4. Drop

- **V4 `app/lib/data/connect/` (40,038 LOC)** — `playback/` (9,439), `pairing/` (9,083), `streaming/` (2,851), `deferred/` (2,705), `originals/` (2,557), `sync/` (2,526), `annotations/` (2,069), `transport/` (1,166), `lan_discovery.dart` (1,019), `live/` (958), `webdav/` (935), `history/` (777), `device_vault.dart` (776), `rotation/` (723), `membership_store.dart` (713), `scheduler/` (467), `media_bridge/` (464), `session/` (284), `enrolled_session.dart` (268), etc. Zero UI screens import it. Pairing stays unconfigured (`packages/vehicoule_pairing/native/README.md:3-8`).
- **V4 `packages/vehicoule_pairing/` (BoringSSL SPAKE2+ C++ prototype)** — explicitly marked *"Prototype only — not activated in production"*; pulls in pinned BoringSSL and allocates **~33 MiB per handshake** for `scrypt(N=32768, r=8, p=1)` (`README.md:92-94`).
- **V4 `social/` (4,181 LOC), `public_social/` (1,014 LOC), `sharing/` (1,480 LOC)** — SQLite staging tables & pure contracts with no transport, no cryptographic identity, no conflict resolution, no discovery backend (`docs/SOCIAL_PUBLIC.md:118-121`), and zero UI. Only `main.dart:14` imports `share_inbox.dart`.
- **V4 `offline_policy/smart/` (1,044 LOC) & `offline_policy/collections/` (766 LOC) & `offline_policy_engine.dart` (1,584 LOC)** — speculative policy engines over multi-universe rules before music downloads even ship.
- **V1 `downloads_manifest.json` persistence** (`FileDownloadManager.kt:1078-1126`) — re-invents a tiny database with quarantine files when SQLite is already mandatory.
- **V1 `ArtworkCache.jvm.kt` (`java.awt` / `javax.imageio`)** — lacks WebP reader (`ArtworkCache.jvm.kt:43-44`) and drags AWT/ImageIO into GraalVM native image. Use Skia/Skiko for desktop decode/resize.
- **V1 `ArtworkPalette.kt` (Material Color Utilities)** — heavier dependency than V2's 220-line pure-math OkLab extractor.
- **V1 `EgressRangeDownloadReader` fixed thread pool** (`:62`) — spawns `parallelChunks` OS threads per active download; use bounded coroutines instead.
- **V2 `downloads.rs` size** (7,617 LOC incl. 4,500 LOC tests) — over-factored around `ActiveDownloadView` generic aliasing/UI page diff hashing for music/video/books combined; take the durability & aliasing *rules*, not the code.
- **V2 `artwork.rs` raw-bytes caching** — stores full unresized remote images instead of thumbnails, bloating disk cache & decode latency.
- **V1 `spikes/desktop-perf` rejected levers** — `G1GC` (+25–32 MB vs SerialGC), `TieredStopAtLevel=1` (3.4–5.4× slower plugin execution), `skiko.gpu.resourceCacheLimit=16M`/`8M` (+43 MB scroll churn), `-Dsun.java2d.metal=false` (+39 MB).

## 5. Bugs and Traps (as Test Cases)

1. **Resume validator mismatch (V1 `DownloadModels.kt:353` + `FileDownloadManager.kt:528-555, 578`):** Start download where resolver returns `revision="cand-1"` and HTTP returns `ETag: "v1"`. Kill after 100 KiB. Restart: manager must send `Range: bytes=102400-` with `If-Range: "v1"` — **not** compare `candidateId` to `ETag` and restart from 0.
2. **Transparent gzip breaks Range/Content-Length (V4 `http_range_downloader.dart:198`):** Serve a gzip-encoded file; client must send `Accept-Encoding: identity` (disable auto-decompression) so `Range` byte offsets and `Content-Length` match raw on-disk bytes.
3. **Per-64 KiB SQLite write storm (V4 `download_models.dart:98-99` + `download_manager.dart:1696-1700`):** Stream 10 MiB in 64 KiB chunks over loopback (<100 ms). Because V4 uses `byteDelta >= 64 KiB || timeDelta >= 250ms` (OR), it executes **~160 DB UPDATEs**. Assert ≤ 2 progress DB writes/s (or 0 mid-transfer; derive progress from `.part` length on crash/pause).
4. **Bitmap pinned in seed LRU cache (V1 `ArtworkSeedExtractor.kt:90` + `ArtworkSeedMemoryCache.kt:9`):** Call `rememberArtworkSeedColor(ArtworkImage.Bitmap(b))` for 64 distinct covers. Keying the LRU map by the `Bitmap` object retains up to 64 full bitmaps in memory. Assert cache key is always a `String` content hash/URI.
5. **WebP embedded artwork silently dropped on desktop (V1 `ArtworkCache.jvm.kt:43-44`):** Import an audio file with WebP cover art on macOS/Linux/Windows. Assert thumbnail decodes cleanly (via Skia/Skiko, not JDK `ImageIO`).
6. **Weak ETag or missing ETag allows corrupt splice (V4 `http_range_downloader.dart:225`):** Resume from 50 KiB with `ETag: W/"abc"` or `null`. Must reset offset to `0` and truncate/overwrite `.part`, never append.
7. **200 OK ignoring Range header appends duplicate bytes (V2 `downloads.rs:1849`, V4 `:258-267`):** Pre-seed 10 KiB `.part`, send `Range: bytes=10240-`, server replies `200 OK`. Must truncate `.part` to 0 and write from byte 0.
8. **Crash between `rename(part, final)` and DB `Completed` commit (V2 `downloads.rs:2097-2118, 2836-2931`, V4 `download_manager.dart:264-296`):** Persist `sha256` + `total_bytes` *before* rename; simulate kill right after rename (`.part` absent, `final` present, DB=`downloading`). On reopen, recovery must verify size+SHA-256 and promote to `completed` without re-downloading.
9. **Cancel/pause racing with finalization move (V1 `FileDownloadManager.kt:700-791`, V2 `downloads.rs:2107`):** Trigger `cancel()` after last byte is written and before/during `rename`. Must neither publish a `completed` file for a cancelled row nor leave an orphan final file; `pause()` must preserve `.part`.
10. **Hardlink / symlink / shared-file deletion (V2 `downloads.rs:2552-2660`):** Two DB rows (or an imported local track) point to the same inode via hardlink/symlink. Removing download A must **not** unlink the file still referenced by B; symlink escaping downloads root must be rejected without following.
11. **Truncated stream or lying server (V1 `FileDownloadManager.kt:595-618, 657-667`, V2 `downloads.rs:2038-2055`):** (a) Server announces `Content-Length: 1000` and EOFs at `900` → must fail, not complete. (b) Server sends > announced length or > hard cap with no length → abort and delete `.part`.
12. **Filename sanitization collision & path traversal (V1 `FileDownloadManager.kt:1151-1162`, V4 `download_storage.dart:134`):** IDs `"a/b"` and `"a_b"` or `"../etc/passwd"` must map to distinct, flat filenames inside the downloads dir (SHA-256 stem avoids collisions outright).
13. **Decompression bomb & stale `.accent` sidecar (V1 `ArtworkBounds.kt:37-64`, V2 `artwork.rs:419`):** 16000×16000 1-bit PNG or extreme 10000×10 strip must be rejected from header before pixel decode. Replacing an image under an existing key must delete the old `.accent` sidecar first.
14. **Singleflight waiter cancellation (V2 `artwork.rs:67-121`):** Two coroutines request the same cover; cancel caller A. Caller B must still succeed; cancel both A and B and the underlying HTTP call must abort.
15. **Corrupt manifest / orphaned `.part` safety (V1 `FileDownloadManager.kt:922-927, 1034, 1046-1067`):** Keep orphan sweep strictly *behind* a healthy SQLite read so a failed migration/open never deletes user audio.
16. **Next-track prefetch competing with foreground tap (V1 `spikes/time-to-sound/RESULTS.md:435-438`):** Start slow 256 KiB prefetch for track B, then tap track C. B's in-flight prefetch must cancel immediately.
17. **Resolving URL expiry mid-download (V4 `native_background_downloader.dart:231-240`, `download_manager.dart:1929`):** Return `401`/`403`/`410` after partial write → re-resolve URL once (bounded), preserve `.part` if strong ETag matches the new response, else restart from 0.
18. **Skia GPU cache starved below 32 MiB (V1 `spikes/desktop-perf/RESULTS.md:97`):** Scroll 500+ covers on 2× Retina with `skiko.gpu.resourceCacheLimit=16M` vs `32M` — verify no texture thrash / +40 MB spike.

## 6. Tests, Fixtures, and Corpora Worth Porting

- **V1 `FileDownloadManagerTest.kt`** (`~/Documents/vehicoule-v1/app/data/src/jvmTest/kotlin/org/vehicoule/data/download/FileDownloadManagerTest.kt`, ~98 KB) — 18+ deterministic concurrency/recovery tests: pause/resume matching/changed revision, cancel/pause during finalization, rapid re-enqueue generation safety, pre-hydration remove, truncated stream, manifest-write-failure retry, fast-link progress throttling.
- **V1 `ArtworkBoundsTest.kt`** (`.../commonTest/.../storage/ArtworkBoundsTest.kt`) — header bombs, extreme aspect ratios, subsampling, traversal/backup key validation.
- **V1 `ArtworkCacheTest.kt`** (`.../jvmTest/.../storage/ArtworkCacheTest.kt`) — concurrent writers, read-ordered LRU eviction, corrupt bytes never published as JPEG, `pngHeaderOnly` bomb fixture, symlink escape, bounded coalesced touches.
- **V2 `downloads.rs` inline tests** (24 tests, `:3120+`) — crash-after-rename offline recovery (`:4011`), ETag mismatch deletes `.part` (`:3398`), `200`-instead-of-`206` clean restart (`:3755`), cancellation after integrity write prevents rename (`:3643`).
- **V2 `offline_page_scale.rs`** (`~/Developer/vehicoule/crates/vehicoule-core/tests/offline_page_scale.rs`, 746 LOC) — 5,000-file offline scale + hardlink/symlink alias protection + zero-network stub.
- **V2 `palette.rs` unit tests** (`:315-370`, 2 tests) — gray/speck/invalid fallback + WCAG contrast assertions across extreme hues.
- **V4 `app/test/downloads/`** — 16 focused files (notably `legacy_collision_recovery_test.dart`, `policy_pause_crash_window_test.dart`, `recovery_network_test.dart`, `recovery_restart_test.dart`, `plugin_authorization_test.dart`, `asset_identity_test.dart`).

## 7. Recommended Minimal Design (Smallest Version First)

### A. Downloads (music v1: ~600–800 LOC pure Kotlin + thin Android/desktop glue)
1. **Tables (SQLite):**
   - `downloads(id TEXT PK, media_id TEXT, plugin_id TEXT, external_id TEXT, final_path TEXT, total_bytes INT, downloaded_bytes INT, etag TEXT, last_modified TEXT, sha256 TEXT, status TEXT, error_code TEXT, updated_at_ms INT)`
   - `offline_asset_refs(download_id TEXT, ref_kind TEXT, ref_id TEXT, PRIMARY KEY(download_id, ref_kind, ref_id))` — reference counting from day one (`pin`, `playlist`, `album`).
   - `offline_suppressions(media_id TEXT PK, reason TEXT, created_at_ms INT)` — manual-delete tombstone so future sync/auto-download rules don't re-fetch.
   - Add `origin TEXT DEFAULT 'managed'` (`managed`/`cache`/`imported`) on offline rows so user originals are never auto-evicted.
2. **Disk layout:** `<data>/downloads/parts/<sha256(id)>.part` and `<data>/downloads/files/<sha256(id)>.<ext>` (same filesystem → atomic POSIX `rename`). Reject symlinks and non-regular files.
3. **Transfer loop:**
   - Resolve URL strictly on demand (never persist signed URLs). Disable auto-decompression (`Accept-Encoding: identity`).
   - Resume only if `.part > 0` **and** strong `ETag` is saved; send `Range: bytes=<len>-` + `If-Range: <etag>` (allow resuming across rotated signed URLs *if* response returns `206` with matching strong `ETag`). On `200`, truncate and restart from 0. On `401/403/410`, re-resolve once (bounded). On `416` or ETag mismatch, drop `.part` and restart once.
   - **Progress:** In-memory `StateFlow` throttled to 200 ms / 5%; **zero** DB writes per chunk (persist only on start, ETag change, pause, fail, finalize, and periodically every ≥5 s or ≥2 MiB).
   - **Finalize:** `fsync(.part)` → persist `sha256` + `total_bytes` in SQLite → check generation/cancel gate → atomic `rename(part, final)` → `fsync(files dir)` → mark `completed` in SQLite.
   - **Startup recovery:** Scan non-terminal rows; if `.part` absent and `final` matches `total_bytes` + `sha256`, mark `completed`; else mark `paused` with `downloaded_bytes = part.length()`.
   - **Deletion:** Check `offline_asset_refs` count == 0, no active job, and no other row / local import shares the `(dev, ino)` (Unix) or canonical path before unlinking.
   - **Quota:** Simple global byte cap (`settings.download_max_bytes`) + free-space guard before enqueueing; evict only `origin='cache'` or unreferenced rows.
   - **Android background:** Start with WorkManager `CoroutineWorker` + foreground notification (`dataSync` type on API 34+) — or evaluate Media3 `DownloadService` only if we decide we need play-while-downloading. Skip background downloads on desktop (process stays open).
   - **Defer:** parallel 512 KiB chunk reader (add only if profiling shows `googlevideo` throttling), play-while-downloading, smart/collection policy engines, video/book renditions.

### B. Artwork & Tiny Kotlin Heap
- **Where image bytes live (strict rule for small Serial GC heap):**
  - **Never** keep full compressed artwork `ByteArray`s or decoded `IntArray`/`BufferedImage` bitmaps in Kotlin heap caches.
  - **Disk:** Resized JPEG/WebP thumbnails (`<cache>/art/<sha256>.jpg` + `.accent` 4-byte sidecar) capped at ~64–128 MiB LRU with async startup hydration and bounded coalesced touch updates. Keep 2 size tiers max (list ~256 px, player ~640–1024 px) — or one 512 px cached thumb + display-sized decode.
  - **Decode & display cache:**
    - **Desktop (GraalVM CE native image + Skiko/Metal):** Decode & resize via **Skia/Skiko native memory** (`Image.makeFromEncoded` / Coil3 with Skiko, zero `java.awt`), display textures inside Skia's off-heap GPU cache (`-Dskiko.gpu.resourceCacheLimit=32M` + `-Dskiko.buffering=DOUBLE`). Note: on macOS 2× Retina, V1 measured ~25 MB double-buffered Skiko Metal swapchain + ~32–72 MB GPU pool outside the Kotlin heap (`spikes/desktop-perf/RESULTS.md:183-185`) — keep those caps!
    - **Android:** `BitmapFactory` subsampling (`inSampleSize` from `ArtworkBounds`) → hardware `Bitmap` (graphic buffer off Java heap on API 26+) in a 16–24 MiB memory cache; never keep software copies in Kotlin.
  - **Dynamic accent extraction:** Downscale once to 32×32 on fetch/import → run ported OkLab `palette.rs` → discard pixel buffer immediately → store 3-byte RGB + `is_fallback` in `<sha256>.accent` sidecar (and tiny `Map<String, Int>` in memory, keyed strictly by SHA-256 `String`).
  - **Singleflight:** Coroutine-based waiter-counted `Deferred` map keyed by `(cacheKey, activationId)`. Cancelling one caller doesn't abort others; cancelling all aborts HTTP fetch.
  - **Memory overhead in Kotlin heap:** ~100–200 KB total (LRU metadata map + accent ints + in-flight map).

### C. Minimal Day-One Data Model Rules for Future Backup / Sync / Handoff (Nothing Else!)
Adopt **only these 5 rules** on day one — write **zero** sync, pairing, journal, WebDAV, or social code now:
1. **Opaque client-generated IDs (UUIDv4/v7 or 128-bit hex)** for `media_items.id`, `collections.id`, `bookmarks.id`, and **never** rely on SQLite `INTEGER AUTOINCREMENT` row IDs as external references.
2. **Occurrence-keyed playlist/collection entries:** `collection_items(entry_id TEXT PK, collection_id, media_id, position, added_at_ms)` so duplicates can be independently moved/deleted (fixes V4 `tables.dart:122` which used `autoincrement()`).
3. **Separate portable vs device-local tables from day one:** Never put `local_path`, SAF URI, macOS bookmark, signed stream URL, download status, or artwork disk path inside `media_items` or `collections` — keep them in `media_sources` / `downloads` / `local_folders`.
4. **Reserve `version` / `work_id` / `slot_key` + `isrc`/`isbn` cleanly:** Attach `playback_progress` to `(media_id, slot_key)` (like V4 `tables.dart:64-79`) and keep nullable standard IDs (`isrc`, later `isbn`/etc.) + `updated_at_ms` (epoch ms) on mutable user tables (`collections`, `collection_items`, `media_items`, `playback_progress`).
5. **Tombstone-friendly deletes for user state:** Either a tiny `deleted_at_ms INT NULL` column on `collections` / `collection_items` / `bookmarks` (filtered by default) or a single generic `tombstones(entity_kind, entity_id, deleted_at_ms)` table, plus never deriving a local device ID from a restored backup (always mint a fresh install ID).

## 8. Open Questions

1. **Android background download stack:** WorkManager `CoroutineWorker` (minimal, ~150 LOC, no play-while-downloading) vs Media3 `DownloadService` (heavier, gives built-in `CacheDataSource` for play-while-downloading + foreground service)?
2. **Desktop image loader:** Coil3 on Compose Desktop (Skiko backend) vs a tiny custom 200-line Skia-backed loader (saves Coil3/Okio/Ktor image-fetch duplication and keeps GraalVM CE native-image reflection config minimal)?
3. **GraalVM CE native image heap:** What is the real baseline RSS/heap of Compose Multiplatform + Skiko + libmpv under GraalVM CE Serial GC (V1 only measured JBR 25 + AOT, `spikes/desktop-perf/RESULTS.md:178-195`)? Specifically: how big is the Skiko/Metal + native image allocation without AWT/JBR if Nucleus hosts natively or via AWT?
4. **Parallel range requests:** needed only if a single stream proves slow. Measure first.
5. **Disk thumbnail format on desktop/Android:** JPEG q85 (smallest code, no alpha needed for album art) vs WebP? Also confirm whether 1 cached size (512 px) is sharp enough for both list rows and the desktop player disc on 2× Retina, or keep 2 tiers (256 px + 640 px).
