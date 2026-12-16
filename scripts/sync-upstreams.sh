#!/usr/bin/env bash
# Sync helper: fetch the three upstreams and show what is new.
# It never touches the working tree; merge or cherry-pick by hand.
set -euo pipefail

upstream="${1:-all}"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"

declare -A REMOTE=(
  [acplus]="upstream-acplus"
  [aerial]="upstream-aerial"
  [planyourtv]="upstream-planyourtv"
)
declare -A LABEL=(
  [acplus]="AC-Plus-TV (base)"
  [aerial]="Aerial (upstream base)"
  [planyourtv]="PlanYourTV (kids/policy/quiz)"
)

names=()
if [[ "$upstream" == "all" ]]; then names=(acplus aerial planyourtv); else names=("$upstream"); fi

for name in "${names[@]}"; do
  remote="${REMOTE[$name]:-}"
  if [[ -z "$remote" ]]; then echo "unknown upstream: $name" >&2; exit 1; fi
  ref="$remote/main"
  echo
  echo "==== ${LABEL[$name]} [$ref] ===="
  git fetch "$remote" --prune
  if ! git rev-parse --verify --quiet "$ref" >/dev/null; then
    echo "  cannot resolve $ref (does the remote branch exist?)" >&2
    continue
  fi
  commits="$(git log --oneline --no-decorate "HEAD..$ref" -n 30 || true)"
  if [[ -z "$commits" ]]; then
    echo "  no new commits."
  else
    echo "  $(git rev-list --count "HEAD..$ref") new commit(s) on $ref (showing newest 30):"
    echo "$commits" | sed 's/^/    /'
    echo
    echo "  changed files (HEAD...$ref):"
    git diff --stat "HEAD...$ref"
  fi
done

echo
echo "Next steps: see docs/UPSTREAM-SYNC.md."
echo "  git checkout -b sync/<upstream>-<date>"
echo "  git merge --no-commit <ref>        # or cherry-pick individual commits"
echo "  # resolve conflicts in favour of XH-TV branding / local-only defaults"
echo "  ./gradlew :app:compileStandardDebugKotlin && ./gradlew assembleDebug"
