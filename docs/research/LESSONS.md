# What the older versions taught

Take rules and tests, not files. Any copy of code is named and justified in the pull request. `SCOPE.md`, `ARCHITECTURE.md` and
`UI.md` win over everything in this folder: these studies were written before several decisions.

The studies about plugins and matching name providers, so they stay in the private plugin repository.

## Sources

On the owner's Mac, in `Developer/backup` (V1 is in `Documents`), read-only: never build in them, change them or delete them. File names below are unique in each:
`find <root> -name <file>`.

| Name | Folder | Language |
| --- | --- | --- |
| V1 | `vehicoule-v1` | Kotlin |
| V2 | `vehicoule` | Rust |
| V3 | `vehicoule-blood` | Blood |
| V4 | `new/vehicoule`, its UI only at `7310815` | Dart |
| V5 | `new/vehicoule-v2` | C23 |
| Trial | `new/vehicoule-next` | Kotlin, the version before this one |

Measured research is in V1 `spikes/*/RESULTS.md`.

## Playback (`1-playback`)

- **Take:** V5 queue, progress and start rules with their tests (`core/src/playback`, `core/tests/playback`); V1 `Media3Player.kt`,
  `LibMpvPlayer.kt`, `DesktopMediaControls.kt`; Trial `Queue.kt`, `SessionStore.kt`.
- Shuffle anchors the current entry. Edits made while shuffled survive turning it off. Duplicates move on their own.
- A `0 ms` tick before the player is ready must not overwrite the saved position. `seek(0)` is not "no seek".
- Seeking after the end on Media3 must reload. A session saved at the end restarts from zero.
- Closing before the session is restored must not save an empty queue.
- Give Media3 the current track and its neighbours only: 5,000 tracks froze the screen for 2.6 s.
- A play counts after 30 seconds or at the end. Listening time ignores seeks.
- A next track that fails to prepare waits 10 s instead of retrying on every tick.
- **mpv:** stop the event thread before destroying the player, release callbacks after that, never unload the library, never let
  an exception reach native code. One seek at a time. Restrict protocols in both `stream-lavf-o` and `demuxer-lavf-o`.
- **Native Mac app:** every native function or callback needs an entry in `reachability-metadata.json`. A missing one only shows in
  the native app, never on the regular JVM.

## Time to sound

Always send a range, even from byte 0. Media3 starts after 150 ms of buffer, 2,000 after a stall. Warm the plugin and its
connections, keep 4 idle ones. Fetch the next track's first 256 KB, and drop that when the user taps something else. mpv:
`cache-pause-initial=no`, `audio-buffer=0.05`.

## Library (`2-library`)

- **Take:** V1 `Identity.kt`, `LocalFileScanner.kt`, `AndroidLocalTagReader.kt`, `JvmLocalTagReader.kt`; V2 `db.rs` scan generations;
  Trial `Schema.sq`.
- A failed or revoked scan must not mark files missing. A new file at an old path never inherits the old one's likes.
- Import in batches: at most 5 lookups for 500 files. Keep the file descriptor open until the tags are read.
- Removing the second copy of a track in a playlist must not remove the first.
- A late event must not bring back cleared history.
- **Tests:** V4 `synthetic_library_generator.dart` (10,000 and 100,000 tracks).

## Network and plugins

- **Take:** V1 `HostAllowlist.kt`, `EgressClient.kt`, `Catalog.kt`, `Ed25519.kt` and their tests; V2 `client.rs` for ranges.
- OkHttp silently repeats a 503. Block private, NAT64, 6to4 and CGNAT addresses.
- A plugin may not claim a host error. One removed then listed again asks for consent again.
- A late answer to an old search is dropped.
- A positive lyrics offset is subtracted. Lyrics are shown synced only within 2 seconds of the track length.

## Downloads and images (`6-offline-artwork-sync`)

- **Take:** V4 `http_range_downloader.dart`; V2 `downloads.rs` (hash then rename, safe deletion); V1 `FileDownloadManagerTest.kt`,
  `ArtworkBounds.kt`.
- Ask for unencoded bytes, or gzip breaks resuming. A `200` answer to a resume restarts from zero, as does a weak or missing ETag.
- Progress stays in memory. A body shorter or longer than announced is a failure.
- Refuse giant images from their header, before decoding.
- Clean leftovers only after the database opened correctly.

## Backup

Restoring asks first, saves a copy, and never installs a plugin. Restoring twice adds nothing. Never paths, trust data or
stream addresses. **Take:** V1 `BackupReader.kt`, `LibraryBackup.kt`.

## UI (`5-ui`)

- Hand-made copies of official components looked wrong at once on the phone. Stretch overscroll deforms any custom clip.
- Refreshing progress four times a second is visible. Compute it on each frame.
- Trial on the Xiaomi 17: UI thread 0.66 ms, GPU 8 ms (median, not compiled ahead). The GPU is what to watch.

## Video and books (`7-video-books`)

- **Take:** V3 `video_catalog.blood`, `video_tracks.blood`, `books.blood`, `reading.blood`, `bookmarks.blood` (rules); V1
  `spikes/m2-desktop`, `spikes/m5-checks`; V4 `local_video_filename_parser.dart`, `cbz_natural_sort.dart`, `cbz_comic_info.dart`.
- R8 renames fields the subtitle library reads: test the release build. Preloading the next MKV erases current subtitles.
- Audio track 1 and subtitle track 1 are different things. Never free a frame still being read, even on a timeout.
- Finishing marks as finished and resets the position to zero, without deleting the progress.
- Two cuts of a film or two editions of a book never share progress.
- Refuse archives with `../`, links, bombs or a DOCTYPE before allocating.
- Changing the font size keeps the sentence, not the page number.
- V4's EPUB display dropped SVG and flattened tables: do not take it.

## Ways of working (`8-platform-postmortem`)

Five versions stopped before a finished app: the stack kept changing, the engine grew without a screen, and the documents
grew faster than the code. Hence: a frozen stack, one step at a time, few short documents.
