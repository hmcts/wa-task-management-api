#!/usr/bin/env bash
# Usage: sql-object-history.sh <name> [primary|replica]
#
# Lists, in version order, every Flyway migration with a DDL line that names the given function,
# procedure, trigger, table, view, index, type or column, then prints:
#
#   LATEST DEFINITION  the last file that CREATEs (or CREATE OR REPLACEs) an object with that name.
#                      A new CREATE OR REPLACE must start from this file, never from an older one:
#                      functions here are redefined many times (add_reportable_task more than a
#                      dozen).
#   LAST CHANGE        the last file with any DDL line naming it (ALTER, ADD COLUMN, DROP, ENABLE ...),
#                      when that is a later file. For a column this is the only line printed.
#
# Only statements with the keyword and the name on the same line are recognised.
#
# Examples:
#   sql-object-history.sh add_reportable_task replica
#   sql-object-history.sh termination_process

set -euo pipefail

name="${1:?usage: sql-object-history.sh <name> [primary|replica]}"
scope="${2:-all}"
root="$(git -C "$(dirname "$0")" rev-parse --show-toplevel)"

if ! printf '%s' "$name" | grep -q -E '^[A-Za-z_][A-Za-z0-9_]*$'; then
  echo "Give a bare object name (letters, digits, underscores), without schema or brackets." >&2
  exit 1
fi

ddl='(create|replace|alter|drop|add[[:space:]]+column|rename|comment[[:space:]]+on|enable|disable)'
kinds='(function|procedure|trigger|table|index|type|view|publication|subscription|extension|schema)'
# create [or replace] [unique] <kind> [concurrently] [if not exists] [schema.]name
definition="create[[:space:]]+(or[[:space:]]+replace[[:space:]]+)?(unique[[:space:]]+)?${kinds}[[:space:]]+(concurrently[[:space:]]+)?(if[[:space:]]+not[[:space:]]+exists[[:space:]]+)?(\"?[a-z_][a-z0-9_]*\"?\\.)?\"?${name}\"?([^a-z0-9_]|\$)"

for entry in primary:db replica:dbreplica; do
  label="${entry%%:*}"
  rel="src/main/resources/${entry##*:}/migration"
  dir="$root/$rel"
  if [ "$scope" != all ] && [ "$scope" != "$label" ]; then
    continue
  fi

  echo "== $label: $rel =="
  latest=""
  last_change=""
  mentions=""
  for file in $(ls "$dir" | sort -V); do
    hits="$(grep -n -i -w -- "$name" "$dir/$file" | grep -i -E "$ddl" || true)"
    if [ -n "$hits" ]; then
      last_change="$file"
      echo "$file"
      printf '%s\n' "$hits" | sed -E 's/[[:space:]]+/ /g' | cut -c1-170 | sed 's/^/    /'
      if printf '%s\n' "$hits" | grep -q -i -E "$definition"; then
        latest="$file"
      fi
    elif grep -q -i -w -- "$name" "$dir/$file"; then
      mentions="$mentions $file"
    fi
  done

  if [ -z "$last_change" ]; then
    echo "(no DDL statement names '$name')"
  fi
  if [ -n "$latest" ]; then
    echo "LATEST DEFINITION: $rel/$latest"
  fi
  if [ -n "$last_change" ] && [ "$last_change" != "$latest" ]; then
    echo "LAST CHANGE: $rel/$last_change"
  fi
  if [ -n "$mentions" ]; then
    echo "Also referenced (no DDL on the same line) in:$mentions"
  fi
  echo
done
