# Working on Vehicoule

Speak French with the owner. Code, docs and commits are in English.

Read first: `docs/SCOPE.md` (what), `docs/ARCHITECTURE.md` (how), `docs/UI.md` (look and components), `docs/PLAN.md` (order and
current step). Before a step, read its part of `docs/research/LESSONS.md`.

- **One step at a time.** Stop at the end of each and wait for the owner. Nothing outside the scope page.
- **Do not fill a gap yourself.** If the pages do not answer, or disagree with each other or with the code, ask the owner. What is
  still open is listed in `docs/PLAN.md`.
- **Check, do not remember.** Read the documentation or source of the version in use before calling an API. Say what was run and
  what was not.
- **Decide first, code second.** A new choice goes in the matching page before it goes in the code.
- **Official Material 3 components only.** A custom one needs the owner's agreement.
- **A screen is done when the owner has held it** on the Xiaomi 17 (`25113PN0EG`). Say plainly what was not tried.
- **Performance is measured** on a release build at each step, against the budgets of `ARCHITECTURE.md`.
- `app` and `engine` only know `api`. No provider name in the code.
- Never touch another connected phone: check the model before using adb.
- The repository is public: no key, no personal path, no private plugin detail. `main` only takes pull requests; merge yours once every check is green.
- Plugins and their contract are in the private `vehicoule-plugins` repository, next to this one, with its own `AGENTS.md`.
- The stack is frozen. No second version of the same thing: replace, do not add.
- A file does one thing. Split it when it does two, never for its length. Documents stay short. No status diaries, no extra docs unless asked.
- Skills in `.agents/skills` help with Compose and coroutines. The pages in `docs` win when they disagree.

Before every commit, from `nix develop`: `sh scripts/check.sh && ./gradlew ktfmtFormat check`. `README.md` has the other commands.
