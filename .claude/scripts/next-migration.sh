#!/usr/bin/env bash
# Usage: next-migration.sh
# Prints the latest Flyway migration and the next free version for the primary and replica folders.
# The two folders are versioned independently.
#
# "Latest" is the higher of this working tree and origin/master, because the edit hook
# (.claude/hooks/guard-flyway-migrations.sh) only accepts versions above origin/master.
# Run `git fetch origin master` first if the local copy of master may be stale.

set -euo pipefail

root="$(git -C "$(dirname "$0")" rev-parse --show-toplevel)"
cd "$root"

base=""
for ref in origin/master master; do
  if git rev-parse --verify --quiet "$ref^{commit}" >/dev/null; then
    base="$ref"
    break
  fi
done

migrations() {
  grep -E '^V[0-9]+(\.[0-9]+)*__.*\.sql$' | sort -V || true
}

for entry in primary:db replica:dbreplica; do
  label="${entry%%:*}"
  rel="src/main/resources/${entry##*:}/migration"
  latest_file="$(ls "$rel" | migrations | tail -1)"
  note=""
  if [ -n "$base" ]; then
    base_file="$(git ls-tree --name-only "$base" -- "$rel/" | sed 's#.*/##' | migrations | tail -1)"
    newest="$(printf '%s\n%s\n' "$latest_file" "$base_file" | sort -V | tail -1)"
    if [ -n "$base_file" ] && [ "$newest" != "$latest_file" ]; then
      latest_file="$base_file"
      note="  (on $base only: this branch is behind, merge or rebase before adding a migration)"
    fi
  fi
  latest="$(printf '%s' "$latest_file" | sed -E 's/^V([0-9]+(\.[0-9]+)*)__.*$/\1/')"
  next="$(printf '%s' "$latest" | awk -F. '{ $NF = $NF + 1; out = $1; for (i = 2; i <= NF; i++) out = out "." $i; print out }')"
  printf '%-8s latest: %s/%s%s\n' "$label" "$rel" "$latest_file" "$note"
  printf '%-8s next:   %s/V%s__<description>.sql\n' "" "$rel" "$next"
done
