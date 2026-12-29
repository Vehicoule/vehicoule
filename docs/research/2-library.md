# Audit 2: Library, Data Model, and Local Files

## 1. Verdict

V1 (`vehicoule-v1`) has the cleanest foundation for a Kotlin/Compose rewrite: SQLDelight `.sqm` migrations, truly opaque `MediaId` UUIDs, proper WAL/FK/`busy_timeout` setup, single-row observation patching via `library_revision`, and bounded streaming backup reads. V4 (`new/vehicoule`) contributes the strongest SQLite-level patterns—occurrence-keyed playlists, composite keyset history pagination, `media_fts_keys` for `VACUUM`-safe FTS5, and symlink-aware local root relinking—but exploded to 57 tables (including sync, social, discovery, and offline-policy schemas with no UI at commit `7310815`) and leaked `pluginId` back into `canonicalMediaId`. V2 (`vehicoule`) proves FTS5 diacritic-folded search and fenced folder scan generations, but bloats into a 10,958-line `db.rs` with 31 `OFFSET` queries and `json_each` scans. V3 (`vehicoule-blood`) has sharp pure-domain invariants (bidirectional ref binding, sequence-fenced history, occurrence IDs) trapped inside an unusable single-row blob SQLite schema. V5 (`new/vehicoule-v2`) duplicates V4's data layer without adding a library/storage engine.

## 2. Comparison Table

| Building block | Best | Why | Runner-up |
| --- | --- | --- | --- |
| Internal ID vs provider refs | **V1** | Opaque `vhc_<uuid>` (`Identity.kt:29-43`), partial unique indexes for `LOCAL_FILE` and `CATALOG` (`0.sqm:56,59`), separate `playback_match`. | **V3** (`provider_refs.blood:40-99`: bidirectional `BindConflict`). V4 leaks `pluginId` into PK (`library_repository.dart:18-29`). |
| SQLite schema & migrations | **V1** | SQLDelight `.sqm` (`0.sqm`–`5.sqm`), `verifyMigrations = true` (`data/build.gradle.kts:69-76`), transactional `PRAGMA user_version` (`DatabaseFactory.jvm.kt:70-108`). | **V4** (`database.dart:52-118`, but v10 carries 44 unused tables). V2 has 11 versions + unconditional `CREATE TABLE` (`db.rs:483-489`). |
| User data vs catalog cache | **V3** (concept) | `Library` (saved/favorites/playlists/bookmarks) fully separate from `Catalog`/`Music`/`Metadata`/`ProviderRefs` (`library.blood:25-34`). | **V4** (`catalog_cache.dart:23-29` excludes search/lyrics/streams). All SQL schemas (V1/V2/V4) still put `liked`/`is_favorite` on the metadata row. |
| Playlists (duplicates & ordering) | **V4** | Surrogate `id` PK on `collection_items` (`tables.dart:121-129`), `expectedVersion` OCC, atomic `removeOccurrences`/`moveOccurrence` (`playlist_repository.dart:632-719`). | **V3** (`library.blood:8,20-23`: `PlaylistEntry` serial). V1 uses `(playlist_id, position)` PK and deletes only the first match (`SqlDelightLibrary.kt:1332-1344`). |
| History & stats | **V4** | Composite keyset cursor `(started_at_ms, id) < (?, ?)` + covering index (`database.dart:95-101`, `listening_repository.dart:110-165`), 0.57 ms page 0 at 200k rows. | **V3** (`history.blood:25-70`: monotonic sequence watermark survives `clear()`). V2 uses `OFFSET` (`db.rs:3002`). |
| Full-text search | **V4** | FTS5 `unicode61 remove_diacritics 2` + `media_fts_keys` indirection so `VACUUM` cannot break FTS rowids (`database.dart:61-69,184-193`); 0.35–18.1 ms at 100k tracks. | **V2** (external-content FTS5 + triggers `db.rs:136-161`, unsafe across `VACUUM` if rowid changes). V1 has no FTS. |
| Transactions & observation | **V1** | `ConfinedDatabase` monitor (`DatabaseConfinement.kt:41-63`), `beginWrite()` (`VehicouleQueries.sq:433-434`), `library_revision` witness (`5.sqm:8-75`), `coalescingWrites` (`SqlDelightLibrary.kt:122-130`). | **V4** (Drift `tableUpdates` automatic reactivity). V3 rewrites full blob per edit (124–147 ms cold Android, `MEASURE.md:82-84`). |
| Paging at 10k–100k items | **V4** (history) | Only project with real keyset pagination (`listening_repository.dart:142-149`) and a 100k-track/200k-history benchmark (`REPORT.md`). | **V2** (index-backed artist buckets `db.rs:201-239,586-591`, but 31 `OFFSET` queries). V1 loads full track table into memory (`SqlDelightLibrary.kt:195-204`). |
| Local folders vs single imports | **V2** (state) / **V4** (OS) | V2 models `local_folders`, `local_folder_documents`, `local_individual_imports` + fenced `scan_generation` (`db.rs:537-571,1141-1342`). V4 isolates SAF/bookmark adapters (`PLATFORM_ACCESS_LIMITS.md`). | **V1** (`LocalFileScanner.kt:8-72`: canonical cycle-safe BFS + bounds). V1 has no tracked folder table. |
| Tag reading | **V1** | Pure JVM `jaudiotagger` + `vorbis-java-core` (Opus + `METADATA_BLOCK_PICTURE`) and Android `MediaMetadataRetriever` (`JvmLocalTagReader.kt:28-35`, `AndroidLocalTagReader.kt:20-80`). | **V4** (`audio_metadata_reader` + transient `/proc/self/fd/<fd>` SAF reader, `android_saf_metadata_reader.dart:1-40`). |
| Moved/missing files & relinking | **V4** | Symlink-aware transactional `migrateRoot`, refuses ambiguous/colliding/non-`file://` schemes, preserves IDs & user state (`local_relink_service.dart:12-100`). | **V1** (`updateLocalFileRef` + ownership check `SqlDelightLibrary.kt:1264-1279`, `LocalFileAvailability.kt:30-81`). |
| Backup & restore | **V1** (safety) / **V4** (policy) | V1 has bounded UTF-8 stream reader (`BackupReader.kt:14-62`), pre-restore snapshot, URI/catalog merge, trust-key exclusion (`LibraryBackup.kt:242-346`). V4 adds URI/secret sanitizer & opt-in merge/replace modes (`backup/README.md`). | **V2** (single JSON doc capped at 32 MiB, `db.rs:29,3409-3481`, no streaming or pre-restore snapshot). |

## 3. Take

| Tag | Item | Source path & size | Deps to cut | Problems found while reading |
| --- | --- | --- | --- | --- |
| **COPY** | `MediaId`, `Universe`, `ProviderRef` | `~/Documents/vehicoule-v1/app/core/src/commonMain/kotlin/org/vehicoule/core/model/Identity.kt` (83 L) | None | Clean; add `role`/enum check and keep `LocalFile` metadata nullable. |
| **COPY** | `ConfinedDatabase` monitor pattern | `~/Documents/vehicoule-v1/app/data/src/jvmCommonMain/kotlin/org/vehicoule/data/DatabaseConfinement.kt` (63 L) | None | Needed only for single-connection `JdbcSqliteDriver`; re-evaluate if desktop switches drivers. |
| **COPY** | Android/JVM DB factory PRAGMAs & tx migration | `~/Documents/vehicoule-v1/app/data/src/androidMain/kotlin/org/vehicoule/data/DatabaseFactory.android.kt` (62 L); `.../jvmMain/kotlin/org/vehicoule/data/DatabaseFactory.jvm.kt` (109 L) | None | Android `onConfigure` queries `PRAGMA busy_timeout` and closes cursor (L32); verify on API 28+. |
| **COPY** | `LocalFileScanner` (cycle-safe bounded BFS) | `~/Documents/vehicoule-v1/app/data/src/jvmCommonMain/kotlin/org/vehicoule/data/importer/LocalFileScanner.kt` (87 L) | None | Uses `java.io.File`; wrap behind a KMP scanner interface for SAF trees. |
| **COPY** | `BackupReader` (bounded strict UTF-8 stream) | `~/Documents/vehicoule-v1/app/data/src/jvmCommonMain/kotlin/org/vehicoule/data/backup/BackupReader.kt` (65+ L) | None | Only reads UTF-8; still pair with streaming JSON decoding above 32 MiB if needed. |
| **COPY** | `JvmLocalTagReader` & `AndroidLocalTagReader` | `~/Documents/vehicoule-v1/app/data/src/jvmMain/kotlin/org/vehicoule/data/importer/JvmLocalTagReader.kt` (303 L); `.../androidMain/.../AndroidLocalTagReader.kt` (351 L) | Drop `vorbis-java` only if `jaudiotagger` gains Opus | In `AndroidLocalTagReader.kt:35-65`, `fis`/`afd` closes before `extractMetadata(retriever)`; keep descriptor open until `extractMetadata` finishes to be safe. Also check GraalVM JNI/reflection metadata for `jaudiotagger`. |
| **PORT** | Keyset history query + `ListeningPolicy` filter | `~/Developer/new/vehicoule/app/lib/data/repositories/listening_repository.dart:58-165` (part of 1,795 L) | Drift, Riverpod | `CROSS JOIN` hack forces index scan order—re-verify with `EXPLAIN QUERY PLAN` on target SQLite versions. |
| **PORT** | `media_fts_keys` + FTS5 query builder | `~/Developer/new/vehicoule/app/lib/data/db/database.dart:61-93,184-193,474-483` (484 L) | Drift | Verify SQLDelight dialect parses `VIRTUAL TABLE ... USING fts5` and `bm25()`. |
| **PORT** | `LocalRelinkService.migrateRoot` | `~/Developer/new/vehicoule/app/lib/data/local_relink/local_relink_service.dart` (1,035 L) | Drift, Flutter | Over-engineered for day one; port only lexical+physical prefix matching, collision refusal, and `file://` restriction. |
| **PORT** | Occurrence-based playlist mutations + OCC | `~/Developer/new/vehicoule/app/lib/data/repositories/playlist_repository.dart:632-725` (1,674 L) | Drift, Riverpod, active-plugin plumbing | Rewrites all trailing `position` ints on delete/move (1.6–2.0 ms for 2k items); keep simple integer positions + sparse gap or single-tx compaction. |
| **PORT** | `LocalTrackDeduplicator` (conservative match) | `~/Developer/new/vehicoule/app/lib/data/local_music/local_track_deduplicator.dart` (571 L) | Flutter foundation | Useful only after streaming + local import both ship; keep conservative version-qualifier guards (`Live`/`Remix`). |
| **PORT** | Backup sanitizer rules (no URIs/secrets/paths) | `~/Developer/new/vehicoule/app/lib/data/backup/backup_sanitizer.dart` (875 L) | Drift | Trim to ~80 L of vendor-agnostic URL/URI/control-char checks. |
| **IDEA** | `library_revision` witness + `coalescingWrites` | `~/Documents/vehicoule-v1/app/data/src/commonMain/sqldelight/org/vehicoule/data/db/5.sqm` (75 L); `SqlDelightLibrary.kt:122-130,173-220` | — | Great for bulk imports; per-row trigger adds write overhead on 100k inserts—consider statement-level bump or disabling/recomputing around bulk import. |
| **IDEA** | Fenced folder scan generations | `~/Developer/vehicoule/crates/vehicoule-core/src/db.rs:537-571,1141-1342` | Rust/rusqlite | `begin_folder_scan` / `touch_folder_document` / `finish_folder_scan` prevents stale/revoked scans from wiping tracked rows. |
| **IDEA** | History sequence watermark | `~/Developer/vehicoule-blood/core/history.blood:25-70` (91 L) | Blood | Monotonic sequence survives `clear()` and recording pause so delayed playback events cannot resurrect cleared history. |
| **IDEA** | Bidirectional unique ref conflict check | `~/Developer/vehicoule-blood/core/provider_refs.blood:40-99` (109 L) | Blood | Enforced cleanly in SQL with two partial unique indexes (`LOCAL_FILE` and `CATALOG`). |
| **IDEA** | Artist index bucket (`title_bucket`) | `~/Developer/vehicoule/crates/vehicoule-core/src/db.rs:201-239` | Rust | Simple `A`–`Z` / `#` column for jump-bar queries without scanning all artists. |

## 4. Drop

- **V3 single-row blob storage** (`vehicoule-blood/storage/checkpoint.blood:143-176`): 12 `TEXT` columns holding serialized domains rewritten wholesale on every favorite toggle (124–147 ms cold on Android emulator at 3.87 MB, `MEASURE.md:82-84`).
- **V4 speculative feature tables (42 of 57 tables/virtual tables)**: No UI screens existed at `git show 7310815` for `connect_schema.dart` (10), `annotation_schema.dart` (2), `history_schema.dart` (3), `exposure_schema.dart` (4), `asset_schema.dart` (2), `policy_schema.dart` (7), `public_social_schema.dart` (7), `social_schema.dart` (6), `collaboration_store.dart` (1), or `dynamic_playlists`. Also drop `media_items.metadata_json` grab-bags and V4's `installed_plugins` sprawl until needed.
- **V4 plugin-scoped PKs & path-derived local IDs**: `canonicalMediaId` (`library_repository.dart:18-29`) encodes `$plugin:$kind:$providerId`; `availableLocalMediaId` (`local_media_id.dart:9-28`) hashes file paths and loops with `\u0000$attempt` on collisions. Use random UUIDs from day one.
- **V2 `db.rs` monolith (10,958 L) & `json_each` artist scans**: `artist_track_match_sql!` (`db.rs:393-436`) scans JSON arrays per query; 31 `OFFSET` queries degrade deep pages; `collections_au_cas` + `collection_items_au_cas` (`db.rs:618-652`) fire `randomblob(16)` updates once per moved row.
- **V1 `playlist_track(playlist_id, position)` PK**: Prevents occurrence-stable editing/moving and makes `removeTrackFromPlaylist` always drop the first duplicate (`SqlDelightLibrary.kt:1332-1344`).
- **V1/V2/V4 mixing `liked`/`is_favorite` into catalog metadata rows**: Separating user flags from re-downloadable metadata eliminates accidental wipe/overwrite during refreshes.
- **V4 `ios_bookmark_folder_access.dart` (1,606 L) & iOS paths**: No iOS target.
- **V5 `vehicoule-v2` C23 core & dual V1/C A/B harness**: `SIMPLIFICATION_AUDIT.md` confirms it duplicates V4's data layer and leaves 21/29 ABI exports unused in production.
- **Kotlin Toolchain build tool**: V1's `spikes/build-tool/RESULTS.md:9-13,178-183` proved it lacks official SQLDelight support and `.sqm` migration verification.

## 5. Bugs and Traps Already Discovered (As Test Cases)

1. **Concurrent JVM SQLite transactions wedge the driver**: Spawn 20 coroutines calling `transactionWithResult` on `Dispatchers.IO` against `JdbcSqliteDriver`. Must never fail with `SQLITE_ERROR: cannot start a transaction within a transaction` (`DatabaseConfinement.kt:14-20`, `ConcurrentTransactionCollisionTest.kt`).
2. **FTS5 rowid invalidated by `VACUUM`**: Insert 50 items, delete 20, run `VACUUM`, then search every remaining title/artist. Every hit must resolve to the exact `media_id` (`database.dart:81-93`).
3. **Unscoped `getTracksByIds` table scan**: Request 2 tracks in a 10k-track DB with 10k `playback_match` rows. Assert statement/row count scales with chunk size, not table size (catches V1 `SqlDelightLibrary.kt:416` calling `selectAllPlaybackMatches()` instead of `selectPlaybackMatchesForMediaIds`).
4. **N+1 local import pre-lookup**: Import 500 already-known local URIs in one batch. Assert `<= 5` lookup queries, not 1,000 (catches V1 `LocalMediaImporter.kt:87-100`).
5. **Duplicate removal targets wrong occurrence**: Create playlist `[A, B, A]`, remove the second `A` by `entry_id`. Result must be `[A, B]` (catches V1 `SqlDelightLibrary.kt:1332-1344`).
6. **Reused old file path transfers user state**: Import `/music/old.mp3`, like it & add to playlist, move to `/music/new.mp3`, put a different file at `/music/old.mp3`, migrate root and rescan. Moved item keeps its ID/like/playlist; new file gets a fresh ID with zero inherited state (`local_media_id.dart:6-27`, `SPEC.md`).
7. **Symlinked root mismatch on macOS**: Seed files stored under `/private/tmp/...`, invoke `migrateRoot("/tmp/...", "/new/...")`. Must match and rewrite to physical path (`local_relink_service.dart:29-33`).
8. **Revoked or failed folder scan wipes tracked files**: Start scan, simulate `revoked=true` or I/O error before finish. `local_folder_file` rows from the prior scan must survive (`db.rs:1327-1333`).
9. **Delayed playback event resurrects cleared history**: Record play seq 1, `clear(seq=2)`, deliver delayed play seq 1. History must stay empty (`history.blood:25-70`).
10. **Backup restore omits `busy_timeout` / leaks trust settings / silently truncates**: Open DB with WAL + FK + `busy_timeout=5000` + `synchronous=NORMAL` (V4 `database.dart:120-121` forgot the last two). Restore payload with unknown trust keys or `> maxBytes`: trust keys untouched, oversized payload fails cleanly without mutating DB (`BackupReader.kt:14-62`, `LibraryBackup.kt:339-342`).
11. **Missing `status = ENDED` causes EOF replay loop**: Persist session at track end, reopen, press Play. Must reload from position `0` (`V1 4.sqm:1-3`).
12. **Android SAF single-file permission lost on restart**: `saf_util 3.3.0` document URIs may lose access after restart; prefer tree grants (`PLATFORM_ACCESS_LIMITS.md:14-18`). Keep descriptor open across `MediaMetadataRetriever` metadata extraction (`AndroidLocalTagReader.kt:35-65`).
13. **Schema version downgrade / empty existing file**: Opening a newer `user_version` or an existing empty DB file must fail loudly instead of silently resetting (`DatabaseFactory.jvm.kt:88-91`, `checkpoint.blood:159`).
14. **Conditional migration skipped/duplicated**: V2 runs `CREATE TABLE IF NOT EXISTS playback_session` unconditionally on every version upgrade (`db.rs:483-489`). Test clean create AND upgrade from every prior version `1..N`.
15. **Stats aggregation blocks UI thread at 200k history rows**: V4's `stats_personal_snapshot_30d` took **709 ms** p50 with `TEMP_B_TREE` (`REPORT.md`). Assert stats run off main thread or read pre-aggregated rollups.

## 6. Tests, Fixtures, or Corpora Worth Porting

- **V1**: `ConcurrentTransactionCollisionTest.kt` (driver confinement proof), `CatalogBatchWriteCostTest.kt` (deterministic statement-count budgets per batch), `SingleRowWriteReadTest.kt` (single-row patch cost & allocation assertions), `BackupRoundTripTest.kt` & `BackupReaderTest.kt` (bounded UTF-8 + restore merge/snapshot), `MigrationTest.kt` (upgrade chain), `LocalMediaImporterBulkReadTest.kt`, `JvmLocalTagReaderTest.kt` (Opus/MP3/FLAC fixtures).
- **V4**: `app/tool/library_benchmark/synthetic_library_generator.dart` (deterministic seeded 10k/100k track + 200k history generator with manifest, `REPORT.md`), `app/test/local_music/synthetic_audio_fixtures.dart` (9.9 KB), `app/test/local_relink/local_relink_test.dart` (75 KB: symlink/collision/ambiguity cases), `app/test/local_music/local_track_deduplicator_test.dart` (10.8 KB), `app/test/backup/` (not fully listed, check sanitizer vectors).
- **V2**: `crates/vehicoule-core/tests/offline_page_scale.rs` (hardlink/symlink alias safety checks on disk).
- **V3**: `core/history_tests.blood` and `core/provider_refs_tests.blood` (compact property assertions for sequence fencing and `BindConflict`).

## 7. Recommended Minimal Design (Music First, Video/Books Ready)

### SQLite Library Choice (Android + GraalVM CE Native Image)
- **Use SQLDelight 2.4.x** (Gradle, `verifyMigrations = true`, `.sqm` migrations, zero reflection in generated Kotlin code, proven in V1).
- **Android**: `app.cash.sqldelight:android-driver` (framework `SupportSQLiteDatabase`). **Verify**: minimum bundled SQLite/FTS5 (`unicode61 remove_diacritics 2`) across target `minSdk` devices—switch to `androidx.sqlite:sqlite-bundled` if any target lacks FTS5 or needed SQLite version.
- **Desktop (Nucleus + GraalVM CE native image)**: `app.cash.sqldelight:sqlite-driver` wraps `org.xerial:sqlite-jdbc` (JNI + bundled SQLite w/ FTS5). **Verify before committing**:
  1. GraalVM CE native-image reachability/JNI metadata for `org.xerial:sqlite-jdbc` and native lib extraction on macOS arm64, Windows, and Linux.
  2. Single-connection confinement via V1's `ConfinedDatabase` monitor (mandatory on `JdbcSqliteDriver`).
  3. SQLDelight `2.4.x` SQLite dialect parsing of `VIRTUAL TABLE ... USING fts5(...)`, `bm25(...)`, `WITHOUT ROWID`, and partial unique indexes (V1 had no FTS5).

### Smallest-First Minimal Architecture
1. **Milestone 1 (Music core)**: The 20 statements below (14 user-data tables incl. optional `bookmark`, plus 5 catalog/cache/FTS/revision tables and 1 FTS5 virtual table) + keyset history + `BackupReader`/JSON v1 export/restore. No sync, no social, no smart offline rules, no dynamic playlists.
2. **Milestone 2 (Video)**: Reuse `media_item`, `media_metadata` (`parent_id` for `series -> season -> episode -> cut`), `playback_progress` (keyed by `(media_id, slot_key)`), and add `bookmark`.
3. **Milestone 3 (Books)**: Reuse the same tables with `playback_progress.locator` (CFI/UTF-8 offset), `page_index`, and `bookmark` (`label`, `locator`, `page_index`).
4. **Connection PRAGMAs on open**: `foreign_keys = ON`, `journal_mode = WAL`, `synchronous = NORMAL`, `busy_timeout = 5000`.
5. **Paging**: Keyset cursors everywhere for >1k rows (`(started_at_ms, id)` for history, `(title_nocase, id)` or `(title_bucket, title_nocase, id)` for library lists); ban `OFFSET` on unbounded lists.
6. **Backup**: Portable JSON containing only **User Data** tables + `origin='local'` metadata needed for missing-file relink; stream-bound reader; pre-restore snapshot; strip URIs/paths/secrets/trust keys; support `merge` (default) and `replaceUserLibrary`.

### Minimal SQL Schema (SQLite 3.38+)

```sql
-- ============================================================================
-- A. USER DATA (portable, backed up; never wiped by catalog/plugin refreshes)
-- ============================================================================

-- Stable opaque anchor across Music, Video, and Books.
-- Generated as UUID (e.g. 'vhc_<uuid>'), never encodes pluginId or file path.
CREATE TABLE media_item (
    id            TEXT    PRIMARY KEY NOT NULL,
    universe      TEXT    NOT NULL CHECK (universe IN ('music', 'video', 'book')),
    kind          TEXT    NOT NULL, -- music: track|album|artist; video: film|series|season|episode|cut; book: book|edition|comic
    is_saved      INTEGER NOT NULL DEFAULT 0 CHECK (is_saved IN (0, 1)),
    saved_at_ms   INTEGER,
    is_liked      INTEGER NOT NULL DEFAULT 0 CHECK (is_liked IN (0, 1)),
    liked_at_ms   INTEGER,
    created_at_ms INTEGER NOT NULL
);
CREATE INDEX idx_media_item_saved ON media_item(universe, kind, saved_at_ms DESC, id) WHERE is_saved = 1;
CREATE INDEX idx_media_item_liked ON media_item(universe, kind, liked_at_ms DESC, id) WHERE is_liked = 1;

-- Bindings from internal media_id to external plugins or local files.
-- Disabling a plugin or moving a file never deletes media_item or user state.
CREATE TABLE provider_ref (
    id               INTEGER PRIMARY KEY AUTOINCREMENT,
    media_id         TEXT    NOT NULL REFERENCES media_item(id) ON DELETE CASCADE,
    role             TEXT    NOT NULL CHECK (role IN ('catalog', 'playback', 'local_file', 'lyrics')),
    plugin_id        TEXT    NOT NULL, -- 'local' for local files
    external_id      TEXT    NOT NULL, -- catalog/playback id, or local URI/path
    pinned_by_user   INTEGER NOT NULL DEFAULT 0 CHECK (pinned_by_user IN (0, 1)),
    is_available     INTEGER NOT NULL DEFAULT 1 CHECK (is_available IN (0, 1)),
    display_name     TEXT,
    size_bytes       INTEGER,
    last_modified_ms INTEGER,
    content_hash     TEXT,
    updated_at_ms    INTEGER NOT NULL,
    UNIQUE (media_id, role, plugin_id, external_id)
);
CREATE INDEX idx_provider_ref_media ON provider_ref(media_id, role);
-- Enforce bidirectional uniqueness where ownership must be exclusive:
CREATE UNIQUE INDEX idx_provider_ref_local_owner
    ON provider_ref(external_id) WHERE role = 'local_file';
CREATE UNIQUE INDEX idx_provider_ref_catalog_owner
    ON provider_ref(plugin_id, external_id) WHERE role = 'catalog';

-- User-accepted or auto-resolved playback match overrides.
-- Separate from provider_ref so resolver churn stays bounded.
CREATE TABLE playback_match (
    media_id      TEXT    NOT NULL REFERENCES media_item(id) ON DELETE CASCADE,
    plugin_id     TEXT    NOT NULL,
    candidate_id  TEXT    NOT NULL,
    score         REAL    NOT NULL,
    decided_by    TEXT    NOT NULL CHECK (decided_by IN ('auto', 'user')),
    matched_at_ms INTEGER NOT NULL,
    PRIMARY KEY (media_id, plugin_id)
) WITHOUT ROWID;

CREATE TABLE rejected_match_candidate (
    media_id       TEXT    NOT NULL REFERENCES media_item(id) ON DELETE CASCADE,
    plugin_id      TEXT    NOT NULL,
    candidate_id   TEXT    NOT NULL,
    rejected_at_ms INTEGER NOT NULL,
    PRIMARY KEY (media_id, plugin_id, candidate_id)
) WITHOUT ROWID;

-- Playlists (music), later watchlists (video) and reading lists (book).
CREATE TABLE collection (
    id            TEXT    PRIMARY KEY NOT NULL,
    universe      TEXT    NOT NULL CHECK (universe IN ('music', 'video', 'book')),
    kind          TEXT    NOT NULL CHECK (kind IN ('playlist', 'watchlist', 'reading_list')),
    title         TEXT    NOT NULL,
    description   TEXT,
    version       INTEGER NOT NULL DEFAULT 1, -- optimistic concurrency check
    created_at_ms INTEGER NOT NULL,
    updated_at_ms INTEGER NOT NULL
);
CREATE INDEX idx_collection_list ON collection(universe, kind, updated_at_ms DESC, id);

-- Occurrence-keyed entries: duplicate tracks have distinct ids and move/delete independently.
CREATE TABLE collection_entry (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    collection_id TEXT    NOT NULL REFERENCES collection(id) ON DELETE CASCADE,
    media_id      TEXT    NOT NULL REFERENCES media_item(id) ON DELETE CASCADE,
    position      INTEGER NOT NULL,
    added_at_ms   INTEGER NOT NULL
);
CREATE INDEX idx_collection_entry_order ON collection_entry(collection_id, position, id);
CREATE INDEX idx_collection_entry_media ON collection_entry(media_id, collection_id);

-- Keyset-paginated play history: (started_at_ms DESC, id DESC).
CREATE TABLE play_history (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    media_id      TEXT    NOT NULL REFERENCES media_item(id) ON DELETE CASCADE,
    started_at_ms INTEGER NOT NULL,
    played_ms     INTEGER NOT NULL DEFAULT 0,
    completed     INTEGER NOT NULL DEFAULT 0 CHECK (completed IN (0, 1))
);
CREATE INDEX idx_play_history_started ON play_history(started_at_ms DESC, id DESC);
CREATE INDEX idx_play_history_media   ON play_history(media_id, started_at_ms, played_ms, completed);

-- Progress for Music, Video cuts, and Book editions.
-- slot_key='default' for music; cut/edition id for video/books.
CREATE TABLE playback_progress (
    media_id      TEXT    NOT NULL REFERENCES media_item(id) ON DELETE CASCADE,
    slot_key      TEXT    NOT NULL DEFAULT 'default',
    position_ms   INTEGER NOT NULL DEFAULT 0,
    duration_ms   INTEGER,
    locator       TEXT,   -- books: EPUB CFI / UTF-8 offset
    page_index    INTEGER, -- books/comics: fixed-page index
    completed     INTEGER NOT NULL DEFAULT 0 CHECK (completed IN (0, 1)),
    updated_at_ms INTEGER NOT NULL,
    PRIMARY KEY (media_id, slot_key)
) WITHOUT ROWID;
CREATE INDEX idx_playback_progress_updated ON playback_progress(updated_at_ms DESC);

-- Optional at M1; enabled for Video (timestamps) and Books (passages/pages).
CREATE TABLE bookmark (
    id            TEXT    PRIMARY KEY NOT NULL,
    media_id      TEXT    NOT NULL REFERENCES media_item(id) ON DELETE CASCADE,
    slot_key      TEXT    NOT NULL DEFAULT 'default',
    label         TEXT,
    locator       TEXT,
    page_index    INTEGER,
    created_at_ms INTEGER NOT NULL
);
CREATE INDEX idx_bookmark_media_slot ON bookmark(media_id, slot_key, created_at_ms DESC);

-- Active playback session & reversible shuffle queue (device-local).
CREATE TABLE playback_session (
    singleton_id    INTEGER PRIMARY KEY CHECK (singleton_id = 1),
    current_index   INTEGER NOT NULL,
    position_ms     INTEGER NOT NULL,
    shuffle_enabled INTEGER NOT NULL CHECK (shuffle_enabled IN (0, 1)),
    repeat_mode     TEXT    NOT NULL CHECK (repeat_mode IN ('off', 'all', 'one')),
    status          TEXT,   -- e.g. 'ended' so next Play restarts from 0
    updated_at_ms   INTEGER NOT NULL
);

CREATE TABLE playback_queue (
    position          INTEGER PRIMARY KEY NOT NULL,
    media_id          TEXT    NOT NULL REFERENCES media_item(id) ON DELETE CASCADE,
    original_position INTEGER NOT NULL
);

-- Tracked local folders (Android SAF tree URIs / macOS bookmarks / direct paths).
-- Separate from individual imports (which only create provider_ref rows).
CREATE TABLE local_folder (
    id              TEXT    PRIMARY KEY NOT NULL,
    universe        TEXT    NOT NULL CHECK (universe IN ('music', 'video', 'book')),
    display_name    TEXT    NOT NULL,
    uri_or_bookmark TEXT    NOT NULL, -- opaque token/URI; never a secret in backups
    scan_generation INTEGER NOT NULL DEFAULT 0,
    active_scan     TEXT,   -- non-null while a scan holds the generation fence
    revoked         INTEGER NOT NULL DEFAULT 0 CHECK (revoked IN (0, 1)),
    failed          INTEGER NOT NULL DEFAULT 0 CHECK (failed IN (0, 1)),
    created_at_ms   INTEGER NOT NULL,
    updated_at_ms   INTEGER NOT NULL
);

CREATE TABLE local_folder_file (
    folder_id     TEXT    NOT NULL REFERENCES local_folder(id) ON DELETE CASCADE,
    document_id   TEXT    NOT NULL, -- relative path or SAF documentId
    media_id      TEXT    REFERENCES media_item(id) ON DELETE SET NULL,
    stamp         TEXT    NOT NULL, -- size:mtime fingerprint to skip unchanged reads
    seen_scan     TEXT    NOT NULL,
    updated_at_ms INTEGER NOT NULL,
    PRIMARY KEY (folder_id, document_id)
) WITHOUT ROWID;
CREATE INDEX idx_local_folder_file_media ON local_folder_file(media_id);

-- App settings & device-local state (e.g. history_last_sequence watermark).
-- Backup exporter uses an explicit key allowlist; trust/bookmark keys stay device-local.
CREATE TABLE app_setting (
    key           TEXT    PRIMARY KEY NOT NULL,
    value         TEXT    NOT NULL,
    updated_at_ms INTEGER NOT NULL
) WITHOUT ROWID;

-- ============================================================================
-- B. CATALOG & RE-DOWNLOADABLE METADATA (refreshable/purgeable without loss)
-- ============================================================================

-- One metadata row per media_item. origin='catalog' rows can be purged or
-- overwritten by plugin refreshes without touching user flags, playlists, or history.
CREATE TABLE media_metadata (
    media_id      TEXT    PRIMARY KEY NOT NULL REFERENCES media_item(id) ON DELETE CASCADE,
    origin        TEXT    NOT NULL CHECK (origin IN ('local', 'catalog', 'user')),
    parent_id     TEXT,   -- music: album id; video: series/season/episode id; book: work id
    title         TEXT    NOT NULL,
    title_bucket  TEXT    NOT NULL DEFAULT '#', -- 'A'-'Z' or '#' for fast artist/album jump bar
    subtitle      TEXT,
    album_title   TEXT,   -- denormalized for single-table track sorting
    track_number  INTEGER,
    disc_number   INTEGER,
    year          INTEGER,
    duration_ms   INTEGER,
    isrc          TEXT,
    explicit      INTEGER CHECK (explicit IN (0, 1)), -- NULL = unknown
    artwork_key   TEXT,   -- cache key or public URL (never signed stream URL)
    updated_at_ms INTEGER NOT NULL
);
CREATE INDEX idx_media_meta_parent ON media_metadata(parent_id, disc_number, track_number, title COLLATE NOCASE, media_id)
    WHERE parent_id IS NOT NULL;
CREATE INDEX idx_media_meta_title  ON media_metadata(title COLLATE NOCASE, media_id);
CREATE INDEX idx_media_meta_bucket ON media_metadata(title_bucket, title COLLATE NOCASE, media_id);
CREATE INDEX idx_media_meta_isrc   ON media_metadata(isrc) WHERE isrc IS NOT NULL;

-- Ordered credits (artists, album artists, authors, directors).
CREATE TABLE media_credit (
    media_id        TEXT    NOT NULL REFERENCES media_item(id) ON DELETE CASCADE,
    role            TEXT    NOT NULL DEFAULT 'artist',
    position        INTEGER NOT NULL,
    name            TEXT    NOT NULL,
    credit_media_id TEXT    REFERENCES media_item(id) ON DELETE SET NULL,
    PRIMARY KEY (media_id, role, position)
) WITHOUT ROWID;
CREATE INDEX idx_media_credit_target ON media_credit(credit_media_id, role) WHERE credit_media_id IS NOT NULL;

-- VACUUM-safe FTS5 index: media_fts_key keeps a stable integer PK decoupled from media_item rowid.
-- Upsert media_fts inside the same transaction as media_metadata/media_credit (like V4 syncFtsForMedia).
CREATE TABLE media_fts_key (
    fts_id   INTEGER PRIMARY KEY AUTOINCREMENT,
    media_id TEXT    NOT NULL UNIQUE REFERENCES media_item(id) ON DELETE CASCADE
);
CREATE TRIGGER trg_media_fts_key_delete AFTER DELETE ON media_fts_key BEGIN
    DELETE FROM media_fts WHERE rowid = OLD.fts_id;
END;

CREATE VIRTUAL TABLE media_fts USING fts5(
    media_id UNINDEXED,
    universe UNINDEXED,
    kind     UNINDEXED,
    title,
    album_title,
    credits_text,
    tokenize = 'unicode61 remove_diacritics 2'
);

-- TTL-bounded public browse cache (Home/Explore/Details only; NEVER search/lyrics/stream URLs).
CREATE TABLE catalog_cache (
    cache_key     TEXT    PRIMARY KEY NOT NULL,
    namespace     TEXT    NOT NULL CHECK (namespace IN ('home', 'explore', 'details')),
    plugin_id     TEXT    NOT NULL,
    payload_json  TEXT    NOT NULL,
    size_bytes    INTEGER NOT NULL,
    expires_at_ms INTEGER NOT NULL,
    updated_at_ms INTEGER NOT NULL
) WITHOUT ROWID;
CREATE INDEX idx_catalog_cache_expires ON catalog_cache(expires_at_ms);
CREATE INDEX idx_catalog_cache_plugin  ON catalog_cache(plugin_id);

-- Cross-connection revision witness for incremental library observers (optional; keep per-table).
CREATE TABLE library_revision (
    scope    TEXT    PRIMARY KEY NOT NULL, -- e.g. 'library', 'collection', 'history'
    revision INTEGER NOT NULL DEFAULT 0
) WITHOUT ROWID;
```

*Note on `media_metadata` vs `media_item`:* Wait—keeping `universe`/`kind` on `media_item` means a query filtering `WHERE universe='music' AND kind='track' ORDER BY title` joins `media_item` and `media_metadata`. At 100k tracks this is fast if indexed properly; benchmark with `synthetic_library_generator` before denormalizing `universe`/`kind` onto `media_metadata`.

## 8. Open Questions

1. **GraalVM CE native image + `sqlite-jdbc`**: Does `org.xerial:sqlite-jdbc` build and run cleanly in a Nucleus + GraalVM CE native image on macOS arm64, Windows, and Linux without fragile runtime temp-dir extraction, or should desktop bind `androidx.sqlite:sqlite-bundled` / a thin `libsqlite3` JNI shim?
2. **Android FTS5 availability**: Do all target `minSdk` Android devices ship SQLite compiled with FTS5 + `unicode61 remove_diacritics 2`, or should Android adopt `androidx.sqlite:sqlite-bundled`?
3. **SQLDelight 2.4.x FTS5 & `WITHOUT ROWID` parsing**: Verify the chosen SQLDelight SQLite dialect compiles `media_fts`, `bm25(media_fts)`, and partial unique indexes cleanly with `verifyMigrations = true`.
4. **macOS sandbox & bookmark storage**: Will the Nucleus/GraalVM desktop build be Mac App Store sandboxed (requiring security-scoped bookmarks stored in `app_setting` / keychain) or unsandboxed direct filesystem?
5. **Pre-aggregated listening stats**: At 200k+ `play_history` rows, V4's live aggregation took 305–709 ms (`REPORT.md`). Is async background aggregation sufficient for Music M1, or should we add a daily/monthly rollup table once stats UI ships?
6. **Streaming backup format**: V1 and V2 both cap JSON backups at 32 MiB (V4 at 50 MiB). Is that ceiling acceptable for 100k-track libraries, or should v1 backup use NDJSON/gzipped streaming from day one?
