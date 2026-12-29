# Working on Vehicoule

Speak French with the owner. Code, docs and commits are in English.

Read first: `docs/SCOPE.md` (what), `docs/ARCHITECTURE.md` (how), `docs/UI.md` (look and components), `docs/PLAN.md` (order and
current step). Before a step, read its part of `docs/research/LESSONS.md`.

- **One step at a time.** Stop at the end of each and wait for the owner. Nothing outside the scope page.
- **Decide first, code second.** A new choice goes in the matching page before it goes in the code.
- **Official Material 3 components only.** A custom one needs the owner's agreement.
- **A screen is done when the owner has held it** on the Xiaomi 17. Say plainly what was not tried.
- **Performance is measured** on a release build at each step, against the budgets of `ARCHITECTURE.md`.
- `app` and `engine` only know `api`. No provider name in the code.
- Never touch another connected phone: check the model before using adb.
- The repository is public: no key, no personal path, no private plugin detail. `main` only takes pull requests.
- The stack is frozen. No second version of the same thing: replace, do not add.
- Files stay under 500 lines. No status diaries, no extra docs unless asked.
- Skills in `.agents/skills` help with Compose and coroutines. The pages in `docs` win when they disagree.

`sh scripts/check.sh` before every commit.
