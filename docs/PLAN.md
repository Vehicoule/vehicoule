# Vehicoule: order of work

One step at a time. The owner tries each result before the next one starts. This is an order, not a list of versions: the scope is
whole from the start.

**Now:** step 3, every block is written and none is accepted: on 2027-01-02 the owner found that much of what the boards show was missing, and
most screens bland. The boards are where a screen starts, not what it must equal: the aim is better. In this order, each tried on the phone: 1. sizes and weights, 2. Home,
3. lyrics and large player, 4. search and categories, 5. library, settings, Mac. Every screen is on the real engine; the demo one only serves tests.
Until then only block 1 is accepted, on the Mac. Left from step 2 on the phone: the first tap measured with its profile, and scrolling by hand. Change this line when that changes.

| Step | Finished when |
| --- | --- |
| 1. Plugins, in their own repository | new contract, every plugin moved to it and tested, a second music source works |
| 2. Engine, no UI | library, playback, plugins, matching, downloads and links work on the phone from one bare test page |
| 3. UI, music | the blocks of `UI.md`, each accepted on the phone, then on the Mac |
| 4. Video | real video plugins first, then same path: engine, phone, Mac |
| 5. Books | real book plugins first, then same path |
| 6. Windows and Linux | tested on real machines |
| 7. Effects | see `UI.md` |

The four proofs at the end of `ARCHITECTURE.md` are made before the step that depends on them. The database, the queue and the
contract cover music, video and books from the first day.

The open plugins of step 1 only serve to test. They are neither improved nor recommended to users. The second music source among
them is enough to prove that the app does not depend on one provider.

**A step starts with its blocks.** Its first pull request lists them here, in order, each with what shows that it is finished.
The owner agrees before any code.

## Step 2: the engine

| Block | Finished when |
| --- | --- |
| 1. Base: project, CI, all of `api`, database schema, two fake providers | a bare test page opens on the phone; database and plugins also run in the native Mac app |
| 2. Library: folders, tags, likes, lists, history, local search | 20,000 tracks searched in under 50 ms; losing a folder erases nothing |
| 3. Playback: queue, resume, Media3, mpv | killed, the app resumes at the same second; local sound in under 100 ms |
| 4. Plugins: isolation, network, install, update | a hostile plugin is contained; a real music plugin answers on the phone |
| 5. Online: search, home, matching, radio, lyrics | after a change of provider the library is found again, under 1 % wrong |
| 6. Downloads | network cut in the middle: it resumes, no damaged file |
| 7. Sharing and backup | a link opens with another provider; restoring twice adds nothing |
| 8. Assembly | everything together, measured in release on the phone, then checked on the Mac |
| 9. After reading all of it again: corrections, then what `api` lacks for step 3, then the demo engine replaced | every defect found has a test that failed before; each screen of step 3 has what it needs in few large calls |

Order: 1, then 2 + 3 + 4 together, then 5 + 6 + 7 together, then 8. **The owner tries the app and gives a go** after 1, after 4 and
after 8. Every block adds its buttons to the test page, so the engine never grows without a screen.

### Who does what

One lead agent and helpers.

1. The lead writes the brief of a block: its rules, its files, what shows it is finished, what to read in the old versions.
2. One helper writes the tests from the rules, before the code. Another writes the code that passes them.
3. A model from another vendor reviews each pull request. For blocks 3 and 4, one more agent only tries to break the result.
4. The lead runs the tests again, breaks rules on purpose to see the tests fail, tries the phone, and merges.

- Three blocks at a time at most: the limit is the memory of the Mac that compiles, not the number of agents.
- Each helper has its own checkout and its own files. Only the lead changes `api`, the schema and the dependencies.
- After two reviews without agreement, the lead takes the block over.

### Settled for this step

- The Mac player exists from block 3, in its smallest form, so that the player interface is not made for Android alone.
- Removing the current track moves to the next one.
- The Mac app ships its own libmpv.
- Segmented streams (HLS, DASH) are not downloaded before step 4, when a real provider needs it: they answer that they are unavailable.
- A provider may refuse the app on some connections. The app does not work around it: block 5 moves on to another provider.
- Plugin signatures are checked with a test key.
- The matching rules are tested here with made-up cases. The real lists of titles hold provider data: they stay in the private
  repository and are run from there.

## Step 3: the UI, music

Each block is done on the phone, then on the Mac: light and dark, French and English, text at 200 %, measured in release. The owner
then tries it and gives a go for the next one.

| Block | Finished when |
| --- | --- |
| 1. Catalogue: proof 1 of `ARCHITECTURE.md` first, then our tokens and every component of `UI.md` | the proof passes in the native Mac app; the contrast pairs are tested; the frame budgets hold |
| 2. Movement: tabs, universes, back, sidebar of the Mac | each tab keeps its page and its scroll position |
| 3. Lists: library, tracks, albums, artists, playlists, history, menu of a track | 20,000 tracks scroll within the budgets |
| 4a. Player: mini player, full player, sleep timer | the sheet follows the finger from small to full within the budgets |
| 4b. Queue and lyrics | a track is moved and removed; lyrics stay in time after a seek |
| 5. Home, Explore, Search | a failing plugin does not hide the others; no network is said once, and what is on the device still works |
| 6. Tools: downloads, plugins, settings, backup, first launch, item received by link, doubtful matches | the app is usable from empty without the test page, which is then removed |

Before each screen, its components and the place of each thing are explained to the owner, who agrees before the code. The three
screens not drawn in `UI.md` are drawn at the start of block 6.

### Settled for this step

The page concerned is changed in the pull request of the block, before its code.

- **Smoothness:** the target becomes 2 ms for the whole frame, GPU included, for 99 % of frames, on the phone and the Mac, so that slow
  devices stay smooth too. An almost empty page is measured first: it tells what the device itself takes.
- **Proof 1** is a small test thrown away after: two pages and back, a window made wider, covers with Coil, our fonts. It runs on the
  demo engine. It adds Navigation 3, Coil and the Compose resources; the adaptive library only if reading the width is not enough.
- **Two more custom parts:** moving a row by its handle, and the letter shown when dragging along a long list. Nothing official does
  either. A large cover does not fold: it scrolls away, then the official bar shows the title and a small play button.
- **Seek bar:** the official wavy indicator, placed in the track slot of the official `Slider`, which has no wavy track of its own.
- **Pages** use the official top bar on grey, over the rounded white sheet of the boards. Rows of an album show the number, not the cover.
- **Filters:** connected `ButtonGroup` for a fixed choice, `FilterChip` when the list scrolls.
- **Heart:** it likes and saves. "Remove from the library" is in the menu, and keeps the like.
- **Swiping a row** only removes it from the queue or from a playlist.
- **Block 2** shows made-up pages, so that nothing made up enters a real library.
- **Pinning** joins the engine in block 2: an item or a list, in the order they were added, in the backup too. The screens are connected to
  the real library in block 3.
- **Video and books** are visible from block 2, each with an empty page that says so. Search says it too.
- **First launch:** two doors, choose a folder or see the plugins. Plugins are ticked, with their hosts, one button to install and one
  to skip. No network before that page opens.
- **Item received by link:** a sheet with cover, title, play and keep. A playlist can be added to the user's own.
- **Doubtful matches:** a line in the library says how many, then one question at a time, with "none of these".
- **Restoring** adds and never erases, whatever the board says.
- **Drawn but not built,** because the engine does not do it: corrected typing mistakes, search in lyrics, filters by length or decade,
  sorting by length or plays, most played by month or year, translated lyrics (the contract of the plugins has none), volume, fading out, weekly backup.
- The test page and the catalogue of components went away at the end of block 6. The phone tests go through the real screens. The checks
  and the measures of the app stay, without a page, as `ARCHITECTURE.md` says.

## Not decided

Nobody chooses these alone. Each is proposed to the owner before the block that needs it.

- Step 3, block 4a, to confirm: on the folded player of the Mac, the progress is around its button, as on the phone. The boards also show it
  around the whole player.
- Step 3: the boards show the volume in the player of the Mac. `Player` has no volume, and the sleep timer has its place for now.
- Steps 4 and 5: which providers.
- Before a first release: how the app is distributed and signed. The Mac app must also carry the licences of libmpv and its libraries, and of those
  inside Skia.
- Before a first release: where users download our plugins, whose repository is private, who signs the catalogue and where the key is
  kept. Today the catalogue only has a SHA-256 per plugin.

Not planned: sync, iPhone, web. See `SCOPE.md`.

`research/LESSONS.md` lists what to take from the older versions and the mistakes already paid for. Read the part that
concerns a step before starting it.
