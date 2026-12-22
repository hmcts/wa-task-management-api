#!/usr/bin/env bash
# Claude Code PreToolUse hook for Edit|Write.
#
# Enforces the Flyway rules for src/main/resources/{db,dbreplica}/migration:
#   1. A migration that already exists on the main branch is immutable. Flyway validates checksums at
#      start-up and every environment has already applied it, so an edit breaks deployments.
#   2. A new migration must be named V<major>.<minor>.<patch>__<description>.sql, must take a version
#      higher than every version on the main branch, and must not reuse a version in its folder.
#
# Exit 2 blocks the tool call and hands stderr back to Claude. Any other exit lets the call through,
# so every "cannot tell" case below fails open.

set -u

input="$(cat)"

if command -v jq >/dev/null 2>&1; then
  file_path="$(printf '%s' "$input" | jq -r '.tool_input.file_path // empty' 2>/dev/null)"
elif command -v python3 >/dev/null 2>&1; then
  file_path="$(printf '%s' "$input" | python3 -c \
    'import json,sys; print(json.load(sys.stdin).get("tool_input",{}).get("file_path",""))' 2>/dev/null)"
else
  exit 0
fi
[ -n "${file_path:-}" ] || exit 0

case "$file_path" in
  /*) abs="$file_path" ;;
  *)  abs="$PWD/$file_path" ;;
esac

case "$abs" in
  */src/main/resources/db/migration/*|*/src/main/resources/dbreplica/migration/*) ;;
  *) exit 0 ;;
esac

dir="$(dirname "$abs")"
name="$(basename "$abs")"
root="$(git -C "$dir" rev-parse --show-toplevel 2>/dev/null)" || exit 0
rel="${abs#"$root"/}"
rel_dir="$(dirname "$rel")"

base=""
for ref in origin/master master HEAD; do
  if git -C "$root" rev-parse --verify --quiet "$ref" >/dev/null 2>&1; then
    base="$ref"
    break
  fi
done
[ -n "$base" ] || exit 0

# Highest version in this folder, on the main branch and in the working tree.
highest="$(
  {
    git -C "$root" ls-tree --name-only "$base" "$rel_dir/" 2>/dev/null
    ls "$dir" 2>/dev/null
  } | sed -nE 's#^(.*/)?V([0-9]+(\.[0-9]+)*)__.*\.sql$#\2#p' | sort -V | tail -1
)"
highest_on_base="$(
  git -C "$root" ls-tree --name-only "$base" "$rel_dir/" 2>/dev/null \
    | sed -nE 's#^(.*/)?V([0-9]+(\.[0-9]+)*)__.*\.sql$#\2#p' | sort -V | tail -1
)"

next_version() {
  # Bump the last numeric component of $1 (1.0.43 -> 1.0.44).
  printf '%s' "$1" | awk -F. '{ $NF = $NF + 1; out = $1; for (i = 2; i <= NF; i++) out = out "." $i; print out }'
}
suggestion="$rel_dir/V$(next_version "${highest:-1.0.0}")__<description>.sql"

block() {
  {
    echo "Blocked by .claude/hooks/guard-flyway-migrations.sh: $1"
    echo "Use a new versioned script instead: $suggestion"
    echo "Rules and the primary/replica pairing checklist: .claude/rules/flyway-migrations.md"
  } >&2
  exit 2
}

# Rule 1: merged migrations are immutable.
if git -C "$root" cat-file -e "$base:$rel" 2>/dev/null; then
  block "$rel already exists on $base and Flyway migrations are immutable once merged."
fi

# Rule 2: new migrations need a valid name and a fresh, higher version.
if ! [[ "$name" =~ ^V([0-9]+\.[0-9]+\.[0-9]+)__[A-Za-z0-9_]+\.sql$ ]]; then
  block "'$name' is not a valid migration name (expected V<major>.<minor>.<patch>__<snake_case_description>.sql)."
fi
version="${BASH_REMATCH[1]}"

if [ -n "$highest_on_base" ]; then
  top="$(printf '%s\n%s\n' "$highest_on_base" "$version" | sort -V | tail -1)"
  if [ "$version" = "$highest_on_base" ] || [ "$top" != "$version" ]; then
    block "version $version is not above V$highest_on_base, the highest version in $rel_dir on $base."
  fi
fi

for existing in "$dir"/V"$version"__*.sql; do
  [ -e "$existing" ] || continue
  if [ "$(basename "$existing")" != "$name" ]; then
    block "version $version is already used by $(basename "$existing")."
  fi
done

exit 0
