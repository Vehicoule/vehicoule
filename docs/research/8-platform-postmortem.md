# Audit 8 — Platform, Build & Post-Mortem

> **Access note:** `~/Documents/vehicoule-v1` (V1) and `/private/tmp/claude-501/...` were denied by the workspace pre-tool hook (outside allowed directories under `~/Developer` and T3 app data). All V1 claims below are marked **not checked**, and this report is written to the permitted artifact directory. Note: in V5 (`docs/CORE_V2.md`, `release-size`), "V1" refers to V4 commit `721af6f`, not `~/Documents/vehicoule-v1`.

## 1. Verdict

- **V2's Nucleus + GraalVM CE recipe works, but only a tiny shell was ever proven:** an empty `Surface {}` (`Main.kt:1-21`) and a headless CLI round-trip (`FfiProbe.kt:1-61`) through UniFFI/JNA — never playback, libmpv, SQLite, QuickJS, or real lists inside a native image.
- **libmpv FFM from Kotlin is unverified:** V1 was inaccessible (`not checked`), and V2 used Rust (`libloading` + C callbacks), not Kotlin FFM. Treat FFM inside GraalVM CE native image as the #1 slice risk, with plain JVM + JDK 25 AOT as fallback.
- **V2's Android Media3 service & LGPL Nix media stack are the strongest platform assets to reuse:** clean foreground `MediaSessionService`, zero-socket `VehicouleDataSource`, `noGpl` Nix license/source derivation, and a crucial `mpv-0.42-cocoa-without-swift.patch`.
- **The 5 rewrites died of process churn, not runtime limits:** V2 alone changed UI stack 5 times in 14 days (dropping Compose for Flutter 25h41m after "adopting" CMP with zero recorded rationale); V3–V5 generated 5.8k–11.6k lines of markdown, 35+ agent skill files, and multi-account swarms while shipping 0–6 production calls on new cores.
- **Reset rules:** one repo, one UI stack, one vertical slice end-to-end before adding CI/docs/abstractions; keep `AGENTS.md` <= 40 lines.

## 2. Comparison Table

| Building block | Best version | Why | Runner-up |
| --- | --- | --- | --- |
| Desktop shell + native packaging | V2 (`apps/desktop`) | Only working Nucleus `3.0.4` + GraalVM CE 25 (`-Os`, `128m`) Gradle config, `reachability-metadata.json`, benchmark record (`efc033cc`) | V1 (`not checked`) |
| libmpv host + security hardening | V2 (`crates/vehicoule-playback-desktop`) | Real LGPL 0.42 `libloading` ABI, `mpv_stream_cb` zero-socket `vehicoule://`, `protocol_whitelist` via both lavf options, `SeekQueue`, RAII teardown, 1,968-line battle-tested `backend.rs` | V1 FFM (`not checked`) |
| LGPL macOS media build & notices | V2 (`flake.nix:48-269`) | Automated `noGpl` assert, `THIRD-PARTY-NOTICES.txt`, source farm, CoreText/SecureTransport/no-Swift `mpv-0.42` patch | None (V3–V5 drop LGPL libmpv build) |
| Android Media3 service & source bridge | V2 (`apps/android/playback`) | Compose-free library module, `MediaSessionService`, `ForwardingSimpleBasePlayer`, `VehicouleDataSource` revocation zero-fill, R8 rules | V3 (`BloodAudioService.kt.in`, raw `AudioTrack`) |
| Version catalog & Gradle layout | V2 (`apps/android/gradle/libs.versions.toml`) | Working CMP `1.13.0` / Kotlin `2.4.21` / Nucleus `3.0.4` / Media3 `1.11.1` / AGP `9.5.3` pins (fix two-root split) | V1 (`not checked`) |
| Nix dev shell (minimal) | V4 (`flake.nix`) / V3 (`flake.nix`) style | Short, readable (29–58 lines); take V2's `apple-sdk_27`, `zlib`, `GRAALVM_HOME`, and LGPL derivations only | V2 (`flake.nix`, 322 lines with Rust+Flutter+Android) |
| CI & boundary checks | V5 (`core/check-boundaries.sh` idea) + slim V2 | Concept of fast automated module-boundary check + formatting + unit tests; V2's 899-line 3-workflow CI is overkill for 1 person | V2 (`.github/workflows/ci.yml`) |
| Plugin contract & bundler | `vehicoule-plugins` | Tiny, clean (348 LOC in `contract/`+`scripts/build.ts`), 5 working TS plugins, Bun bundler, SHA-256 `index.json` | V2 Rust `wasmi` host (wrong runtime for new stack) |

## 3. Take

| Tag | Item | Source | Size | Cut deps | Problems found while reading |
| --- | --- | --- | --- | --- | --- |
| COPY | `mpv-0.42-cocoa-without-swift.patch` | `~/Developer/vehicoule/nix/patches/mpv-0.42-cocoa-without-swift.patch` | 83 lines | None | Specific to mpv `0.42.0`; re-verify patch hunks on version bump. Critical `cocoa_set_mpv_handle` calls `mpv_destroy(ctx)` to prevent hang. |
| PORT | LGPL Nix derivations + license/source generator | `~/Developer/vehicoule/flake.nix:48-269` | ~220 lines | `rust-overlay`, `cargo-ndk`, `binaryen`, `flutter`, `bun` (unless plugins built here), `temurin` duplication | Hardcoded `system = "aarch64-darwin"`; `pkgs.ffmpeg` (full, line 284) is in `packages` alongside `ffmpeg-lgpl` — don't accidentally bundle it; `apple-sdk_27` tied to nixpkgs pin. |
| PORT | Nucleus + GraalVM CE Gradle config | `~/Developer/vehicoule/apps/desktop/build.gradle.kts:1-69`, `gradle.properties:1-2` | ~70 lines | `buildRustFfi`, `jna-jvm` (if pure FFM), `ffiProbe` split once real app exists | `outputs.upToDateWhen { false }` always rebuilds native; `apps/desktop` and `apps/android` are two Gradle roots sharing `../android/gradle/libs.versions.toml`; `shared` sets `JVM_17` while `desktop` sets `jvmToolchain(25)`. `efc033cc:docs/UI-DECISION.md` lists `nucleus.core-runtime`/`window-runtime` separately, while `build.gradle.kts` omits them (transitive). |
| IDEA | GraalVM reachability metadata layout | `~/Developer/vehicoule/apps/desktop/src/main/resources/META-INF/native-image/org.vehicoule/desktop/reachability-metadata.json` | 24 lines | All `org.vehicoule.ffi.*` JNA/UniFFI entries | Only covers JNA structs/callbacks/VTables. Zero coverage for FFM downcalls/upcalls, SQLite JNI/FFM, or QuickJS native bindings. |
| PORT | libmpv hardening, `SeekQueue`, event loop, `stream_cb` invariants | `~/Developer/vehicoule/crates/vehicoule-playback-desktop/src/{ffi,backend,stream_cb}.rs` | ~3,370 lines Rust (port ~350–500 lines Kotlin) | `tokio`, `libloading`, `vehicoule_egress` types, acoustic verifier (`verify_decoder.rs`) | `ffi.rs:144` deliberately leaks library handle (never `dlclose`). `backend.rs:215-226` requires `protocol_whitelist=vehicoule` on **both** `stream-lavf-o` and `demuxer-lavf-o`. `stream_cb.rs:489` makes `seek(0)` a no-op to avoid redundant HTTP reopen. `backend.rs:77-140` serializes seeks (mpv tags command replies, not `SEEK`/`PLAYBACK_RESTART`). |
| PORT | Android Media3 playback service & connection | `~/Developer/vehicoule/apps/android/playback/src/main/java/org/vehicoule/playback/{VehicoulePlaybackService,PlaybackConnection,Media3PlayerBridge,VehicouleDataSource}.kt` + `AndroidManifest.xml` | ~680 lines | `org.vehicoule.ffi.*`, `jna-aar`, `consumer-rules.pro` JNA keeps | `VehicoulePlaybackService.kt:70` calls `ready.get()` in `onDestroy()` (safe only because `bridge != null` implies `ready.set(host)` already ran on main thread). `MainActivity.kt:43-50` only connects when `hasTrack == true`. `Media3PlayerBridge.kt:134` walks `Throwable.cause` chain to recover typed stream errors. `android:exported="true"` with `canControl` (`uid == myUid() || isTrusted`). |
| COPY | Android `libs.versions.toml` pins (starting point) | `~/Developer/vehicoule/apps/android/gradle/libs.versions.toml` | 49 lines | `jna-*`, `mockito-core` (optional) | Verify `agp = 9.5.3` / `compileSdk 37.1` / `composeMultiplatform = 1.13.0` / `nucleus = 3.0.4` compatibility in single-root build. |
| IDEA | Module boundary check script | `~/Developer/new/vehicoule-v2/core/check-boundaries.sh` | Concept (~30 lines Gradle) | C preprocessor/shell self-test harness | Enforce in Gradle convention/verification task instead of bash. |
| IDEA | `vehicoule-plugins` contract & bundler | `~/Developer/new/vehicoule-plugins/{contract,scripts/build.ts}` | 348 lines | None (stays sibling repo) | `README.md:8` already targets QuickJS with only `host.fetch` + `host.log`; keep external. |
| IDEA | Release signing & checksum step | `~/Developer/vehicoule/.github/workflows/release.yml:110-162` | ~50 lines | `vehicoule-blood`/`vehicoule-plugins` sibling checkout checks, Flutter steps | Clean `umask 077` + `trap EXIT` keystore cleanup + SHA-256 sidecar; add desktop signing/notarization later. |

## 4. Drop

- **Rust core, UniFFI, JNA, Cargo, `cargo-ndk`, `cargo-deny`, `wasmi`:** replaced by pure Kotlin core + QuickJS + FFM/JNI. Removes dual-build orchestration (`build-rust-ffi.sh`, `VEHICOULE_*_REV` drift checks, JNA reachability boilerplate).
- **Blood toolchain & monorepo probes (V3):** pre-alpha `0.0.22`, single-vendor lock, non-standard skills, 164 `.blood` files without shipped device media flows.
- **Flutter, Dart, Drift, Pigeon, `media_kit`, `flutter_rust_bridge` (V2/V4/V5):** replaced by Compose Multiplatform + Media3 + libmpv.
- **C23 core, Zig toolchain, dual-mode A/B pilot harness (V5):** `core/` exported 29 ABI functions where **23 had zero `app/lib` callers** (`docs/SIMPLIFICATION_AUDIT.md:16-23`); dual-mode `parity.sh` and `VH_USE_NATIVE_CORE` cost far more than the domain logic.
- **V2's 899-line 3-workflow CI:** drop `ci_fast_path.py` classifier, `lychee` link check, `zizmor`, weekly `cargo-mutants` egress fuzzing, `CodeQL` Kotlin/Rust/actions matrix (30–45 min timeouts), `apt-libmpv2.sh` cache choreography, and `apk_evidence.py` receipt verifier until there is an actual release user base.
- **Separate Gradle roots for `android` and `desktop`:** drop `rootProject.name` conditional target hacks and `buildDirectory` overrides in `shared/build.gradle.kts:10-16`.
- **Multi-account agent swarms, ledgers, and 30+ skill files:** drop `Neon AGY 1/2/3`, `Mistral Max` role matrices (`V5/docs/CORE_V2.md:56-66`), `STATUS.md` diaries (56 KB in V3), and per-milestone audit docs.
- **Oracle GraalVM (`-O3`/PGO/G1):** GFTC license trap, and measured **worse** RAM (`198.3` vs `164.7 MB`) and bundle (`90.6` vs `88.2 MB`) than GraalVM CE `-Os 128m` (`efc033cc:docs/UI-DECISION.md:45-58`).
- **`compose-desktop-native 1.13.0-2` (K/N + SDL3):** bus factor 1, broken macOS trackpad wheel scaling, zero accessibility, no OS media controls (`efc033cc:docs/UI-DECISION.md:62`).
- **Forcing small `-Xmn` (e.g. `-Xmn12m`):** triggers 13× GC in 14.5 s and raises jank from `0.1%` to `0.7%` (`efc033cc:docs/UI-DECISION.md:60`).
- **iOS targets & scaffolding:** explicitly out of scope.
- **`compose.desktop.currentOs`:** drags Material 2 into native-image (`efc033cc:docs/UI-DECISION.md:91`).

## 5. Bugs and Traps Already Discovered (as Checks)

1. **Check Nucleus + GraalVM CE reality vs claims:** V2 only proved an empty `Surface {}` (`Main.kt:14-17`) and a CLI `--verify-ffi` UniFFI shuffle/callback (`FfiProbe.kt:18-56`). Never treat V2's `88.2 MB` / `213 ms` / `164.7 MB` RAM numbers as production estimates — they came from a 500-item synthetic benchmark without libmpv, SQLite, QuickJS, artwork decoding, or accessibility (`efc033cc:docs/UI-DECISION.md:19-48`).
2. **Check `mpv_terminate_destroy` & `dlclose` order:** join the mpv event thread *before* calling `mpv_terminate_destroy`, close stream callbacks before freeing callback state/arena, and **never** `dlclose(libmpv)` (`ffi.rs:144-145`, `backend.rs:162-179,256-257`).
3. **Check `mpv` without Swift on macOS:** confirm `cocoa_set_mpv_handle(ctx)` calls `mpv_destroy(ctx)` (`mpv-0.42-cocoa-without-swift.patch:67-70`); otherwise the uninitialized `"mac"` client stalls playback forever. Also confirm `IOSurface` is linked and `nm -m libmpv.2.dylib | grep "dynamically looked up"` is empty (`flake.nix:187-189`).
4. **Check `libmpv` protocol lockdown:** verify `protocol_whitelist=vehicoule` is set via **both** `stream-lavf-o` and `demuxer-lavf-o` (top-level fails in 0.42). Make `osc`/`ytdl` optional (stripped LGPL builds omit them). Mandatory restrictions (`config=no`, `load-scripts=no`, `access-references=no`, `load-unsafe-playlists=no`, `sub-auto=no`, `audio-file-auto=no`, `cover-art-auto=no`, `vid=no`, `vo=null`) must fail initialization if rejected (`backend.rs:204-229`).
5. **Check `stream_cb` `seek(0)` and identity:** treat `seek(offset == current_pos)` as a no-op so mpv's initial `seek(0)` doesn't reopen HTTP; pin `ResourceIdentity` on open and verify on reopen; zero output buffer on revocation/cancellation (`stream_cb.rs:424-433,456-504`).
6. **Check `mpv` seek event ownership:** serialize `seek` commands (only one in flight, coalesce latest queued) because mpv tags `COMMAND_REPLY` but **not** `SEEK` or `PLAYBACK_RESTART` (`backend.rs:77-140`).
7. **Check FFM inside GraalVM CE native image (unproven):** verify all four before building UI: (a) foreign downcall & upcall stubs registered in `reachability-metadata.json` (`foreign.downcalls` / `foreign.upcalls` in GraalVM 25); (b) `--enable-native-access=ALL-UNNAMED` (or named module) at image build/runtime; (c) upcall threads spawned by libmpv (`mpv_stream_cb` `read`/`seek`/`size`/`close`/`cancel`) can safely attach/execute in the Substrate VM isolate without deadlocking; (d) `Arena.ofShared()` / `Linker` lifetime outlives `mpv_terminate_destroy`.
8. **Check GraalVM `native-image` zlib & JDK vendor:** ensure `zlib` is in native linker `buildInputs` (`flake.nix:276`), set `GRAALVM_HOME` to GraalVM CE (not Oracle GFTC), and set `autoDownload = false` if Nix manages toolchains.
9. **Check `libmpv` bundling vs `pkgs.ffmpeg`:** ensure only `libmpv-lgpl` + `ffmpeg-lgpl` dylibs from the `noGpl` allowlist enter `Contents/Frameworks/` — never the full `pkgs.ffmpeg` used for dev/test (`flake.nix:198-225,284`).
10. **Check Media3 permissions & lifecycle:** declare `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, and `foregroundServiceType="mediaPlayback"` (`AndroidManifest.xml`, V2 hit missing `INTERNET` in Flutter release in `082a25cc`!). Do not accept `MediaController` until the playback bridge is attached; guard `onDestroy()` against `ready` cancellation and flush final playhead + suspend on the single command executor (`VehicoulePlaybackService.kt:40-87`).
11. **Check SQLite / plugin callback threading:** keep heavy caches off the 128 MB Kotlin heap (`efc033cc:docs/UI-DECISION.md:133`). Confirm native library search resolves `$LIBMPV_LGPL_DIR` first, then `../Frameworks/` relative to the executable, then OS path (`ffi.rs:234-262`).
12. **Check benchmark validity:** V2's benchmark had no real audio/IO, `V5`'s `offline-reopen` ran under debug JIT + Battery/LPM (`V5/docs/baseline/pilot/README.md:4`), and `V5`'s 48-launch startup campaign measured empty DB init only (`V5/docs/baseline/pilot/LEDGER.md` tail). Require release builds on AC power with populated fixtures before trusting perf numbers.
13. **Check docs claiming "complete" without checking code:** `V2/docs/PLAN.md:101-103` marks M0–M3 "Complete" while `apps/desktop` remained a 21-line empty window and `V3/docs/STATUS.md:35,43,53` reports device pickers/audio/downloads untested.

## 6. Module Layout and First Technical Slice

### Minimal Gradle Layout (single root `settings.gradle.kts`, one `gradle/libs.versions.toml`)

```text
:core          kotlin("jvm") / KMP common   Pure Kotlin: IDs, models, queue, matcher, interfaces. Zero UI/platform/SQLite/Nucleus.
:data          kotlin("jvm") / KMP jvm+and  SQLite persistence, repositories, backup codec. Depends on :core.
:plugins       kotlin("jvm") / KMP jvm+and  QuickJS runtime, host.fetch egress policy, manifest/SHA-256 checks. Depends on :core.
:ui            compose multiplatform        Shared Zinc/Graphite theme, Music screens, view state/intents. Depends on :core.
:desktopApp    kotlin("jvm") + Nucleus      libmpv FFM binding, macOS/Win/Linux OS hooks, GraalVM CE packaging.
                                            ONLY module allowed to import dev.nucleusframework.* and libmpv FFM.
:androidApp    com.android.application      Media3 MediaSessionService, VehicouleDataSource, SAF, Activity. Depends on :core,:data,:plugins,:ui.
```

**Enforced dependency rules (one ~25-line Gradle check task in root `build.gradle.kts`):**
- `:core` has zero `project(...)` deps and forbids imports from `androidx.*`, `dev.nucleusframework.*`, `java.lang.foreign.*`, `android.*`.
- `:data`, `:plugins`, `:ui` depend only on `:core` (no cross-imports between them; `:androidApp`/`:desktopApp` compose them).
- Only `:desktopApp` declares `dev.nucleusframework:*` dependencies; fail the build if any other module's classpath or source imports `dev.nucleusframework`.
- Only `:androidApp` declares `androidx.media3:*` and `com.android.*` application APIs.
- Target JVM 25 consistently across `:desktopApp` and JVM libraries (`jvmTarget = 17` only for `:androidApp` / Android source sets).

### First Technical Slice (Day-1 macOS Proof)

Goal: a **single packaged GraalVM CE native-image macOS `.app`** (built with Nucleus `3.0.4`, `-Os`, `maxHeapSize = "128m"`) that opens a Compose window showing one button and three status lines:

1. **libmpv audio:** clicking Play loads a bundled 2 s local WAV through the Kotlin FFM `mpv_stream_cb` (`vehicoule://`) binding with mandatory lockdown options enabled, plays audible sound via CoreAudio, updates position from `mpv_wait_event`, and stops cleanly without hanging or crashing on exit.
2. **SQLite:** opens a temp `library.db` in WAL mode, inserts 1 track row, closes, reopens, and renders the read-back title in the window.
3. **QuickJS plugin:** loads one bundled `vehicoule-plugins` artifact (`dist/lrclib.js` or a tiny fixture JS implementing the contract), calls one method with a stubbed `host.fetch` returning canned JSON, and displays the parsed result in the window.

| Criterion | Pass | Fail |
| --- | --- | --- |
| Build | `createGraalvmNativeDistributable` exits 0 using `nix develop` with GraalVM CE 25 and no Oracle JDK | Native-image compile/link failure or missing `reachability-metadata.json` |
| Audio | Audible 2 s WAV via `vehicoule://` `mpv_stream_cb`; position advances; `protocol_whitelist=vehicoule` active; clean quit < 1 s | Silence, crash on libmpv upcall thread, hang on `mpv_create()` or exit |
| SQLite | Write + close + reopen returns exact title; no `UnsatisfiedLinkError` in native image | Link error or crash loading native SQLite lib |
| QuickJS | Evaluates JS bundle, invokes stubbed `host.fetch`, returns parsed string; enforces call timeout | Crash, missing native symbol, or memory leak on close |
| Footprint | Record `.app` MB, cold TTFF, idle/playing RSS (no hard threshold yet — baseline only) | Unbounded memory growth or > 500 ms idle CPU spike |

**Fallbacks per risk:**
- *FFM upcalls/foreign metadata fail in GraalVM CE 25:* (1) test with plain JVM + JDK 25 AOT (Nucleus fallback, zero app rewrite, +80 MB bundle, +100–150 ms TTFF per `efc033cc:docs/UI-DECISION.md:45-58`); (2) if native image is still wanted, isolate only libmpv `stream_cb` in a tiny ~150-line C shim with plain downcalls or JNA.
- *SQLite native lib fails in GraalVM CE:* swap SQLite driver (`sqlite-jdbc` → bundled C libsqlite via FFM or Android/desktop wrapper) with identical `:data` API.
- *QuickJS binding fails in GraalVM CE:* test alternative JVM QuickJS binding (or build tiny C shim over QuickJS-ng with FFM downcalls only, no JS→JVM callbacks beyond a polled command buffer / single trampoline).
- *Nucleus breaks on CMP bump:* pin last working CMP+Nucleus pair, or ship plain JVM (`./gradlew packageDmg`) until fixed.

## 7. Post-Mortem, Working Rules & AGENTS.md Draft

### Why Each Attempt Stalled or Was Abandoned

| Repo | Active window | Commits (1st-parent / all) | Doc md lines | `.agents` files | Written reason in repo | Inferred cause |
| --- | --- | ---: | ---: | ---: | --- | --- |
| **V1** (`vehicoule-v1`) | *not checked* | *not checked* | *not checked* | *not checked* | Denied by hook. `V2/AGENTS.md` forbids referencing it. | *Not checked.* |
| **V2** (`vehicoule`) | 2026-11-26 → 12-24 (29 d) | 139 / 150 | 449 (`docs/`: 254) | 14 | Dec 8 adopted CMP+Nucleus (`efc033cc`); Dec 11 deferred desktop (`f57d282c`); Dec 13 adopted CMP (`1a19b41b`); Dec 14 switched to Flutter (`21c532ea`) with **no written technical rationale**; Dec 24 consolidated into V3 (`b8736534`, `V3/docs/STATUS.md:7`). | Constant UI churn (GPUI → Exact → nsh → CMP → Flutter in 14 days), desktop never got past 21 lines of `Main.kt`, then pivoted core to Blood on Dec 24 (49 commits in 1 day!). |
| **V3** (`vehicoule-blood`) | 2026-12-23 → 12-25 (3 d) | 2 / 204 | 5,853 (`docs/`: 3,699) | 25 | `STATUS.md:35,43,53`: real-device picker/audio/downloads untested, hosted macOS CI stalled; D63 put M7/M8 on hold. No formal abandonment note. | Pre-alpha Blood `0.0.22` toolchain friction + massive doc/probe overhead (`STATUS.md` 56 KB) before a single real-device music run; superseded same day (Dec 25) by V4 pure Dart. |
| **V4** (`new/vehicoule`) | 2026-12-25 → 12-28 (4 d) | 6 / 6 | 8,735 (`docs/`: 2,210) | 33 | `docs/CORE_V2.md:5,22`: Dart core grew to `153,981` LOC across `322` files (`42` files ≥ 1k lines, `14` ≥ 2k lines). `experiments/core-languages/README.md` benchmarked C23/Zig/Dart. | Started as "keep it simple and boring" (`AGENTS.md:15`), exploded to 154k LOC in 3 days of agent generation, then forked into V5 rewrite before UI polish. |
| **V5** (`new/vehicoule-v2`) | 2026-12-28 → 12-29 (2 d) | 62 / 62 | 11,567 (`docs/`: 5,789) | 35 | `docs/baseline/pilot/LEDGER.md`: "Hold Wave 4 and keep V1 as the default." Diagnostic-only startup campaign (`+5.635 ms`, `+0.367 MiB`). | Over-engineered C23 pilot (23/29 ABI exports unused in `app/lib`), multi-account agent swarm (`Neon AGY 1/2/3`, `Mistral Max`), 52 commits in one day mostly on harnesses/docs/audits. |

### The Dec 13–14, 2026 Compose → Flutter Pivot (Fact vs Inference)

- **Written facts:** On `2026-12-13 11:52`, `1a19b41b` ("Adopt Compose Multiplatform and verify the shared player adapter on both hosts (#65)") updated `docs/UI-DECISION.md` and `docs/PLAN.md` to commit to CMP on Android and Desktop. Just **25h41m later**, on `2026-12-14 13:33`, `21c532ea` ("Prepare Flutter migration and scope UI-only CI checks (#67)") deleted `docs/UI-DECISION.md`, `docs/ANDROID-M3E.md`, and Compose skills (`-6,068` lines across 44 files) and declared Flutter the target UI. **Neither the commit message nor the diff in `21c532ea` states a technical failure, bug, or blocker in Compose.**
- **Also factual:** In the exact same repo's deleted `docs/UI-DECISION.md`, Compose had *won* the Android benchmark (`103.3 MB` PSS / `162 ms` TTFF / `0.0%` jank vs Flutter `225.8 MB` PSS / `209 ms` TTFF).
- **Inference:** The move was a preference/momentum pivot rather than an evidence-driven failure of CMP or Nucleus.

### Repeated Process Mistakes (with Numbers)

1. **Framework/core whiplash:** 5 UI stacks in V2 in 14 days; 4 repos/cores in 29 days (Rust → Blood → Dart → C23). Zero attempt survived to desktop Music v1.
2. **Documentation inflation:** `docs/` grew from `254` lines (V2) → `3,699` (V3) → `2,210` (V4) → `5,789` (V5); total markdown hit `11,567` lines in V5 (186 md lines per commit!).
3. **Agent-swarm & skill bloat:** `.agents/` grew `14` → `25` → `33` → `35` files; V5 formalized 4+ account roles (`CORE_V2.md:56-66`) and landed `52` commits in 24 h (`V2` landed `49` on Dec 24), outrunning human review.
4. **Tests/harnesses without a usable app:** V3 had `1,858` Flutter tests + `638` Blood tests with real-device audio/pickers still untested (`STATUS.md:11,35,53`); V4 had `3,310` tests over `154k` LOC before a stable release; V5 had 29 ABI exports with only 6 called by `app/lib` and a 48-launch campaign measuring an empty DB.
5. **Premature infrastructure & CI:** V2 built 899 lines of CI YAML, mutation testing, CodeQL for 3 languages, and multi-repo pin verification while `apps/desktop/Main.kt` was still 21 empty lines.
6. **Unnecessary compatibility & A/B layers:** V5 carried dual V1/C implementations, replay scripts, and migration code for a 3-day-old unpublished app (`SIMPLIFICATION_AUDIT.md:5`).

### 8 Checkable Working Rules for the New Repo

1. **Stack freeze for Music v1:** no UI, language, or runtime switch until a playable Android + macOS Music release is tagged.
2. **One repo, one build root:** single `settings.gradle.kts`, single `libs.versions.toml`, no sibling-core repos (only `vehicoule-plugins` stays external).
3. **Slice-first CI:** PR CI runs only format, compile, unit tests, and boundary check (< 5 min). No CodeQL/mutants/release automation before v0.1 ships.
4. **Docs cap:** `docs/` stays under 500 lines total (no `STATUS.md` diary, no wave ledgers). Delete obsolete docs in the same PR.
5. **No unused exports or A/B modes:** every public module API, native symbol, or flag must have a production caller in the same PR.
6. **File size ceiling:** flag PRs adding files > 500 LOC or diffs > 1,000 non-test LOC; split or justify.
7. **Real-device proof per milestone:** a milestone is not "Complete" until a release build runs on hardware (audible sound, restart restore, offline check) — never synthetic tests alone.
8. **Benchmark discipline:** measure release builds on AC power with populated data; never use debug/battery/empty-DB numbers to change architecture.

### Draft `AGENTS.md` (34 lines)

````markdown
# Vehicoule

Speak French with the user. Write code, docs, and commits in English.
Scope: local-first, streaming-first media app (Music first, then Video, then Books). Android + macOS first; Windows/Linux later; no iOS.

## Stack (frozen until Music v1 release)
- Pure Kotlin `:core` (no UI, Android, SQLite, FFM, or Nucleus imports).
- Compose Multiplatform `:ui` (Material 3 Expressive, English + French).
- `:data` SQLite, `:plugins` QuickJS (external `vehicoule-plugins` contract only).
- `:androidApp` Media3 `MediaSessionService`.
- `:desktopApp` Nucleus + GraalVM CE 25 native image (fallback: plain JVM) + LGPL libmpv.

## Rules
- Single Gradle root, single `gradle/libs.versions.toml`. Only `:desktopApp` may import `dev.nucleusframework.*` or libmpv FFM.
- Work in vertical slices tied to a runnable screen or sound on macOS/Android. No abstract frameworks ahead of a caller.
- Every public API/native symbol needs a production caller in the same PR. No A/B rewrite toggles or compat layers for unpublished data.
- Keep `docs/` under 500 lines total. Do not create status diaries, wave ledgers, or extra `.agents/` skills without being asked.
- Target files under 500 lines. Keep libmpv protocol lockdown (`protocol_whitelist=vehicoule` on both `stream-lavf-o` and `demuxer-lavf-o`), never `dlclose(libmpv)`, join the event thread before `mpv_terminate_destroy`, and keep `cocoa_set_mpv_handle` calling `mpv_destroy(ctx)` without Swift.
- Do not call a feature done until it runs on a real app build (audible playback, restart persistence). Debug/emulator/synthetic runs are labeled as such.
- Benchmarks: release build, AC power, populated fixture only.

## Verification
Enter `nix develop` (when present) and run:
```sh
./gradlew check
./gradlew :desktopApp:run                  # dev JVM loop
./gradlew :androidApp:assembleDebug        # Android APK
```
For desktop native-image changes, run `./gradlew :desktopApp:createGraalvmNativeDistributable` and launch the app.

## Git
Small PRs against `main`, focused on one change. Never force-push or commit generated binaries.
````

## 8. Open Questions

1. **V1 audit gap:** `~/Documents/vehicoule-v1` was blocked by the workspace hook — re-run with access to check V1's Kotlin FFM libmpv binding, event loop, and `spikes/*/RESULTS.md` before writing `:desktopApp`'s libmpv binding from scratch.
2. **Which QuickJS & SQLite JVM/native libraries?** Confirm exact libraries (and GraalVM CE 25 native-image compatibility, macOS arm64 + Linux + Windows artifacts, license).
3. **Nucleus 3.0.4 + JDK 25 FFM:** verify whether Nucleus `3.0.4` passes `--enable-native-access` and supports GraalVM 25 `reachability-metadata.json` `foreign` downcall/upcall entries (untested in V2).
4. **Windows/Linux LGPL libmpv packaging:** V2's `flake.nix` only builds `aarch64-darwin`. Decide later how Windows/Linux LGPL builds and source offers are produced (MSYS2/CI script vs Nix).
5. **Material 3 Expressive & CMP version parity:** confirm the latest CMP `1.13.x` / AGP `9.x` / Gradle `9.x` / Nucleus `3.0.x` matrix compiles cleanly in a single-root build.
6. **External `vehicoule-plugins` host contract:** confirm whether the new QuickJS host supports `host.fetch` synchronously/async (QuickJS microtask pumping) and whether the plugins need any host API beyond `host.fetch` + `host.log`.
7. **Media3 local-file & background permissions:** confirm Android 15+/targetSdk 37 notification/media permission requirements for foreground playback controls (`POST_NOTIFICATIONS` if showing notifications directly).
