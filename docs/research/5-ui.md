# Audit 5: UI, Design System & Mockups

## 1. Verdict
- **Target look is coherent and salvageable**, with monochrome Zinc/Graphite chrome letting media carry color, but `renders_audit_v11` (all grey placeholders, zero real artwork) never validated color harmony, scrim contrast, or dynamic accent.
- **V1 (`vehicoule-v1`, 57,086 lines in `commonMain`) is mostly debt**, worth mining for only ~8 small pure-Kotlin/CMP pieces (keyboard shortcuts, artwork seed extractor, formatters, motion/reduced-motion preference, `ImportDirectionTest`, `SemanticsTestHarness`/`GoldenHarness`, M3E shape tokens).
- **V2 Kotlin (`apps/shared` + `apps/android`, 907 lines)** has the cleanest starter templates: `PlaybackUi.kt`, `LyricsTiming.kt` (+ test), `VehicouleTheme.kt`, `AndroidShell.kt`, and `MiniPlayer.kt`.
- **V4 (`7310815`, Dart/Flutter)** has the strongest design tokens (`tokens.dart`, `theme.dart`), G2 superellipse grammar (`g2.dart`), and battle-tested ideas for `EdgeTuck`, `PressSpring`, OkLab WCAG-clamped accent, and 3-detent player sheet — all port selectively after checking Compose M3E equivalents.
- **Ship Music on stock M3E first** with ~10–12 focused components; defer G2 superellipse clipping, scroll edge tucking, weighted carousels, and cross-universe Video/Books layouts until after Music works with real artwork.

---

## 2. Extracted Design System

### 2.1 Color Tokens (Zinc Light / Graphite Dark)
Four slightly diverged token tables exist across repos; pick **one** canonical set before writing UI.

| Role | Mockups canonical (`merge_all_v7.py:134-156`) | V4 `theme.dart:41-69` & V2 `docs/DESIGN.md` | V2 `VehicouleTheme.kt:34-67` |
|---|---|---|---|
| `bg/canvas` | `#ECEEF2` / `#0D0E11` | `#ECEEF2` / `#0D0E11` | `#E9ECF1` / `#0B0C0E` |
| `stage` (desktop center) | *not in map* (`bg/surface` used) | `#F6F7FA` / `#15171C` | *missing* |
| `bg/surface` | `#FFFFFF` / `#23252B` | `#FFFFFF` / `#23252B` | `#FFFFFF` / `#27292F` |
| `bg/miniPlayer` | `#FFFFFF` / `#3E414A` | `#FFFFFF` / `#3E414A` | *uses `bgSurface`* |
| `bg/tonal` | `#D3D8E2` / `#3E414A` | `#D3D8E2` / `#3E414A` | `#D3D8E2` / `#3E414A` |
| `bg/strong` / `fg/primary` | `#101114` / `#F6F7FA` | `#101114` / `#F6F7FA` | `#111215` / `#F4F6F9` |
| `fg/onStrong` | `#FFFFFF` / `#0D0E11` | `#FFFFFF` / `#0D0E11` | `#FFFFFF` / `#0B0C0E` |
| `fg/secondary` | `#464A54` / `#C7CBD4` | `#464A54` / `#C7CBD4` | `#454A54` / `#CCD1DC` |
| `track/inactive` | `#5D6270` / `#8A919C` | `#707783` / `#8A919C` | `#B8BFC9` / `#5D6270` |
| `border/subtle` (hairline) | `#D3D8E2` / `#5D6270` | `#D3D8E2` / `#32353E` | `#C4CAD6` / `#464A56` |
| `pillFill` / `bg/searchField` | `#D9DDE5` / `#303238` | `#DFE3EA` / `#2F323A` | *missing* |
| `bg/playerSheet` | `#DFE3EA` / `#23252B` (also `#DFE4ED` / `#15171C` in `rebuild_desktop.py:202`) | *uses `canvas`* | *missing* |
| Fixed dark cinema | `#0D0E11` / `#181B23` / `#23252B` / `#353B47`, ink `#F6F7FA` | *missing* | *missing* |
| Status (error / warn / ok) | `#C62828`·`#FF8A80` / `#9A5B00`·`#FFCA6B` / `#1B6E3C`·`#7AD9A0` | *missing* | *missing* |
| Reader paper / sepia | `#FAF7F0` / `#F0E4CE` (ink `#3A2D1E`); highlights `#F5D565` / `#7CC4FA` | *missing* | *missing* |
| Over-hero capsules | `#101114EB` fill, `#FFFFFF` ink (`build_players_av.py:667-670`); dark cinema badge `#0B0D12A8` rim `#FFFFFF30` (`build_players_av.py:984-985`) | *doc:* Zinc 0.70 / Graphite 0.78 (`docs/DESIGN.md:15`) | *missing* |

Note: `polish_all_g2.py:985-1020` shows an older monochrome-only pass (`#0B0C0E` / `#FFFFFF` status tokens, `#000000` desktop shell, `#1E2025` player sheet) superseded by `merge_all_v7.py`. Exact `.figcraft` archive values were **not checked** per instructions.

### 2.2 Radii, Spacing, Motion & Typography

| Category | Exact Values | Source |
|---|---|---|
| **Corner radii (G2 / dp)** | `banner 32`, `hero 28`, `capsule 27`, `pill 26`, `pillCompact 24`, `card 24`, `cover 20`, `chip 16`, `badge 12`, `groupInner 10`, `thumbInner 8`, `pressed 12`, `pressedTight 10`, `seamPressed 6`; concentric rule `inner = clamp(outer − pad, min 4, outer)` | V4 `app/lib/ui/design/tokens.dart:6-27` (identical in V2 Flutter `tokens.dart:6-27`); mockups use `cornerSmoothing = 0.8` (G2) or `0.6` (`polish_all_g2.py`, `build_m3e_pure_v7.py:708`) |
| **V1 M3E Shapes** | `MaterialScale`: `xs 8 / sm 12 / md 16 / lg 24 / xl 32`; semantic: `Playlist = Cookie9Sided`, `Mix = Sunny`, `Liked = Heart`, `PlayerDisc = Cookie12Sided`, `Artist = Circle`, `Album/Poster = 16`, `Thumbnail = 8` | `~/Documents/vehicoule-v1/app/ui/src/commonMain/kotlin/org/vehicoule/ui/design/theme/VehicouleShapes.kt:33-82` |
| **Spacing (dp)** | `gutterMax 16` (`>=1080: 28`, `>=600: 20`, narrow `min(16, max(12, (w-264)/2))`), `topChromeOffset 6`, `topCapsulePadding 3`, `topControlSize 48`, `topBarHeight 54`, `topHeaderClearance 66`, `groupGap 2`, `bentoGap 4`, `segmentGap 3`, `chipGap 8`, `shelfArtistGap 12`, `shelfCoverGap 12`, `headingBottom 12`, `sectionGap 24`, `feedBottom 24` | V4 `tokens.dart:30-53`. V1 grid (`VehicouleSpacing.kt:12-23`): `4/6/8/10/12/16/20/24/32/48`, `stroke 1`. |
| **Motion springs** | `pressDown = standardFastSpatial`, `pressRelease = expressiveFastSpatial`, `spatialStandard = expressiveDefaultSpatial`, `spatialFast = expressiveFastSpatial`, `effects = expressiveDefaultEffects`, `short = Durations.short4`, `shapeCurve = easeOutCubic` | V4 `tokens.dart:56-63` |
| **Font family** | V4/V1/V2 ship **Google Sans Flex** (`google_sans_flex.ttf` verified in V1 `composeResources/font/`; V4 uses `ROND` axis `28` if `size > 40` else `12` at `theme.dart:239`). Mockup scripts render **Roboto** (9–34 px). | V4 `theme.dart:239,346-374`; V1 `VehicouleTypography.kt` (opsz 11–57) |
| **Type scale (V4)** | `displayMedium 58/w700/-1.7`, `headlineLarge 30/w700/-0.9`, `headlineMedium 26/w700/-0.8`, `headlineSmall 24/w600/-0.8`, `titleLarge 22/w600/-0.6`, `titleMedium 16/w600/-0.15`, `titleSmall 14/w600/-0.1`, `bodyLarge 15/w400`, `bodyMedium 13/w400`, `bodySmall 12/w400`, `labelLarge 14/w600`, `labelMedium 12/w600`, `labelSmall 11/w700/+1.2`; lyrics mockups `25.5–28/w500–900` (`build_players_av.py:1390-1418`); tabular numerals (`tnum`) on clocks | V4 `theme.dart:346-374`; `rebuild_desktop.py:634-638` |
| **Mockup PNG dims** | Mobile `828×1834` px, Desktop `2160×1350` px, Tablet `1536×2048` px (logical dp not declared in the checked script snippets) | `renders_audit_v11/03_home_music_mobile/01_*.png`, `04_home_music_desktop/01_*.png`, `renders_final_verify/verify_final_tablet_home_zinc.png` |
| **Shell sizes & breakpoints** | V4: `medium 600`, `expanded 840`, `desktopAutoCollapse 1120`, `desktopWidePanel 1160`. V1 `VehicouleSizes.kt`: `row56`, `railCollapsed 80`, `railExpanded 220`, `paneCollapsed 80`, `paneExpanded 340`, `searchMax 520`, `contentMax 720`, `pageMax 840`, `touchTarget 48`. Mockup rail `256`/`80` px, `56×32` pill, `44` row, `40×40` toggle (`build_m3e_pure_v7.py`). | V4 `app_shell.dart:67-70,824-826`; V1 `VehicouleSizes.kt:7-17` |

### 2.3 Mobile vs Desktop Layout Rules & Component Inventory
- **Mobile:** Top floating capsules (`48` control + `3` padding = `54` height; universe switcher / Search + Settings). Single vertical feed; bottom docked mini-player (metadata pill + separate `54` play/pause progress ring button in V4, `68` ring / `56` button in V2 `MiniPlayer.kt:143-149`) above 3-icon `ShortNavigationBar` (`height 56`, labels hidden in V4 `theme.dart:262-263`). Full player is a bottom sheet with Now Playing / Lyrics / Queue modes.
- **Desktop:** Outer window (`bg/canvas`) hosts 3 panes: left `WideNavigationRail` (`256` expanded / `80` collapsed) with Home/Explore/Library + Settings at bottom; rounded center stage (`r=28`); right persistent Player pane (artwork, scrub bar, transport, inline Queue/Lyrics toggle). Search/Settings occupy the stage.
- **Core components across 30 families:** floating top capsule / split button / search field, 3-item bottom nav bar, wide nav rail (expanded/collapsed), mini-player + progress ring play button, full player sheet + lyrics viewport + reorderable queue, hero card / weighted carousel, square album/mix card, circular artist tile, 2:3 video/book poster card, grouped card list (`groupGap 2`, outer `24` / inner `10`), connected button group / filter chips, section header + see all, podium/chart card, genre tile, context menu sheet, onboarding modal, video cinema HUD + PiP + chapter ticks + subtitle pill, book/PDF reader floating capsule chrome, settings hub & sub-pages.

---

## 3. Critique of the Mockups (Most Important First)

All 30 numbered families in `~/Developer/new/designs/_work/renders_audit_v11/` and key renders in `renders_final_verify/` were inspected visually. Confirmed owner suspicions are marked **[CONFIRMED]**.

1. **Cross-cutting — Grey placeholders everywhere [CONFIRMED]** (`renders_audit_v11/*`, `renders_final_verify/*`). Zero real photography or album art exists in any render. White-on-artwork contrast, dark scrim opacity (`#000000BD`/`#000000CC`), and the `Adaptive artwork tint` setting in Settings were never judged visually. **Fix:** Before freezing tokens or player chrome, render Home, Detail, Mini-player, Full Player, and Lyrics with 6 real covers (neon, monochrome, pure white, busy illustration, dark portrait, wide 16:9 key art) in both Zinc and Graphite.
2. **Cross-cutting — Missing loading, error, offline & unavailable states** (all 30 families). Only `first_use` in Library (`11_library_music_mobile`) and `search_no_results` (`verify_final_search_no_results_mob.png`) exist. There are no skeletons, shimmers, offline banners, plugin failure cards, revoked-folder errors, or unplayable-track rows. **Fix:** Design 4 reusable state templates once (shimmer skeleton matching real card geometry, inline error + retry, persistent subtle offline banner, disabled/unavailable track row) and verify them in both themes.
3. **`02b_shell_states_desktop` — Collapsed music rail overloaded [CONFIRMED]** (`07_04_both_collapsed_zinc.png`). The 80 px right pane crams 11 controls (expand, artwork, rotated vertical "Track title/Artist", pause, prev, next, heart, shuffle, repeat, lyrics, volume, devices). Rotated text is hard to scan and controls crowd touch/click targets. **Fix:** Cut collapsed rail to 4 items: expand toggle, artwork thumbnail, play/pause progress button, and skip next (plus optional favorite on hover). Move shuffle/repeat/lyrics/volume/devices behind expand or popover.
4. **Cross-cutting — Surface polarity inversion mobile vs desktop [CONFIRMED]** (`03`/`05`/`11`/`19` vs `04`/`06`/`08`/`10`/`12`/`14`/`16`/`20`). Mobile puts `#FFFFFF` cards on `#ECEEF2` canvas; desktop wraps a rounded white stage on `#ECEEF2` and puts grey cards inside it. Worse, `30_settings_desktop/01_*` inverts *back* (flat white sub-nav + white cards on `#ECEEF2`) and moves Settings up under Library; `verify_final_settings_plugins_desk.png` fixes the floating rounded panes and keeps Settings at bottom. **Fix:** Pick one rule across all desktop screens (use `stage #F6F7FA` with `#FFFFFF` cards inside on Zinc, `#15171C` stage with `#23252B` cards on Graphite, matching `theme.dart:41-69`), and lock Settings at rail bottom.
5. **`03`, `05`, `11`, `17`, `19` — Mini-player overlaps/clips bottom content.** `03_home_music_mobile/01_*` clips 3rd `On repeat` row; `05_explore_music_mobile` pushes `New releases` titles behind the mini-player; `11_library_music_mobile/01_*` cuts `Recent imports` row 3 in half; `17_search_mobile/05_*` shows a lyric card border beneath the mini-player; `19_detail_music_mobile/01_*` hides track 8 while track 9 peeks below the mini-player. **Fix:** Add explicit bottom `contentPadding` = `navBarHeight + miniPlayerHeight + 16 dp` + optional fade mask only at the true scroll edge.
6. **`25_players_mobile` & `26_players_desktop` — Dark lyrics canvas inside Zinc light mode** (`05_03_music_player_lyrics_zinc.png`, `11_05_music_lyrics_center_stage_zinc.png`). Switching only the lyrics backdrop to dark navy while keeping surrounding Zinc light chrome, pills, and bottom bars creates harsh glare and breaks theme polarity. **Fix:** Either follow Zinc light (dark ink on `bg/playerSheet` or softly tinted light cover backdrop) or flip the entire player surface and status bar icons together when lyrics mode is active.
7. **`07_explore_video_mobile` & `09_explore_books_mobile` — Duplicated category filter [CONFIRMED]** (`07_explore_video_mobile/01_*`, `09_explore_books_mobile/01_*`). Video Explore repeats `Films | Series | Anime` above the chart *and* beside `Premieres`; Books Explore repeats `Books | Manga | Audio`. Desktop (`08`, `10`) avoids this with side-by-side charts. **Fix:** Promote the segmented filter to a single sticky control directly under the top bar on mobile, driving the whole Explore feed (or scope the chart filter with a distinct label like `Trending in:`).
8. **`17`/`18` Search & `final_verify` — Drift & filter inconsistency.** `17_search_mobile` and `18_search_desktop` swap `Albums`/`Artists` order; `verify_final_search_no_results_mob.png` switches from connected button group (`17`) to pill chips. **Fix:** Standardize one filter order (`All / Tracks / Albums / Artists / Playlists`) and one component (M3E `SingleChoiceSegmentedButtonRow` or filter chips — not both).
9. **`19_detail_music_mobile` vs `20_detail_music_desktop` — Missing track metadata & actions.** Mobile album detail lacks track durations and overflow (`⋮`) menus present on desktop (`20`) and in `verify_final_players_music_now_zinc.png`. **Fix:** Include right-aligned tabular durations (`tnum`) and a `48 dp` overflow icon button on every track row.
10. **`25_players_mobile` — Queue sheet drag handle collision** (`03_02_music_player_queue_zinc.png`). The handle collides with the camera cutout; `verify_final_players_music_now_zinc.png` fixes this. **Fix:** Respect `statusBarsPadding()` above the sheet header/handle; never place drag affordances inside safe-area insets.
11. **`27`/`28` Reader — Divergent chrome & control naming.** Floating shadowed capsules differ from Video Cinema (`25`/`26`); `Layout` switches between `Narrow | Medium | Wide` and `2 pages | Scroll`; text size uses `A-/A+` vs `-/+`. **Fix:** Defer reader polish until Books phase, but unify layout & font-size labels in a single spec.
12. **`30_settings_desktop` & `verify_final_settings_plugins_desk.png` — Wrong icons & stale onboarding.** `Storage` uses a list icon and `Playback` uses a bar-chart icon; `verify_final_ov_mob_onboarding_zinc.png` shows "Default sources / Music, video, and books catalogs enabled", contradicting local-first / no-account / plugin-first direction. **Fix:** Use `Storage`/`HardDrive` and `Tune`/`GraphicEq` icons; replace onboarding copy with "Add local folder" + "Install a plugin" (skip allowed).
13. **Cross-cutting — Mixed OS status bars & Explore genre density.** Families `01/03/05/11/19` draw Android-style status bars while `17/21/23/25/27/29/final_verify` draw iOS-style bars; mobile Explore (`05/07/09`) flattens Genres to 1 banner row vs desktop's 4×2 grid. **Fix:** Remove iOS chrome (no iOS target) and render genres as a 2-column grid on mobile.
14. **Design drift:** `renders_final_verify` (Dec 28) supersedes `renders_audit_v11` (Dec 27) for Settings shell, player handle/actions, and search chips — archive or tag one baseline before coding.

---

## 4. Take (Reusable Code)

| Action | Item & Source | Rough Size | Problems Found / Adjustments Needed |
|---|---|---|---|
| **COPY** | V2 [`PlaybackUi.kt`](~/Developer/vehicoule/apps/shared/src/commonMain/kotlin/org/vehicoule/shared/player/PlaybackUi.kt) | 84 lines | Clean split of `player`, `queue`, and high-frequency `playhead` `StateFlow`s + `PlayerIntent` sealed interface. Rename Rust comment & adapt to pure Kotlin core contract. |
| **COPY** | V2 [`LyricsTiming.kt`](~/Developer/vehicoule/apps/shared/src/commonMain/kotlin/org/vehicoule/shared/player/LyricsTiming.kt) + [`LyricsTimingTest.kt`](~/Developer/vehicoule/apps/shared/src/commonTest/kotlin/org/vehicoule/shared/player/LyricsTimingTest.kt) | 41 + 34 lines | Verified pure Kotlin LRC parser (repeated timestamps, `[offset:]`, skips invalid) + binary-search `activeLineAt`. Move to pure Kotlin core; check if word-level/enhanced LRC is needed later. |
| **COPY** | V2 [`VehicouleTheme.kt`](~/Developer/vehicoule/apps/shared/src/commonMain/kotlin/org/vehicoule/shared/theme/VehicouleTheme.kt) | 198 lines | Clean KMP `MaterialExpressiveTheme` wrapper. Update hexes to match canonical Zinc/Graphite table (§2.1) and add `stage`, `miniPlayer`, `pillFill`, `status/*` roles. |
| **COPY** | V1 [`DesktopKeyboardShortcuts.kt`](~/Documents/vehicoule-v1/app/ui/src/commonMain/kotlin/org/vehicoule/ui/chrome/DesktopKeyboardShortcuts.kt) | 171 lines | Handles macOS `Cmd` vs Win/Lin `Ctrl`, preview vs bubble fallback, `isTextInputActive` guard, and `includeDesktopVolumeKeys` for Android tablets. Check `Key.Comma` (Settings) — V4 has it (`app_shell.dart:380`), V1 uses `Cmd+5`. |
| **COPY** | V1 [`ArtworkPalette.kt`](~/Documents/vehicoule-v1/app/ui/src/commonMain/kotlin/org/vehicoule/ui/design/artwork/ArtworkPalette.kt) + [`ArtworkSeedExtractor.kt`](~/Documents/vehicoule-v1/app/ui/src/commonMain/kotlin/org/vehicoule/ui/design/artwork/ArtworkSeedExtractor.kt) (+ android/jvm/jvmCommon actuals) | 98 + 135 + 77 lines | Solid Coil 64×64 software-bitmap sampling off main thread + bounded 64-entry LRU + MCU Celebi/Score + low-chroma fallback. Depends on `com.materialkolor` + Coil3; compare against V4's lighter OkLab WCAG-clamped extractor before keeping MCU. |
| **COPY** | V1 [`Format.kt`](~/Documents/vehicoule-v1/app/ui/src/commonMain/kotlin/org/vehicoule/ui/common/format/Format.kt) | 102 lines | Fixes `75:00` vs `1:15:00` and byte rounding. Quirk: `asDecimal()` hardcodes French comma `,` even in English (`Format.kt:99-102`) — pass decimal separator from locale/resources. |
| **COPY** | V1 [`ImportDirectionTest.kt`](~/Documents/vehicoule-v1/app/ui/src/jvmTest/kotlin/org/vehicoule/ui/ImportDirectionTest.kt) | 118 lines | Simple regex tier-check test preventing upward imports from `design/` and `common/`. Rewrite package table for the new repo. |
| **COPY** | V1 [`SemanticsTestHarness.kt`](~/Documents/vehicoule-v1/app/ui/src/jvmTest/kotlin/org/vehicoule/ui/testing/SemanticsTestHarness.kt) + `GoldenHarness.kt` | 366 + 521 lines | Solves merged vs unmerged tree bugs, exact vs contains text, explicit `settleFrames`, and asserts semantics actions return `true` (`UI_CONVERGENCE.md §14.1`). Trim `GoldenHarness` fixtures to avoid V1's 57-golden bloat on day 1. |
| **PORT** | V2 [`AndroidShell.kt`](~/Developer/vehicoule/apps/android/app/src/main/java/org/vehicoule/AndroidShell.kt) + [`MiniPlayer.kt`](~/Developer/vehicoule/apps/android/app/src/main/java/org/vehicoule/MiniPlayer.kt) | 346 + 165 lines | Clean stock M3E (`ShortNavigationBar`, `SplitButtonLayout`, `FloatingActionButtonMenu`, `SearchBarDefaults.InputField`, `CircularProgressIndicator` ring around `FilledIconButton`). Move to `commonMain` (replace `R.*` with Compose Resources) and check `Scrim` API availability in CMP. |
| **PORT** | V1 [`VehicouleShapes.kt`](~/Documents/vehicoule-v1/app/ui/src/commonMain/kotlin/org/vehicoule/ui/design/theme/VehicouleShapes.kt) + [`VehicouleSizes.kt`](~/Documents/vehicoule-v1/app/ui/src/commonMain/kotlin/org/vehicoule/ui/design/theme/VehicouleSizes.kt) + [`VehicouleMotion.kt`](~/Documents/vehicoule-v1/app/ui/src/commonMain/kotlin/org/vehicoule/ui/design/theme/VehicouleMotion.kt) (reduced-motion part) | 84 + 17 + ~90 lines | Observable `LocalReducedMotionOverride` + desktop preference fixes snapshot invalidation bug (MOT-4). Check `MaterialShapes` (`Cookie9Sided`, `Sunny`, `Heart`, `Cookie12Sided`) availability in current CMP M3E release. |
| **PORT** | V4 `7310815:app/lib/ui/design/tokens.dart` + `theme.dart` | 70 + 376 lines | Exact canonical Zinc/Graphite colors, G2 radius scale, spacing grid, responsive `gutter()`, and `Google Sans Flex` `ROND` axis config. |
| **PORT** | V4 `7310815:app/lib/ui/design/artwork.dart` (`extractAccentFromRgb`) | ~100 lines | Pure-math OkLab chroma-averaging + multi-surface WCAG contrast clamping (4.5:1 text / 3.0:1 UI), strided to ≤1024 px. Simpler & zero extra deps vs `materialkolor`; works in pure Kotlin. |
| **PORT** | V4 `7310815:app/lib/ui/player/lyrics_view.dart` (clock binding) + V1 [`LyricsState.kt`](~/Documents/vehicoule-v1/app/ui/src/commonMain/kotlin/org/vehicoule/ui/state/lyrics/LyricsState.kt) | ~100 + 138 lines | V1 cleanly cancels stale jobs and avoids duplicate reloads; V4 binds active line directly to smooth playback clock without rebuilding the whole player. Full `lyrics_view.dart` (719 lines) not audited in full. |
| **PORT** | V1 `VehicouleTypography.kt` (opsz family wiring) + `google_sans_flex.ttf` | 131 lines | Real variable font bundled in V1; note `UI_CONVERGENCE.md` TOK-3 flagged `opsz 14` misuse on display scale — verify optical-size axis values when porting. |
| **IDEA** | V4 `7310815:app/lib/ui/design/g2.dart` (`GroupedList`, `GroupedCardItem`) | 154 lines | Clean outer `24` / inner `10` grouped rows with `2 dp` gap; in Compose start with `RoundedCornerShape` and only add custom superellipse if visual diff justifies it. |
| **IDEA** | V4 `7310815:app/lib/ui/design/edge_tuck.dart` | 640 lines | Zero cost when inside viewport; clips/fades only the 1–2 rows crossing scroll edge and syncs focusability. Too complex for v0 — add only if flat scroll clipping looks harsh. |
| **IDEA** | V4 `7310815:app/lib/ui/design/press.dart` (`PressGuard`, `PagePointers`) | 635 lines | Cancels retained pointers on page switch and resets gestures if row identity changes under a held finger. Worth adopting as a small Compose modifier once real scrolling lists exist. |
| **IDEA** | V4 `7310815:app/lib/ui/player/mobile_player_sheet.dart` | 1008 lines | Unbounded 3-detent spring (`-1` dismiss/stop, `0` mini-player, `1` full player) with `reducedMotion` check. Full gesture physics not audited in detail; note `docs/DESIGN.md:54` says swipe-to-stop was deferred in V2. |
| **IDEA** | V4 `7310815:app/lib/ui/design/play_progress_button.dart` | 471 lines | Concentric progress ring reading `ValueListenable`/clock repaint without recomposing parent; V2 `MiniPlayer.kt:132-146` proves stock `CircularProgressIndicator` handles this in 15 lines. |
| **IDEA** | V2/V3 [`player_contrast_test.dart`](~/Developer/vehicoule/apps/flutter/test/player_contrast_test.dart) & [`shell_accessibility_test.dart`](~/Developer/vehicoule/apps/flutter/test/shell_accessibility_test.dart) | *skimmed* | Good test strategy: automated WCAG contrast assertions across animated transitions + large-text/reduced-motion/FR-EN shell checks. |
| **IDEA** | V1 `app/ui/ui-debt-budget.txt` + `strings_*.xml` (EN/FR split) | 12 xmls/locale | Automated debt ratchet (`accent_literals = 0`, `content_descriptions_hardcoded = 0`) + feature-scoped EN/FR Compose Resources. (V1 `accent_literals` regex caught accented French only, not English literals.) |

---

## 5. Drop (Do Not Bring Back)

- **V1 `AppContainer.kt` (1,799 l), `VehicouleMobileShell.kt` (1,630 l), `MobilePlayerOverlay.kt` (1,006 l), `VehicouleMobileMiniPlayer.kt` (930 l), `VehicouleDesktopTopBar.kt` (900 l, 35 params):** Monolithic god-files with tangled state and duplicated chrome (`UI_CONVERGENCE.md` CMP-12).
- **V1 `AnimatedPlayerVectorIcon.kt` (1,247 l) & `AnimatedRailVectorIcon.kt` (704 l):** Nearly 2,000 lines of hand-coded vector morphs; use stock Material icons + simple `Crossfade`/shape morphs.
- **V1 `PlayerQueueView.kt` (1,130 l):** Hand-rolled `detectDragGestures` + manual `dragDeltaY` offset math (lines 483–871) with 48 dp target hacks and duplicate undo pills (`UI_CONVERGENCE.md` PLR-4). Use a small Compose drag-reorder helper or library when needed.
- **V1 frosted glass / `BackdropFilter` chrome:** `docs/UI_CONVERGENCE.md` already slated ~2,228 lines for deletion; `docs/DESIGN.md:15` explicitly bans `BackdropFilter` to keep offscreen blur passes at 0.
- **V1 duplicated design debt:** 5 grid ladders, 4 artist tiles, 3 row builders, 10 plural rules, 35 `luminance() < 0.35f` checks, 1,953 spacing literals vs 5 tokens (`UI_CONVERGENCE.md §11`).
- **V1 "welded" mini-player & wavy progress bar conflict:** V1 `PLAN.md §7.2` welded the mini-player (gap 0) and rejected wavy bars, whereas mockups and V2/V4 use the floating/detached mini-player with separate circular play-progress ring. Follow the mockups / V2/V4.
- **V1 `ExploreModels.kt` (1,070 l) & `VehicouleAlbumCarousel.kt` (434 l) / V4 `weighted_card_carousel.dart` (1,207 l):** Premature complexity and editorial builders carrying hardcoded UI strings; use stock `HorizontalMultiBrowseCarousel` or plain `LazyRow`.
- **V1 57-file golden matrix on day 1:** High maintenance before real artwork exists; start with ~6–10 high-value goldens (Home, Library, Detail, Mini, Full Player, Lyrics, Empty, Error × Zinc/Graphite).
- **V2/V3 Flutter duplicate code:** `diff -rq` proved V2 and V3 `apps/flutter/lib` differ only in `blood/blood_host.dart` and `main.dart`. V2 `strings.dart` (ternary `_fr ? ... : ...`) should **not** be copied — use Compose Resources (`values/` + `values-fr/`).
- **V4 `connected_button_group.dart` (184 l) custom `PressSpring` flex math & `music_components.dart` (1,849 l) / `app_shell.dart` (1,537 l):** Not checked line-by-line for `music_components.dart`, but M3E provides stock `ButtonGroup` / `SegmentedButton`; rebuild screens cleanly on M3E.

---

## 6. Component Map (Mockup → Compose M3E vs Custom)

| Mockup Component | Stock M3E / Compose | Custom? | Notes |
|---|---|---|---|
| Bottom navigation bar (3 icons) | `ShortNavigationBar` + `ShortNavigationBarItem` | Stock | Proven in V2 `AndroidShell.kt:179-192`. |
| Desktop left rail (256 / 80 dp) | `WideNavigationRail` + `WideNavigationRailItem` | Stock (thin wrapper) | Pin Settings at bottom; keep `Toggle` at 40–48 dp. |
| Search input & header bar | `SearchBarDefaults.InputField` | Stock | Proven in V2 `AndroidShell.kt:324-344`. |
| Top action cluster (Search + Settings) | `SplitButtonLayout` / `ButtonGroup` | Stock | Proven in V2 `AndroidShell.kt:268-300`. |
| Universe switcher (Music/Video/Books) | `SmallExtendedFloatingActionButton` + `FloatingActionButtonMenu` or `DropdownMenu` | Stock | V2 uses `FABMenu` (`AndroidShell.kt:149-168`); verify downward expansion UX on phones. |
| Filter chips / category tabs | `SingleChoiceSegmentedButtonRow` or `FilterChip` | Stock | Pick **one** across Search, Explore, Library (fixes §3 #8). |
| Buttons, toggles, play/pause morph | `FilledIconButton` (`shapes` + `pressedShape`), `IconToggleButton` | Stock | Proven in V2 `MiniPlayer.kt:119-160`. |
| Playback scrub bar & volume slider | `Slider` (straight track; owner rejected wavy in V1 `PLAN.md §7.2`) | Stock (small theme) | Read `playhead` `StateFlow` inside leaf composable to limit recomposition. |
| Loading spinner & skeletons | `LoadingIndicator` (M3E) + shimmer `Box` | Stock + tiny shimmer | Only 1 shimmer primitive matching real card geometry. |
| Dialogs, context menu, undo toast | `ModalBottomSheet`, `DropdownMenu`, `SnackbarHost` | Stock | Enforce D-18: reversible → undo snackbar; irreversible → confirm dialog. |
| **Mini-player bar + play progress ring** | `Surface` + `CircularProgressIndicator` + `FilledIconButton` | **Light custom** | ~100 lines. Compose already supports this (V2 `MiniPlayer.kt`). |
| **3-detent expandable player sheet** | None (stock `BottomSheetScaffold` lacks mini↔full morph + swipe-down stop) | **Custom** | Keep simple first (tap to expand + `ModalBottomSheet` or `AnchoredDraggable`). Add continuous artwork morph later. |
| **Synced lyrics viewport** | `LazyColumn` + clock-driven active index | **Custom** | ~150–200 lines using `LyricsTiming.kt`. Keep light backdrop in Zinc mode! |
| **Reorderable queue list** | `LazyColumn` + drag gesture or small reorder lib | **Custom** | ~150–200 lines; decouple from scroll, explicit 48 dp drag handle, undo on delete. |
| **Grouped card list (`24`/`10`, `2 dp` gap)** | `Column` / `LazyColumn` + computed `RoundedCornerShape` | **Light custom** | ~60 lines (`GroupPosition` helper from V4 `g2.dart`). |
| **Hero / album / artist / poster cards** | `Card` + `Image` (Coil3) + `MaterialShapes` | **Light custom** | ~4 reusable card composables; `HorizontalMultiBrowseCarousel` or `LazyRow` for shelves. |
| **Artwork palette / dynamic accent** | None | **Custom** | ~100 lines pure Kotlin OkLab (`artwork.dart`) or `materialkolor`. |
| **G2 superellipse clip & EdgeTuck** | None (`RoundedCornerShape` is circular) | **Defer (Custom)** | High complexity / low v0 payoff. Defer until core Music ships. |
| **Video cinema HUD & Book/PDF reader** | None | **Defer (Custom)** | Out of Music-first scope. |

---

## 7. Recommended Order of Screens & Smallest Component Set (Music v1)

**Screen build order:**
1. **Design-system gallery / debug screen** (Zinc + Graphite side-by-side, real test artwork, empty/loading/error/offline states, EN + FR). Catches contrast and token bugs before building screens.
2. **App Shell** (mobile `ShortNavigationBar` + top bar; desktop `WideNavigationRail` + rounded stage + right player pane slot + keyboard shortcuts `Cmd/Ctrl+K`, `Cmd/Ctrl+,`, `Space`, `L`, `Esc`).
3. **Persistent Mini-Player + Full Player (Now Playing)** (real audio via Media3/libmpv, straight `Slider`, play/pause ring, shuffle/repeat/like, dedicated Stop action).
4. **Queue view** (shared list inside Full Player sheet / desktop right pane, tap to jump, remove with undo, drag-reorder).
5. **Synced Lyrics view** (clock-driven `LyricsTiming`, tap-to-seek, manual-scroll detach + recenter pill, plain-text/unavailable/offline states).
6. **Music Library** (first-use local folder picker + empty/revoked-folder states, Liked Tracks, Albums, Artists, Playlists, Local Files, Downloads).
7. **Album / Artist / Playlist Detail** (one shared detail scaffold with durations, overflow menu, play/shuffle CTA, multi-disc headers).
8. **Search** (instant local + plugin search, single filter bar, no-results & offline states).
9. **Music Home** (resume hero + mixes + recent plays — built *after* Library/Detail so it has real data and real artwork).
10. **Music Explore** (charts, genres 2-col mobile / 4×2 desktop, new releases — single sticky filter).
11. **Settings** (Appearance: System/Zinc/Graphite + Adaptive artwork tint, Language EN/FR, Local Folders, Plugins, Storage, Playback, Reduced Motion).

**Smallest component set (12 items):**
1. `VehicouleTheme` + Zinc/Graphite/shape/spacing/motion tokens
2. `ArtworkImage` (Coil3 wrapper + placeholder + fallback + optional OkLab accent hook)
3. `GroupedCardList` / `GroupedCardRow` (`24`/`10` radii, `2 dp` gap)
4. `TrackRow` (artwork, title, artist, tabular duration, optional playing indicator, `48 dp` overflow)
5. `MediaCard` (square album/mix, circle artist; poster later) + `SectionHeader`
6. `StateView` (`LoadingSkeleton`, `EmptyState`, `ErrorCard` + retry, `OfflineBanner`)
7. `PlayProgressButton` (stock `CircularProgressIndicator` + `FilledIconButton`)
8. `MiniPlayer` (surface pill + `PlayProgressButton`)
9. `FullPlayer` (artwork, scrub bar, transport `ButtonGroup`, header actions)
10. `LyricsView` (clock-driven `LazyColumn` + recenter button)
11. `QueueView` (reorderable `LazyColumn` + undo snackbar)
12. `AppShell` (mobile top capsules + `ShortNavigationBar`; desktop `WideNavigationRail` + stage + right pane)

---

## 8. Open Questions for the Owner

1. **Canonical palette & font:** Confirm V4/mockups (`#ECEEF2`/`#0D0E11`, `#FFFFFF`/`#23252B`, `#3E414A` dark mini-player) over V2 `VehicouleTheme.kt` (`#E9ECF1`/`#0B0C0E`), and confirm **Google Sans Flex** bundling/licensing for desktop + Android.
2. **Dynamic artwork accent:** Pure neutral chrome (V2 `DESIGN.md`) or subtle artwork-tinted accents (V1 `PLAYING_ARTWORK`, Settings toggle `Adaptive artwork tint`, V4 OkLab extractor)? If enabled, default ON or OFF, and scoped to player only or whole app?
3. **Lyrics backdrop in Zinc light mode:** Keep Zinc light (`bg/playerSheet` + dark ink) or intentionally go dark cinema (requires flipping surrounding top/bottom chrome & status bar together)?
4. **Collapsed desktop right pane:** Approve cutting from 11 controls + rotated text down to 4 (expand, artwork, play/pause, next)?
5. **Player header actions & overflow:** V1 explicitly banned an overflow menu and kept a dedicated Stop button (`PLAN.md §7.2`); mockups/V2 show favorite, playlist-add, download. Which exact set stays in Music v1?
6. **G2 superellipse corners:** Are circular `RoundedCornerShape`s acceptable in Compose v1, or is custom superellipse rendering a hard requirement?
7. **Desktop keyboard shortcut for Settings:** V1 maps `Cmd+5` (`DesktopKeyboardShortcuts.kt:125`); V4 maps `Cmd+,` (`app_shell.dart:380`, standard macOS). Use `Cmd+,` (Ctrl+,) or both?
8. **Onboarding flow:** Replace "Default sources enabled" (`verify_final_ov_mob_onboarding_zinc.png`) with an optional "Add local folder / Install plugin" first-run sheet?
