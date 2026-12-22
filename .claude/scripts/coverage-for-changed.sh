#!/usr/bin/env bash
# Usage: coverage-for-changed.sh [base-ref]        base-ref defaults to origin/master
#
# Line and branch coverage, from the JaCoCo XML report, for every main-source Java file changed against
# the base ref (committed, staged, unstaged and untracked). The team threshold is 80% for both.
#
# Generate the report first (needs Docker, because the report merges unit and integration coverage):
#   ./gradlew test integration jacocoTestReport

set -euo pipefail

base="${1:-origin/master}"
threshold=80
root="$(git -C "$(dirname "$0")" rev-parse --show-toplevel)"
cd "$root"

report="build/reports/jacoco/test/jacocoTestReport.xml"
if [ ! -f "$report" ]; then
  echo "No JaCoCo report at $report. Run: ./gradlew test integration jacocoTestReport" >&2
  exit 1
fi

if ! git rev-parse --verify --quiet "$base^{commit}" >/dev/null; then
  echo "Base ref '$base' not found. Run: git fetch origin master   (or pass another ref)" >&2
  exit 1
fi

changed="$(
  {
    git diff --name-only --diff-filter=AMR "$base"...HEAD
    git diff --name-only --diff-filter=AMR HEAD
    git ls-files --others --exclude-standard
  } | grep -E '^src/main/java/.*\.java$' | sort -u || true
)"
if [ -z "$changed" ]; then
  echo "No main-source Java files changed against $base."
  exit 0
fi

printf '%s\n' "$changed" | awk -v threshold="$threshold" -v report="$report" '
  function attr(text, name,   re) {
    re = "[ \t]" name "=\"[^\"]*\""
    if (match(text, re)) return substr(text, RSTART + length(name) + 3, RLENGTH - length(name) - 4)
    return ""
  }
  # -1 when there is nothing to cover (for example a class with no branches)
  function ratio(missed, covered) {
    if (missed + covered == 0) return -1
    return 100 * covered / (missed + covered)
  }
  # Rounded down to one decimal, so 79.96% never shows as 80.0%
  function show(value) {
    if (value < 0) return "n/a"
    return sprintf("%.1f%%", int(value * 10) / 10)
  }
  BEGIN {
    RS = ">"
    while ((getline record < report) > 0) {
      if (record ~ /<package /) package = attr(record, "name")
      else if (record ~ /<sourcefile /) { source = package "/" attr(record, "name"); inside = 1; seen[source] = 1 }
      else if (record ~ /<\/sourcefile/) inside = 0
      else if (inside && record ~ /<counter /) {
        type = attr(record, "type")
        if (type == "LINE" || type == "BRANCH") {
          missed[source, type] = attr(record, "missed"); covered[source, type] = attr(record, "covered")
        }
      }
    }
    RS = "\n"
    printf "%-7s %-7s %s\n", "LINE", "BRANCH", "FILE"
  }
  {
    key = $0; sub(/^src\/main\/java\//, "", key)
    if (!(key in seen)) { printf "%-7s %-7s %s  (not in report: never loaded, or an interface)\n", "-", "-", $0; next }
    line = ratio(missed[key, "LINE"], covered[key, "LINE"])
    branch = ratio(missed[key, "BRANCH"], covered[key, "BRANCH"])
    flag = ""
    if ((line >= 0 && line < threshold) || (branch >= 0 && branch < threshold)) { flag = "  <-- below " threshold "%"; low++ }
    printf "%-7s %-7s %s%s\n", show(line), show(branch), $0, flag
  }
  END { if (low > 0) { printf "\n%d file(s) below %d%%.\n", low, threshold; exit 2 } }
'
