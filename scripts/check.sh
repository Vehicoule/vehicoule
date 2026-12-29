#!/bin/sh
# Keeps private things out of this public repository and its documents short and linked.
cd "$(dirname "$0")/.." || exit 1
bad=0
fail() { echo "error: $1"; bad=1; }

git grep -nIE '/(Users|home)/[a-z]' -- ':!scripts/check.sh' ':!.agents' && fail "personal path"
git grep -nIE 'BEGIN [A-Z ]*PRIVATE KEY|gh[pousr]_[A-Za-z0-9]{30}' -- ':!scripts/check.sh' && fail "secret"
git ls-files | grep -E '\.(jks|keystore|p12|pem)$|(^|/)\.env' && fail "secret file"
[ "$(wc -l < AGENTS.md)" -le 40 ] || fail "AGENTS.md is over 40 lines"
for f in docs/*.md; do [ "$(wc -l < "$f")" -le 250 ] || fail "$f is over 250 lines"; done

for f in README.md AGENTS.md docs/*.md docs/research/LESSONS.md; do
  for l in $(grep -oE '\]\([^)#]+' "$f" | sed 's/^](//' | grep -vE '^https?:'); do
    [ -e "$(dirname "$f")/$l" ] || fail "$f links to missing $l"
  done
done
[ "$bad" = 0 ] && echo "All good."
exit "$bad"
