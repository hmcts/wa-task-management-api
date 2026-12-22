#!/usr/bin/env bash
# Usage: gradle-summary.sh [task ...]        e.g. gradle-summary.sh test integration
#
# Compact summary of the last Gradle run, read from the XML reports under build/: totals and failing
# tests per test task, then Checkstyle and PMD violations. Gradle's console output is enormous in this
# project (testLogging.showStandardStreams = true), so read this instead of the log.
#
# The reports are whatever the last run left behind. Check the "last run" timestamps before trusting
# a clean result, and note that test and integration are failFast: one failure stops that task.

set -uo pipefail

root="$(git -C "$(dirname "$0")" rev-parse --show-toplevel)"
cd "$root" || exit 1

max_failures=25

awk_lib='
function attr(name,   re, value) {
  re = "[ \t]" name "=\"[^\"]*\""
  if (match($0, re)) {
    value = substr($0, RSTART + length(name) + 3, RLENGTH - length(name) - 4)
    gsub(/&quot;/, "\"", value); gsub(/&apos;/, "\047", value)
    gsub(/&lt;/, "<", value); gsub(/&gt;/, ">", value)
    gsub(/&#10;|&#13;|&#9;/, " ", value); gsub(/&amp;/, "\\&", value)
    return value
  }
  return ""
}
'

echo "== Tests =="
if [ ! -d build/test-results ]; then
  echo "No build/test-results directory. Run a Gradle test task first."
else
  if [ "$#" -gt 0 ]; then
    tasks="$*"
  else
    tasks="$(ls build/test-results)"
  fi
  for task in $tasks; do
    dir="build/test-results/$task"
    if ! ls "$dir"/*.xml >/dev/null 2>&1; then
      echo "$task: no results"
      continue
    fi
    awk -v task="$task" -v max="$max_failures" "$awk_lib"'
      FNR == 1 { name = ""; class = "" }
      /<testsuite / {
        suites++
        tests += attr("tests"); failures += attr("failures")
        errors += attr("errors"); skipped += attr("skipped")
        stamp = attr("timestamp"); if (stamp > newest) newest = stamp
      }
      /<testcase / { name = attr("name"); class = attr("classname") }
      /^[ \t]*<(failure|error)[ >]/ {
        failed++
        if (failed <= max) {
          detail[failed] = sprintf("  FAILED %s > %s\n      %s", class, name, substr(attr("message"), 1, 400))
        }
      }
      /<system-out>/ { nextfile }
      END {
        printf "%s: %d tests in %d classes, %d failed, %d errors, %d skipped (last run %s)\n",
          task, tests, suites, failures, errors, skipped, newest
        for (i = 1; i <= failed && i <= max; i++) print detail[i]
        if (failed > max) printf "  ... and %d more\n", failed - max
      }
    ' "$dir"/*.xml
  done
fi

echo
echo "== Checkstyle =="
if ls build/reports/checkstyle/*.xml >/dev/null 2>&1; then
  awk -v root="$root/" "$awk_lib"'
    /<file / { file = attr("name"); sub(root, "", file) }
    /<error / {
      rule = attr("source"); sub(/^.*\./, "", rule)
      printf "  %s:%s: %s [%s]\n", file, attr("line"), attr("message"), rule
      count++
    }
    END { printf "%d violation(s). Any violation fails the build (maxWarnings = 0).\n", count }
  ' build/reports/checkstyle/*.xml
else
  echo "No Checkstyle reports."
fi

echo
echo "== PMD (main source set only) =="
if ls build/reports/pmd/main.xml >/dev/null 2>&1; then
  awk -v root="$root/" "$awk_lib"'
    /<file / { file = attr("name"); sub(root, "", file) }
    /<violation / { pending = sprintf("  %s:%s: [%s]", file, attr("beginline"), attr("rule")); count++; next }
    pending != "" && NF > 0 { text = $0; sub(/^[ \t]+/, "", text); print pending " " text; pending = "" }
    END { printf "%d violation(s).\n", count }
  ' build/reports/pmd/main.xml
else
  echo "No PMD report."
fi
