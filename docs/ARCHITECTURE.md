# Vehicoule: architecture

How `SCOPE.md` is built. Claims marked **to prove** have not run yet.

## Stack

| Part | Choice |
| --- | --- |
| Language | Kotlin only, settled on 2026-12-29 against Rust, C23, Zig and Odin |
| UI | Compose Multiplatform, official Material 3 Expressive |
| Android | Media3 in a media session service |
| Mac | Nucleus, GraalVM native image, libmpv through Java FFM |
| Data | bundled SQLite with SQLDelight |
| Network, images, pages | OkHttp behind our own interface, Coil, Navigation 3 |
| Plugins | TypeScript bundles run by QuickJS |

Frozen. Only a failed proof or a measured block reopens a line.

## Modules

```
android, desktop       start the app and connect the pieces. Media3 / mpv and window.
   |         |
  app      engine      screens, shared by both / everything that is not UI
  |   \   /
design  api            theme and rare custom parts / the border: plain types and interfaces
```

- `app` and `engine` never see each other. Both only know `api`, and the build enforces it.
- `engine` and `api` are common Kotlin code. What depends on a system (HTTP client, files) sits in small adapters.
  Tests run in seconds without a phone. Nothing in it knows Compose.
- CI also compiles that common code for iPhone. Nothing is shipped for it, but the compiler then refuses Java-only code.
- `design` knows nothing about music, video or books. The build fails on any other dependency.
- A test refuses any provider name in the code.
- No injection library, no ViewModel: `android` and `desktop` each create one `Engine` and pass it down.

## Replacing a piece

Any side can be rewritten, in Rust or anything else, without touching the other.

- `api` holds plain data and interfaces only: no type from SQLite, OkHttp, Media3, QuickJS or Compose.
- Calls are few and large: a list crosses the border in one go, never row by row. That is what makes another language viable.
- A saved description of `api` is checked by CI, so the border never changes by accident.
- Screens are built and tested on the real engine too, with made-up plugins and folders: a demo one, written apart, behaved differently.
- What outlives any rewrite: the SQL schema, the TypeScript plugins, the link and backup formats, and test cases for the
  rules kept as data files.

## What the UI sees

One `Engine` interface in `api`, with six parts: `library`, `player`, `online`, `downloads`, `plugins`, `settings`. Sharing is in
`library`, backup in `settings`. Choosing tracks and subtitles of a video joins in step 4, the reader in step 5.

- Three forms only: a flow for what changes, a suspend function for a question, a plain function for a player command. None blocks
  the caller and none throws: a problem is a value.
- Likes, ticks, progress and downloads are apart from the lists, so that a tap never rebuilds a list.
- The playback position is not a state that ticks. The player gives a position, a time and a speed; the bar and the ring
  compute their value on each frame. Movement is continuous and nothing recomposes.
- Errors are a short closed list: offline, unavailable, too many requests, not found, plugin failed, no space. The UI writes the
  words.

## Items

```
item      our own ID, universe, kind, section, title, creators, duration, public codes, parent
source    item -> a file, or a plugin and its ID there
```

- An item is saved the first time the user touches it. Before that it lives in memory, and the UI gives it back whole.
- The same item keeps the same ID everywhere, even before it is saved: from a plugin, it is computed from the plugin's name and its
  ID there (a name-based UUID); from a file, it is random, so a new file at an old path never inherits its likes.
- Likes, lists, history and progress point to the item, never to a source.
- To open an item, the engine takes the first that works: download, local file, plugins in the user's order.
- Removing or disabling a plugin stops what is still opening through it, and the next is tried. What already plays goes on.
- **One description format** (kind, title, creators, duration, codes) serves matching, sharing, backup, and sync later.

## Suggestions

Home proposes what the user has, by simple rules, without network and without a model. One light read of the library, then a function that
only chooses ids. Only what was there, played and liked before today counts, and the order is drawn from the day: nothing moves while one
listens, and it is different tomorrow. Only the last added albums show at once, and the first day counts everything. What nothing can open is
left out. A song of the library that plays does not read it again: a small count says that nothing of before today has changed.

## Matching

Plugins return candidates; only the engine decides. Public codes first, then normalised title, creators and duration.
Result: sure, doubtful, or none. Doubtful asks the user, and the answer is remembered. Candidate keys include every sure match.
It runs when an item is opened, and in the background after a change of provider. Tested on V1's 306 tracks and its held-out set.
An accent does not make another name, a mark that makes another letter does. A wrong automatic match is worse than a question: target
under 1 % wrong. Two items may have the same source. An item found again keeps its ID; one that joined another leads to it for ever.

## Plugin contract

`contract/contract.ts` and `docs/CONTRACT.md` in the plugin repository are the reference. This is only a summary.

Six methods, all optional. The manifest says which exist, for which universe, and which hosts are contacted.

| Method | Gives |
| --- | --- |
| `search` | items for a query |
| `browse` | rows and categories: the plugin's home, its explore page, or one category |
| `details` | one item with its content: album tracks, episodes, chapters |
| `radio` | items that follow a given one |
| `open` | the files behind an item: audio, video, subtitles, EPUB, PDF, pages |
| `lyrics` | candidates |

- `open` is the same for a song, a film and a manga. Playing, reading and downloading all start from it.
- Every list has the same shape and the same way to ask for more. Errors are codes, never text to interpret.
- Example answers in JSON are tested on both sides, so they cannot drift apart.

**Safety.** A plugin gets `fetch` and `log`, nothing else. HTTPS only, declared hosts only, never private addresses. What it returns
is checked before use. A tap goes before background work. After "too many requests" a plugin rests 30 s, doubled in a row up to 10 min.

| Limit, per call | |
| --- | --- |
| Memory, stack | 32 MB, 512 KB |
| Computing without asking anything, whole call | 2 s, 30 s |
| Requests, at once, time for each to its last byte | 64, 8, 15 s or what the plugin asks |
| One answer from the network, all of them with the requests | 4 MB, 16 MB |
| What it returns | 2 MB, in as many items as that holds |
| Calls at once, of one plugin | 3, 2 |

Some built-in functions of QuickJS cannot be interrupted. The engine then leaves such a script behind, at the cost of one busy thread, and
does not run that plugin again before the script ends, the app restarts or the plugin is replaced. A script that went over its time keeps
its plugin out even if it ends. The time limit of the QuickJS library counts waiting
for the network as computing, so the engine has its own.

**Installing.** The first launch shows all our plugins, except the test ones, as recommended, ticked, with the hosts they contact, and one button to install
them. It can be skipped. The app only knows the address of our catalogue, never the names in it, and contacts it when that
page opens. The user can add other catalogues, or a file. A catalogue is signed; our key ships with the app, another's is
remembered when it is added. An update asking for new hosts asks the user again; one that fails to start is undone, and the user can go
back to the version before. A plugin whose catalogue is removed stays as it is, and follows no other.

A catalogue is one JSON file: `format`, `name`, `key`, `plugins`. Its signature is the same address followed by `.sig`: Ed25519 over the
exact bytes, in base64. A catalogue whose key changed is refused.

## Playback

```
UI -> Engine.player -> rules (state + event -> new state + actions) -> Media3 or mpv
```

- One coroutine, one command at a time. Late events from a previous track are dropped.
- The engine holds the queue, one for each universe; Media3 only gets the current item and its neighbours.
- Addresses stay in memory only, until they expire or are refused: then another is asked for, a limited number of times.
- One owner of sound for the three universes. It jumps over the parts of a song that its plugin marks as `other`.
- On Android the engine lives with the application, not with a screen, so sound survives closing the app.
- The last gesture wins: when an album is slow to come and the user goes on with what was paused before, the album is given up. A pause
  made while it loads is for the album, and so is the resume after it.
- Play on a list whose song was played alone: the engine goes on with the song and adds what comes after it there, unless more is already
  on its way. What follows comes late without harm, and not at all once something else plays.
- A seek is never lost: if the track ends before the seek reached it, the track is opened again at that place.
- The place is saved every second and at each pause. The headset button and the system's own card resume there, even after a restart
  of the phone. Other apps can control what plays, never choose it.
- Nothing plays on Android when the system refuses the media service: the player says it is paused.
- On the Mac, Nucleus shows what plays in the Control Centre and sends back the media keys and those of the headphones. It gets a cover
  as a file that the engine has read, never an address of the network: only our client goes there.

## Network

One client for plugins, media and covers.

- HTTPS only, and never a private address, checked after the name is resolved. So no proxy: it would resolve the names itself.
- Once a server has answered in IPv4 or IPv6, the others are asked the same way, even if one is down, because a media address is often tied to the IP that
  asked for it. When no connection can be made any more, both are tried again.
- No cookies. Each redirect goes through the same checks. One retry only, for a GET whose kept connection the server had closed.

## Android limits

Read in Google's documentation on 2026-12-29.

- **Background sound, Android 17:** silenced without any error unless a proper media service runs. We use Media3's
  `MediaLibraryService`, started by a user action, notification or headset key. On a network loss it stays up under 10 minutes
  and plays again when the network is back, then stops and waits for the user. Tested with Android's own switch for this rule.
- **Memory, Google Play, from 2027-02-15:** for 90 % of measures, 1 to 2 GB in the background depending on the phone, and 200 MB of
  images. We aim far lower, and drop decoded images when the app leaves the screen.
- **Memory, Android 17:** the system may kill an app that leaks. The reason is read at the next start and shown in diagnostics.
- **Code shrinking** is only required above 10 MB of code. We do it anyway.
- **Registered developers:** required on certified phones worldwide during 2027, outside Google Play too. Goes with distribution.

## Links

`https://vehicoule.github.io/#1` followed by the description format in compact JSON, deflated, in base64url. The `1` is the
format version. Read up to 4,096 encoded characters, 1,000 items and 1 MB inflated. Send links up to 2,000 characters.
Larger shares use a `.vehicoule` file (root `"v":1`, 10,000 items, 5 MB). The page opens `vehicoule://open#1...`. Direct https waits for signing.
The phone and the Mac open that file with the app; the Mac app declares the type in its `Info.plist`.

## Downloads

- Temporary file, check the end of the response, sync, save the digest, rename. Size alone never proves a transfer finished.
- Resume only if the remote file is unchanged. Two at once, each new item 3 s after the one before. A long file is asked for in pieces of 10 MB: some servers slow longer
  answers down to the speed of playback. Without a strong ETag or a date, it is asked for again whole.
- Five tries, further and further apart. A timeout counts. Losing the network waits without resetting the delay.
- A group shows running work first, then waiting, paused, failed or done, and how many of its items are here: their sizes are only known once
  each has started. What a folder of the user holds belongs to the group without being downloaded, until that file goes:
  a folder that cannot be read now may come back. Removing a song skips its list entries until they go.
- Separate picture and sound stay two files: both players can play them together. Segmented streams keep their segments.
  No joining, so no extra native library.
- A cover is a file named after its address: the image loader looks there first. Those only seen online stay in the cache folder of the
  system, 250 MB at most, and 64 MB of pictures in memory, as they are drawn. Lyrics go in the database, with what the
  user corrected: how much later they are, and that they chose them, after which no other version replaces them. A backup has
  neither: it holds no lyrics.
- A cover of the network that fails is asked for once more after five seconds while it is on screen, then when the network comes back.
- **Android** (documentation read on 2026-12-30): from 14, a user-initiated data transfer job, scheduled while the app is visible,
  with its notification; the system starts it again when the network is back. Before 14, an ordinary job with the same code, which
  may be stopped after 10 minutes and then resumes. The engine does the work; the job only keeps the app alive.
- Notifications are asked for at the first download, once. Refused, downloads go on without one.

## Data

- One SQLite file (`Schema.sq`), one writer. A search reads beside it and never waits. The UI thread never touches the file.
- What the user did is in its own tables, so refreshing an item cannot erase it.
- A song keeps its likes and history when its file moves or is renamed, and when its folder is removed then added again. One case
  cannot be told from a copy, and counts as a new song: a file moved while the folder it was in is unplugged.
- A folder inside a known one adds nothing. A folder around known ones replaces them.
- Each plugin is stored with its previous version, code included.
- Lists receive light rows only: ID, title, creators, duration, cover.
- Schema changes are migrations, tested from every earlier version.
- A backup is one compressed JSON file, in the description format. It holds no path, no address of a file and no key of a catalogue.
  Before restoring, finish any scan and save the current state outside downloads. Keep the last three copies. A date up to a day ahead is accepted.

## Performance

Release build, on the Xiaomi 17, with a 20,000-track library. A step over budget is not finished. The 2 ms keep slow devices smooth
too; an almost empty page is measured first, to know what the device takes by itself.
Only for them, a little over is accepted when simple code cannot do better: no complicated code to win a few tenths.

| Measure | Budget |
| --- | --- |
| Whole frame, GPU included | under 2 ms for 99 % of frames, on the phone and the Mac |
| Tap to sound, local file | under 100 ms |
| Next track | under 250 ms |
| Local search, per keystroke | under 50 ms |

Start time and memory get a budget after the first measurement. No live blur, no effect that needs an extra layer on every list row.
On the Mac, two things are ours, as neither Compose nor Nucleus does them. The next rows of a list are built between two frames, as on
Android. The garbage is collected when the hand holds nothing and has rested for half a second: the collector of a native image stops
everything for about 15 ms, and would do it in the middle of a scroll.

One script measures and its result goes in the pull request; the Mac gets the same table. `baseline-prof.txt` compiles the player at install.

The release app keeps its own checks (database, plugins, covers) and its measures, because shrinking and native code can break what the
tests pass. Nothing shows them. On the Mac they are `--check` and `--speed`. On Android a receiver starts them: only the computer
a phone is plugged into can call it, as it asks for the `DUMP` permission, and the results go to the system log.

## Tests

- Rules: plain unit tests, ported from the old versions with their known bugs.
- Independence: two fake providers with different abilities. The same tests run on the first, then after switching to the second,
  then with none.
- Safety: a hostile plugin (endless loop, memory, huge log, forged error).
- Real devices: phone and Mac at the end of each step.

CI, on every pull request:

- Linux: format, warnings as errors, lint, tests, the iPhone compilation, and the workflows themselves.
- Windows and Mac: the same tests, because files and native libraries differ there. The Mac also plays through libmpv and builds
  the native app.
- Android: `android-tests` opens the release app from outside, as a person does, on the oldest Android with 32-bit code, on 14, and
  on the newest with 16 KB memory pages.

Every night: the other Android versions, and random sequences never tried before. `Result` is the only check `main` asks for; it
is green when all the others are. Libraries are proposed once a week, grouped.

The Android app holds 64-bit and 32-bit ARM code, plus x86_64 for emulators and Chromebooks. No phone here runs 32-bit code: CI is
the only proof that it works.

## Repositories

- `vehicoule`: the app, public.
- `vehicoule-plugins`: contract and plugins, private. Its own CI.
- `vehicoule.github.io`: the page that opens shared links.

## To prove first

Each is a small test, before anything depends on it.

1. Navigation, two layouts, Coil in the Mac native app. **Proved on 2026-12-31.** Nucleus 3.0.10 skips the frame after a resize: we redraw.
2. Video in the Mac window.
3. EPUB on the Mac.
4. Shared links in real messaging apps.
