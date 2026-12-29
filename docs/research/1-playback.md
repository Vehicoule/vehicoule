# Audit 1 — Playback and Queue

**Absolute repo roots for citations below:**
- **V1**: `~/Documents/vehicoule-v1/app/{core/src/commonMain/kotlin/org/vehicoule/core/playback,playback/src/{androidMain/kotlin/org/vehicoule/playback/android,jvmMain/kotlin/org/vehicoule/playback/desktop}}`
- **V2**: `~/Developer/vehicoule/crates/{vehicoule-core/src/playback,vehicoule-playback-desktop/src}`
- **V3**: `~/Developer/vehicoule-blood/{core,docs/migration/audit}`
- **V4**: `~/Developer/new/vehicoule/app/{lib/domain/playback,lib/data/playback,pubspec.yaml}`
- **V5**: `~/Developer/new/vehicoule-v2/{core/src/playback,core/tests/playback,app/lib/data/playback,app/test,docs}`

## 1. Verdict

**Use V5's pure state-machine boundaries as the design blueprint, V1's Kotlin Android/desktop adapters as the copy base, and V4's small feature policies where V1 lacks them.**
Do not copy V1's 3,259-line `PlaybackCoordinator.kt` or V4's 3,505-line `player_controller.dart`: both tangle pure queue/fencing rules with I/O, caches, and timers.
V5 (`core/src/playback/*.h`) has the cleanest decomposition across all five repos: pure, non-allocating `QueueOrder`, `LoadFence`, `ProgressGate`, `StartGate`, and `SourcePolicy`—port those concepts to pure Kotlin.
Keep OS media controls and audio focus as thin host adapters around V1's `VehicouleMediaSessionService` (`IdlePlayer` early-bind swap) and `MacOsMediaControls` (re-checking GraalVM CE native-image FFM support).
Start music-first without crossfade, audio verification, dual-mpv decoders, or Connect sync; add EQ/ReplayGain and sleep timer as small optional modules after core playback passes the trap tests below.

## 2. Comparison Table

| Building block | Best | Why | Runner-up |
|---|---|---|---|
| Queue model (occurrence ID, duplicates) | **V5** (`queue_order.h:1-207`) + **V4** (`queue_engine.dart:57-726`) | Separate `entries` / `original_order` buffers, O(1)/O(n) ops, opaque `u64` occurrence IDs, zero-allocation contract, explicit storage hydration boundary (`queue_order.h:14-18`). | V3 `Entry { session, serial }` (`sessions.blood:5-8`) — strongest identity, but checked `+= 1` traps at `MAX`. |
| Reversible shuffle | **V5** (`queue_order.h:29-41`) | Anchors current occurrence at 0, deterministic SplitMix64 + rejection sampling (no modulo bias), persists both `entries` and `original_order` (G1.2). | V4 (`queue_engine.dart:642-684`) — clean pure logic, but relies on unseeded Dart `Random`. |
| Repeat (`Off`/`All`/`One`) | **V4** / **V5** (`queue_engine.dart:552-588`, `playback.h:26-43`) | Distinguishes `next(manual = true)` vs auto-advance so `RepeatMode.one` loops on EOF but skips on user Next; single-item `RepeatAll` restarts. | V1 (`PlaybackCoordinator.kt:1023-1056`) — same behavior, buried inside actor method. |
| Previous rule (>3 s) | **V5** / **V4** (`playback.h:50`, `queue_engine.dart:595-634`) | Pure `previous(positionMs)` returning `RestartTrack` when `positionMs > 3000` or at index 0 with `RepeatOff`; `SwitchTrack` otherwise. | V2 (`coordinator.rs:903-928`) — guards EOF/unconfirmed playhead before restarting. |
| Coordinator / state machine | **V5** (`load_fence.h`, `progress.h`, `start_gate.h`, `source_policy.h`) | Pure reducer `(state, event) -> (nextState, actionBitmask)` decoupled from clock, I/O, and storage. Zero hidden coroutines. | V2 (`coordinator.rs:1-1964`) — clean Tokio actor & `PlaybackCommand`, still 1,964 LOC. |
| Stale load & seek fencing | **V5** (`load_fence.h:96-165`) + **V2** (`coordinator.rs:1124-1147`) | V5 tracks `load_gen`, `opened_load_gen`, `active_backend_open_gen`, `handled_completion_gen`, `seek_seq`, and `pending_seek_*` (`-1` distinct from `seek(0)`). V2 also tags playhead samples with `seek_id`. | V1 (`PlaybackCoordinator.kt:298-308,2298-2299`) — `generation` + `commandRevision`, no `seek_id` on samples. |
| Session persistence & restore | **V4** (`playback_session.dart:10-160`, `playback_session_store.dart:10-140`) | Splits `queue` blob (written only on structural edits, ~2.4–2.7 MB at 10k) from tiny `state` row (~160 B), debounced 500 ms, latest-wins queue, no URLs/secrets persisted. | V1 (`PlaybackCoordinator.kt:3055-3153`) — restore barrier (`sessionRestored || everQueued`) and persisting terminal `ENDED` separately. |
| Progress & history recording | **V5** (`progress.h:1-139`) + **V1** (`PlaybackCoordinator.kt:2366-2377,3156-3197`) | V5 isolates 5 s cadence + idempotent `(load_gen, seek_seq)` finalization watermark + `WATCHED_PRESERVE` vs `MARK_TRUE`. V1 sums only small forward steps (`1..2500 ms`) to ignore seeks. | V3 (`history.blood:7-91`) — pure sequence-fenced recent-access ring, rejects late/duplicate sequences even after clear. |
| Stream expiry & mid-play re-resolve | **V5** (`source_policy.h:35-278`) | Pure budgets (`1` expiry, `2` invalidation, `2` open, `2` mid-stream, `4` total), `30 s` expiry leeway, `250 ms–4 s` backoff, `30 s` stable-playback reset, normalized error codes. | V4 (`stream_source_coordinator.dart:16-220`, `stream_recovery.dart:299-355`) — source of V5's policy; V1 (`PlaybackCoordinator.kt:2310-2355`) only retries once on 403/410. |
| Next-track preparation | **V2** (`preload.rs:31-121`) + **V5** P1.2 fix (`stream_source_coordinator.dart:385-427`) | V2's `PreResolver` is 122 LOC with generation fencing + `CallCancel` + revocation check. V5 adds `notePreparationFailure` cooldown (10 s default) to stop per-tick expiry loops. | V1 (`PlaybackCoordinator.kt:2445`) — tangled with match/hint prefetch inside the monolith. |
| Gapless / crossfade | **V4** (`native_audio_queue.dart:10-45`, `transition_audio_backend.dart:21-170`) | Only repo implementing crossfade (`DualAudioBackend`, lazy 0/1/2 slots) and mpv native gapless queue (`NativeAudioQueue`, 180 LOC, direct-source-only guard). | V1/V2/V3 — no crossfade (`V1` only prefetches stream bytes). |
| Sleep timer | **V4** (`player_controller.dart:1239-1284`) | 45 LOC supporting `countdown` and `endOfTrack`; `endOfTrack` explicitly cancels standby preparation so gapless cannot auto-continue. | V1/V2/V3 — none implemented. |
| Audio effects & output device | **V4** (`audio_effects.dart:434-592`) + **V1** (`DesktopAudioOutput.kt:1-258`) | V4 compiles 10-band EQ + ReplayGain into validated `MpvAudioEffectsSpec` (`format=floatp,lavfi=[...]`, omits bands ≥ Nyquist). V1 parses libmpv `audio-device-list` cleanly. | V1/V2/V3 — no EQ or ReplayGain. |
| OS media controls & audio focus | **V1** (`VehicouleMediaSessionService.kt:89-140`, `Media3Player.kt:678-680`, `DesktopMediaControls.kt:26-90`) | Only repo with `IdlePlayer` early-bind swap on Android, `setAudioAttributes(..., true)` + `setHandleAudioBecomingNoisy(true)`, and macOS `MPNowPlayingInfoCenter`/`MPRemoteCommandCenter`. | V4 (`audio_backend.dart:531-664`) — `audio_service` wrapper, no explicit `audio_session` dependency in `pubspec.yaml:25-35`. |

*Note on V3*: V3's `core/sessions.blood` is headless (no audio backend, no manual Next/Previous/Jump/Stop/Suspend, no position `seek_id`, checked `+= 1` traps at `MAX`; verified in `vehicoule-blood/docs/migration/audit/playback.md:9-26` and `queue.md:22-25`). Linux MPRIS2 and Windows SMTC are stubs in V1 (`DesktopMediaControls.kt:29-30`); not implemented in any repo audited.

## 3. Take

| Status | Item | Source path & rough size | Dependencies to cut | Problems found while reading |
|---|---|---|---|---|
| **COPY** | Android `MediaSessionService` early-bind pattern | `~/Documents/vehicoule-v1/app/playback/src/androidMain/kotlin/org/vehicoule/playback/android/VehicouleMediaSessionService.kt` (322 LOC) + `IdlePlayer.kt` (208 LOC) | Drop `MediaSessionBridge` coupling to monolithic `PlaybackCoordinator`; bind to narrow `TransportController` interface. | No media-button receiver (intentional, lines 83-86); verify external controller trust check and command set (next/previous). |
| **COPY** | Android `Media3Player` core wrapper | `~/Documents/vehicoule-v1/app/playback/src/androidMain/kotlin/org/vehicoule/playback/android/Media3Player.kt` (900 LOC) | Cut `RemoteStreamPrefetcher`/`EgressDataSource` specifics until streaming egress is designed. | Retains `playWhenReady` on ended track, so seeking at `ENDED` reloads instead of calling `seekTo` (`PlaybackCoordinator.kt:1010-1015`). |
| **COPY** | Desktop `libmpv` entry-ID attribution & audio output parser | `~/Documents/vehicoule-v1/app/playback/src/jvmMain/kotlin/org/vehicoule/playback/desktop/LibMpvPlayer.kt` (1,005 LOC), `DesktopAudioOutput.kt` (258 LOC) | Cut `MpvStreamBridge` until custom HTTP/range callback layer is ready; keep `generationByEntry` (`LibMpvPlayer.kt:85,213-214`) and `load-unsafe-playlists=no` (`:132`). | Uses `loadfile ... replace -1 start=...` (requires mpv 0.38+, line 166). |
| **COPY** | macOS media controls (after native-image check) | `~/Documents/vehicoule-v1/app/playback/src/jvmMain/kotlin/org/vehicoule/playback/desktop/DesktopMediaControls.kt` (493 LOC) | Decouple `attach()` from `PlaybackCoordinator`; pass snapshot Flow + callbacks. | Uses JDK FFM (`java.lang.foreign.*`, lines 4-13); verify GraalVM CE native-image support or swap bridge to thin C/Obj-C shim. Linux MPRIS2 / Windows SMTC are stubs (lines 29-30). |
| **PORT** | Pure `QueueOrder` + SplitMix64 shuffle | `~/Developer/new/vehicoule-v2/core/src/playback/queue_order.h` (207 LOC) + `.c` (658 LOC) | Replace caller-owned raw pointers with immutable or single-owner Kotlin `LongArray` / `List<QueueEntry>` backed by `HashMap<Long, Int>` index if >10k queues matter. | Caller/storage must validate uniqueness & permutation on restore (`queue_order.h:10-18`). |
| **PORT** | Pure `Navigation` & resume cutoff | `~/Developer/new/vehicoule-v2/core/src/playback/playback.h` (133 LOC) + `.c` (194 LOC) | None (zero-dep). | Check whether V5's 3 s end-cutoff (`VH_PLAYBACK_RESUME_CUTOFF_MS = 3000`, line 51) is wanted alongside >3 s previous-restart. |
| **PORT** | Pure `LoadFence` state machine | `~/Developer/new/vehicoule-v2/core/src/playback/load_fence.h` (168 LOC) + `.c` (656 LOC) | None. Model as Kotlin `data class LoadFenceState` + `sealed interface FenceEvent` + `step(): FenceDecision`. | Does not include V5's P1.1 post-completion seek guard (V5 kept P1.1 host-side, `FEATURE_REVIEW.md:49`) — fold it in natively here. |
| **PORT** | Pure `ProgressGate` + `StartGate` | `~/Developer/new/vehicoule-v2/core/src/playback/progress.h` (140 LOC), `start_gate.h` (115 LOC) | None. Add V1's forward-step accumulator (`1..2500 ms`, `PlaybackCoordinator.kt:2368-2369,3213`) for listening history. | `PROGRESS_PERSIST_INTERVAL_MS = 5000` (vs V1's 3000 ms). `StartGate` uses 1,500 ms tolerance / 500 ms grace (`start_gate.h:31-32`). |
| **PORT** | Pure `SourcePolicy` (expiry, error class, retry budget) | `~/Developer/new/vehicoule-v2/core/src/playback/source_policy.h` (280 LOC) + `.c` (429 LOC) | None. Host normalizes errors to enum codes before calling `decideFailure`. | Keep `maxExpiryRefreshes=1`, `maxInvalidationRefreshes=2`, `maxOpenRetries=2`, `maxMidStreamRetries=2`, `maxTotalRetriesPerLoad=4` (`:46-52`). |
| **PORT** | `MpvAudioEffectsSpec` (10-band EQ + ReplayGain) | `~/Developer/new/vehicoule/app/lib/data/playback/audio_effects.dart` (lines 434-592; full file 1,071 LOC) | Drop `media_kit` / Riverpod bindings; keep pure spec compiler + validation. | Emits `format=floatp,lavfi=[...]` because bundled `libavfilter` lacks `aresample` (`:534-538`); omits bands ≥ Nyquist (`:517-525`). Android needs equivalent Media3/AudioEffect mapping (not built in any repo). |
| **IDEA** | Split-key session persistence + restore barrier | V4 `playback_session_store.dart` (606 LOC) + V1 `PlaybackCoordinator.kt:3118-3153` | Replace Drift `settings` table with SQLite `session_queue` + `session_state` tables (or normalized rows). | V4's 10k JSON blob is 2.37–2.56 MiB (~50–70 ms debug VM codec, `docs/baseline/queue-10k.md:56-57,81-84`); SQLite rows or binary blob avoid JSON overhead. Keep V1's restore barrier (`!sessionRestored && !everQueued && queue.isEmpty()`). |
| **IDEA** | Bounded `PreResolver` with failure cooldown | V2 `preload.rs` (122 LOC) + V5 `stream_source_coordinator.dart:385-427` | Replace Tokio `JoinHandle` / `CallCancel` with Kotlin coroutine `Job` + generation check. | Always record cooldown (`10 s` default) when expiry aborts preparation (V5 P1.2). |
| **IDEA** | Sleep timer (`countdown` + `endOfTrack`) | V4 `player_controller.dart:1239-1284` (~45 LOC) | Replace Dart `Timer` with coroutine `delay` / monotonic clock. | `endOfTrack` must cancel standby/gapless prep and pause on EOF instead of advancing. |
| **IDEA** | Sequence-fenced recent access history | V3 `core/history.blood` (91 LOC) | None. | Only store if separate from `play_history` listening stats; V3's monotonic watermark prevents late writes resurrecting cleared history. |
| **IDEA** | `selectPreferredStream` audio ranking | V1 `PlaybackCoordinator.kt:3231-3257` (27 LOC) | None. | Prefers audio-only Opus/WebM > AAC/M4A > other `audio/*`, tie-break by bitrate. |

## 4. Drop

- **V1 `PlaybackCoordinator.kt` as a whole (3,259 LOC)** and **V4 `player_controller.dart` (3,505 LOC)**: god-objects mixing queue edits, matching, verification, lyrics, taste intents, caching, history, and backend I/O.
- **V1 `AudioVerificationFallback.kt` + `AudioFingerprint.kt` + `*VerificationAudioDecoder` (~1,300 LOC across modules)**: acoustic fingerprinting fallback for untrusted uploads — high complexity, not needed for music-first launch.
- **V1 hint-tap prefetching (`hintLikelyTap`, `PlaybackCoordinator.kt:465,2635`)**: extra rate-limiter + coroutine machinery for marginal latency gain; revisit only if measured startup hurts.
- **V4 `DualAudioBackend` crossfade (1,734 LOC, `transition_audio_backend.dart`)**: dual libmpv instances, complex fade timers, and crossfade-vs-seek/sleep-timer races. Defer until post-v1; use single backend + optional native gapless queue first.
- **V2 `SetQueueForSelection` matching by `media_id` (`coordinator.rs:1067-1074`)**: wrong granularity with duplicate occurrences (`vehicoule-blood/docs/migration/audit/queue.md:30`); fence by occurrence ID (`entryId`) + `loadGen`.
- **V2 desktop `seek()` silently returning `Ok(())` on mismatched `load_id` (`crates/vehicoule-playback-desktop/src/backend.rs:519-523`)**: return a typed ignored/rejected result instead.
- **V2 `FfiPlaybackBackend.dispatch` silently dropping commands when unattached** (cited in `vehicoule-blood/docs/migration/audit/playback.md:23`; Rust file not checked directly here).
- **V3 `core/sessions.blood` transport as-is**: lacks Next/Previous/Jump/Stop/Suspend, lacks seek serial on position samples, relies on caller-supplied session IDs and constant seeds in probes, and traps on checked `u64` overflow (`docs/migration/audit/queue.md:22-25`).
- **V4 `audio_service` / `media_kit` dependencies and Dart-side `playback_clock.dart` seek admission**: superseded by Kotlin Media3 + libmpv and core `LoadFence`.
- **Reverse dependency from playback to discovery/recommendations/share**: explicitly removed in V5 G2.1 (`FEATURE_REVIEW.md:17,34`); emit a read-only event stream instead.

## 5. Bugs and Traps Already Discovered (as Test Cases)

1. **P1.1 — Duplicate EOF during seek after blocked completion finalization** (`FEATURE_REVIEW.md:35-50`; V5 `app/test/core/playback_pause_races_test.dart`):
   - *Given* Track A playing on `loadGen=1` emits `completed(true)` while completion finalization is blocked; *when* user calls `seek(15_000)` and a duplicate `completed(true)` arrives mid-seek or after seek settles (before `play()` / `playing(true)` / forward `posMs > 15_000` while playing); *then* duplicate EOF is suppressed, Track A stays active at `15_000 ms`, queue does not advance, and `progress` is not clobbered to `0`.
   - *Variant*: If the seek throws, guard still settles (not stuck in-flight); if a newer seek supersedes it, late resolution/error from the first seek must not clear the newer guard.
   - *Variant*: Normal seek during active playback (no pending completion) accepts immediate EOF even with zero intermediate position ticks.
   - *Trap*: Backends without track/EOF/seek tags cannot distinguish immediate EOF after seeking directly to `durationMs` from a duplicate EOF, nor a delayed pre-seek tick (`posMs > targetMs`) from forward progress (`FEATURE_REVIEW.md:45-48`). Native Kotlin backend events should carry `(loadGen, seekSeq, entryId)`.
2. **P1.2 — Unbounded per-tick standby re-preparation when remote URL expires mid-open** (`FEATURE_REVIEW.md:51-64`; V5 `stream_source_coordinator.dart:396-420`, `app/test/playback/stream_prefetch_cooldown_test.dart`):
   - *Given* next occurrence B resolves fresh, then expires while `prepareNext(B)` is in flight; *when* post-open expiry check cancels standby and playback ticks keep arriving; *then* `notePreparationFailure(B)` arms a `10 s` cooldown -> 0 resolver/policy/open calls per tick during `[failMs, failMs + 10_000)`, retrying once at `nowMs >= cooldownUntil`. Foreground `play`/`next` bypasses and clears cooldown; stale preparation completion never penalizes a newer fresh entry.
3. **Media3 `seekTo` on `ENDED` auto-resumes track** (V1 `PlaybackCoordinator.kt:1010-1015`):
   - *Given* Media3 finished playback with `playWhenReady=true`; *when* user seeks to `X` while status is `ENDED`; *then* reload item at `X` with explicit `autoPlay=playIntent` instead of calling `player.seekTo(X)`.
4. **Restoring `ENDED` session as `PAUSED` at `durationMs` causes instant EOF** (V1 `PlaybackCoordinator.kt:3097-3113,3140-3143`):
   - *Given* session saved at terminal `ENDED` state; *when* app restarts and user hits `Play`; *then* restore status as `ENDED` without preparing at EOF, and reload from `0 ms` on first `Play`.
5. **Startup persist racing `restoreSession()` wipes saved queue** (V1 `PlaybackCoordinator.kt:3120-3124`):
   - *Given* desktop window closes before `restoreSession()` finishes while in-memory queue is empty; *when* `persistNow()` runs; *then* skip writing because `!sessionRestored && !everQueued`.
6. **Pre-seek position sample rolls back confirmed seek** (V3 audit `playback.md:21`, V2 `mod.rs:67`):
   - *Given* `seek(800)` commits with `seekSeq=2`; *when* a delayed sample arrives tagged `seekSeq=1, pos=200`; *then* ignore it; position stays `800`.
7. **Unchecked `seek(0)` confused with "no pending seek" or overwritten by restore** (V5 `load_fence.h:107-108`, `replay_fence.py:40-41`):
   - *Given* restored position is `42_000 ms` and load is still opening; *when* user explicitly seeks to `0`; *then* `pendingSeekMs = 0` (distinct from `NONE = -1`) overrides restore and allows persisting `0`.
8. **Spurious `0 ms` tick while unready overwrites saved progress** (V5 `progress.h:9-11`, `start_gate.h:12-15`):
   - *Given* resuming track at `42_000 ms`; *when* backend emits `0 ms` before reaching within `1,500 ms` of target or exhausting `500 ms` readiness grace; *then* gate tick from UI/persistence.
9. **Early-crossfade/native-queue track advance during seek** (V5 `FEATURE_REVIEW.md:48`, V4 `player_controller.dart:1254-1262`):
   - *Given* `endOfTrack` sleep timer is armed OR user seeks Track A while native gapless already chained Track B; *then* `endOfTrack` must cancel standby/native queue when armed, and native-queue events must carry `entryId` so Track A cannot hijack Track B.
10. **Grant/plugin retirement mid-load leaves playing revoked audio** (V1 `PlaybackCoordinator.kt:1319-1378`, V2 `coordinator.rs:1487,1725-1748`):
    - *Given* plugin grant is revoked while loading/playing; *when* a late event or error arrives; *then* stop immediately, evict cache/prefetch, do **not** retry `Revoked`/`PolicyDenied`/`Cancelled`.
11. **Duplicate playlist/queue occurrence editing while shuffled** (V5 `01_playlist_aba_queue.json`, V4 `queue_engine.dart`):
    - *Given* queue `[A1, B, A2]` shuffled with `B` anchored at 0; *when* moving `A2` then unshuffling; *then* `move` changes active order only and unshuffle restores `[A1, B, A2]`, whereas `remove(A1)` removes only `A1` from both orders and `playNext(C)` inserts `C` into both.
12. **Checked/wrapping serial overflow or reused session ID on restore** (V3 audit `queue.md:22-24`):
    - *Given* process restart with restored queue; *then* mint a fresh session/load namespace and handle `serial == MAX` without trapping or aliasing old `Load` tokens.

## 6. Tests, Fixtures and Corpora Worth Porting

- **V5 music scenario fixtures** (JSON, language-neutral): `~/Developer/new/vehicoule-v2/docs/baseline/music-fixtures/` — especially `01_playlist_aba_queue.json` (duplicates + shuffle), `02_offline_cold_restart_42s.json` (cold resume matrix), `04_expired_sources_and_invalidation.json` (expiry/retry/plugin lifecycle), `06_stale_effects_and_fencing.json` (load/seek fencing, start-gate, shutdown drain).
- **V5 observed differential vectors**: `~/Developer/new/vehicoule-v2/docs/baseline/observed/` (`01_g1_1_aba_shuffled_edits_previous.json`, `02_g2_2_disk_cold_offline_resume_42s.json`, `03_c_differential_reducer_vectors.json`) + `core/tests/playback/replay_fence.py` & `replay_sources.py` patterns for running JSON vectors against the new Kotlin state machine.
- **V5 C unit & property tests** (translate assertions to Kotlin): `core/tests/playback/{queue_order_test.c,queue_properties_test.c,navigation_test.c,load_fence_test.c,progress_test.c,start_gate_test.c,source_policy_test.c}`.
- **V5 regression tests for P1.1 & P1.2**: `app/test/core/playback_pause_races_test.dart` (1,815 LOC — distill core scenarios) and `app/test/playback/stream_prefetch_cooldown_test.dart` (952 LOC).
- **V1 Kotlin tests** (directly closest to target stack): `PlaybackCoordinatorQueueEntryTest.kt` (217 LOC), `Media3PlayerLifecycleTest.kt` (413 LOC), `MediaSessionBridgeTest.kt` (161 LOC), `IdlePlayerTest.kt` (68 LOC), `LibMpvPlayerTest.kt` (615 LOC), `CoordinatorLibMpvTest.kt` (574 LOC), `DegradedNetworkPlaybackTest.kt` (506 LOC), `DesktopAudioOutputTest.kt` (130 LOC), `MacOsMediaControlsTest.kt` (245 LOC).
- **V2 Rust tests** (cherry-pick scenarios): `crates/vehicoule-core/src/playback/tests.rs` lines cited by V3 audit (`:617`, `:995`, `:2717`, `:3662`, `:3718`, `:4404`, `:4882`, `:5187`).

## 7. Recommended Minimal Design (Smallest Version First)

Split V1's 3,259-line `PlaybackCoordinator.kt` into a **pure Kotlin core** (no coroutines/I/O/platform imports) plus **5 small collaborators**:

```
core/playback/ (pure Kotlin, deterministic unit tests)
├── QueueState.kt        (~250 LOC) occurrence IDs, entries + originalOrder, SplitMix64 shuffle,
│                                   repeat, next(manual), previous(posMs > 3000)
├── LoadFence.kt         (~220 LOC) loadGen, openedLoadGen, activeOpenGen, seekSeq, pendingSeekMs (-1/0),
│                                   completedGen + post-completion seek guard (P1.1 baked in)
├── ProgressTracker.kt   (~120 LOC) StartGate (1.5s tol / 500ms grace), 5s save cadence,
│                                   idempotent finalize watermark, forward-step listening ms (1..2500 ms)
├── SourcePolicy.kt      (~180 LOC) expiry leeway (30s), normalized error enum, retry/refresh budgets,
│                                   backoff (250ms..4s), stable-play reset (30s), prep cooldown (10s)
└── PlaybackReducer.kt   (~200 LOC) pure step(state, event): Pair<PlaybackState, List<PlaybackEffect>>

playback/ (coroutines + I/O shell)
├── PlaybackEngine.kt    (~300 LOC) single-thread actor loop executing PlaybackEffect, restore barrier
├── StreamPreparer.kt    (~180 LOC) single-track resolve + next-track PreResolver + cache epoch + cooldown
├── SessionStore.kt      (~180 LOC) SQLite split queue/state persistence (debounced 500ms, flush on pause/stop)
├── PlaybackBackend.kt   (~100 LOC) interface returning tagged events (loadGen, seekSeq, entryId)
│   ├── Media3Backend    (copied & trimmed V1 Media3Player + VehicouleMediaSessionService + IdlePlayer)
│   └── LibMpvBackend    (copied & trimmed V1 LibMpvPlayer + DesktopAudioOutput + MacOsMediaControls)
└── AudioEffectsSpec.kt  (later, ~150 LOC) optional 10-band EQ + ReplayGain compiler for mpv
```

**Build order:**
1. **Milestone 1 (Local files, pure core + single backend):** `QueueState`, `LoadFence`, `ProgressTracker`, `PlaybackReducer`, `PlaybackEngine`, `SessionStore`, `Media3Backend`, `LibMpvBackend`. Pass all V5 P1.1, Media3-ENDED, restore-barrier, and `01`/`02`/`06` fixture tests.
2. **Milestone 2 (Streaming + OS integration):** Add `SourcePolicy`, `StreamPreparer` (with P1.2 cooldown & grant revocation), `selectPreferredStream`, Android `MediaSessionService` + focus tests, macOS `MPNowPlayingInfoCenter`.
3. **Milestone 3 (Quality-of-life):** Add `SleepTimer` (`countdown` + `endOfTrack`), `AudioEffectsSpec` (EQ + ReplayGain), Linux MPRIS2 / Windows SMTC, and optional native gapless queue (strictly tagged with `entryId`).

## 8. Open Questions

1. **Remove-current behavior**: V1/V2/V4 auto-advance to the next track when removing the playing entry (`PlaybackCoordinator.kt:1156-1160`, `queue.rs:238-261`); V3 stops and clears selection (`sessions.blood:308-312`). Which do we want?
2. **GraalVM CE native-image & libmpv binding**: V1 uses JDK 25 FFM (`MpvFfm.kt`). Does the target GraalVM CE native-image version support FFM cleanly for `libmpv` and macOS Obj-C `MPNowPlayingInfoCenter`, or should we budget a tiny C/JNI shim? (Not checked in this audit.)
3. **Listening history threshold**: V1 records plays after `5,000 ms` (`PlaybackCoordinator.kt:3210`); V4/V5 use `30,000 ms` or completed (`FEATURE_REVIEW.md:14`, `player_controller.dart:284`). Pick one threshold and whether skips/replays count.
4. **Session queue persistence format & cap**: JSON (V4 caps at 10,000 entries, ~2.5 MiB) vs normalized SQLite table rows updated incrementally?
5. **Android audio focus & EQ**: Explicit custom `AudioFocusRequest` policy (pause on permanent loss, never auto-resume, duck on transient, pause on becoming-noisy) or ExoPlayer defaults? And if shipping 10-band EQ + ReplayGain on Android, use Media3 audio processors or leave effects desktop-only at first?
6. **System controller command set**: Should Android `MediaSession` expose next/previous to external controllers (unlike V2's restricted allowlist, `vehicoule-blood/docs/migration/audit/playback.md:24`) and include a media-button receiver?
