# Vehicoule: order of work

One step at a time. The owner tries each result before the next one starts. This is an order, not a list of versions: the scope is
whole from the start.

**Now:** step 1 is done. Paused: step 2 waits for the owner's go. Change this line when that changes.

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

## Not decided

Nobody chooses these alone. Each is proposed to the owner before the block that needs it.

- Step 2: the blocks, the exact interfaces of `api`, the versions of the libraries, the numbers left open in `ARCHITECTURE.md`
  (plugin limits, download retries).
- Step 2: the exact format of a link and of a `.vehicoule` file.
- Step 2: who signs the catalogue, and where the key is kept. Today the catalogue only has a SHA-256 per plugin.
- Step 3: the screens listed as not drawn in `UI.md`.
- Steps 4 and 5: which providers.
- Before a first release: how the app is distributed and signed.

Not planned: sync, iPhone, web. See `SCOPE.md`.

`research/LESSONS.md` lists what to take from the older versions and the mistakes already paid for. Read the part that
concerns a step before starting it.
