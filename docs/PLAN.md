# Vehicoule: order of work

One step at a time. The owner tries each result before the next one starts. This is an order, not a list of versions: the scope is
whole from the start.

**Now:** step 2, blocks 2, 3 and 4 are built and the owner tried them on the phone. Next, once the owner says go: blocks 5, 6 and 7
together. Change this line when that changes.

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
- The Mac app uses the libmpv of the build tools until block 8, which ships it inside the app.
- Until block 5, online search is plain: nothing is merged, and radio answers that it is unavailable.
- A provider may refuse the app on some connections. The app does not work around it: block 5 moves on to another provider.
- On the Mac, two online tracks in a row have a short gap: the next one is opened when the first ends. Looked at again in block 8.
- Plugin signatures are checked with a test key.
- The matching rules are tested here with made-up cases. The real lists of titles hold provider data: they stay in the private
  repository and are run from there.

## Not decided

Nobody chooses these alone. Each is proposed to the owner before the block that needs it.

- Step 3: the screens listed as not drawn in `UI.md`.
- Steps 4 and 5: which providers.
- Before a first release: how the app is distributed and signed.
- Before a first release: where users download our plugins, whose repository is private, who signs the catalogue and where the key is
  kept. Today the catalogue only has a SHA-256 per plugin.

Not planned: sync, iPhone, web. See `SCOPE.md`.

`research/LESSONS.md` lists what to take from the older versions and the mistakes already paid for. Read the part that
concerns a step before starting it.
