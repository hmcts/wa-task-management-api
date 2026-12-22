---
name: verify
description: Verify the current change in this repo - focused tests, then Checkstyle, PMD and unit tests, then the Testcontainers integration tests, then per-file coverage. Use before reporting any code, config or SQL change as done, or when asked to run the checks.
argument-hint: "[quick | full]"
---

# Verify a change

Requested scope: $ARGUMENTS (default: choose from the table below).

## Ground rules
- **One Gradle invocation at a time.** Every task writes to the same `build/` directory.
- `./gradlew check` already runs the unit tests (plus Checkstyle on every source set and PMD on main), so
  never run `check` and `test` as two steps.
- Never run `functional`, `smoke`, `tests`, Pact publishing, `sonar` or `fortifyScan` as part of
  verification. They reach deployed environments or external services.
- Gradle prints megabytes of test output. Redirect it to `build/tmp/claude/gradle.log` and read results
  with `.claude/scripts/gradle-summary.sh`, or hand steps 3 and 4 to the `gradle-runner` agent, one after
  the other.

## 1. Pick the scope

| What changed | Run |
|---|---|
| Only docs, `.claude/`, comments | nothing; say so |
| `src/test` only | step 2, then `./gradlew check` |
| `src/main` Java | steps 2 to 5 |
| A migration, an entity, a repository, `config/db`, search or replication code | steps 2 to 5, and the replica classes in step 2 when `dbreplica/` or a `tasks` column is involved |
| `src/functionalTest`, `src/contractTest`, `src/smokeTest` | `./gradlew compileFunctionalTestJava compileContractTestJava compileSmokeTestJava checkstyleFunctionalTest checkstyleContractTest checkstyleSmokeTest`; for a Feign client change also `./gradlew contract --tests '*.consumer.*'` |
| `build.gradle`, dependencies | steps 3 to 5 in full |

`quick` means stop after step 3. `full` means steps 2 to 5 regardless of the table.

## 2. Focused tests first
```bash
./gradlew test --tests '*CFTTaskMapperTest'
./gradlew integration --tests '*TaskResourceRepositoryTest'
./gradlew integration --tests '*MIReplicaReportingServiceTest' --tests '*ReplicationCheckerTest'
```
Fix failures here before going wider; a focused run takes under a minute.

## 3. Static analysis and unit tests
```bash
mkdir -p build/tmp/claude && ./gradlew check --console=plain > build/tmp/claude/gradle.log 2>&1; echo "exit=$?"; .claude/scripts/gradle-summary.sh test
```
About 3 minutes (roughly 1,600 unit tests). Any Checkstyle warning fails the build (`maxWarnings = 0`); compiler warnings are errors.

## 4. Integration tests
Needs Docker running (`docker info`). About 10 minutes (roughly 1,060 tests).
```bash
mkdir -p build/tmp/claude && ./gradlew integration --console=plain > build/tmp/claude/gradle.log 2>&1; echo "exit=$?"; .claude/scripts/gradle-summary.sh integration
```
- `failFast` is on: the first failure stops the run, so later tests did not execute. A pass means exit 0
  and the full test count, not "no failures listed".
- Some failures are intermittent and unrelated to the change. Two seen on an unchanged checkout:
  `Container startup failed for image postgres:11.4` reported as an `initializationError`, and a Mockito
  `UnfinishedStubbingException` in `ExecuteReconfigurationTaskOperationControllerTest`. When a failure
  does not touch what changed, re-run that class alone; if it passes, re-run the suite. Report both runs.
- To get every failure from one run instead of stopping at the first:
  `./gradlew integration --init-script .claude/scripts/no-fail-fast.init.gradle`.

## 5. Coverage of the changed files
```bash
./gradlew jacocoTestReport -x test -x integration --console=plain > build/tmp/claude/gradle.log 2>&1; echo "exit=$?"
.claude/scripts/coverage-for-changed.sh
```
`jacocoTestReport` depends on `test` and `integration`; `-x` reuses the results of steps 3 and 4 instead
of running them again (a few seconds). Leave the `-x` flags off only if those steps did not run. The target is 80% line and branch coverage for each changed file under `src/main`.

## 6. Report
State exactly what ran and what did not: command, pass or fail, test counts, the first failure with its
message, coverage per changed file, and anything skipped with the reason (for example "integration not
run: Docker is not running"). Do not describe a step as passing unless its exit code was 0.
