@AGENTS.md

# Claude Code guidance

AGENTS.md above is the shared guidance for every coding agent, and all of it applies, including section V
(collaboration, scope and uncertainty). This section adds what Claude Code needs on top of it.

## The service in five lines
- Stores work-allocation tasks for HMCTS case workers and judges and decides who may see and act on them.
- Tasks are created by Camunda (through `wa-workflow-api` / `wa-case-event-handler`), configured from
  Camunda DMN tables, and served to ExUI and other services over REST.
- Access is decided per request from the caller's role assignments (Role Assignment Service), not from
  static roles. There is no `@PreAuthorize` anywhere; checks are explicit service calls.
- PostgreSQL primary holds `tasks` and `task_roles`. A second database, the replica, receives `tasks` by
  logical replication and builds the reporting tables with triggers.
- User search runs on precomputed "signatures" matched through one GIN index.

## Where to look
| Need | Read |
|---|---|
| Request flow, endpoints, task lifecycle, what must change together | `docs/architecture.md` |
| Primary schema, enums, search signatures, the `indexed` flag, Flyway | `docs/database.md` |
| Replication set-up, replica triggers and functions, reporting tables, failure modes | `docs/replication-and-reporting.md` |
| API contract | Swagger annotations on the controllers; `OpenAPIPublisherTest` generates the spec |
| Local environment and functional test set-up | `README.md` |

Rules in `.claude/rules/` load by themselves when a matching file is opened (Java conventions, each test
type, API and access control, Flyway migrations, persistence and replication).

## Commands
```bash
./gradlew test --tests '*CFTTaskMapperTest'              # one unit test class, under a minute
./gradlew integration --tests '*TaskResourceRepositoryTest'   # one integration class (needs Docker)
./gradlew check                                          # Checkstyle + PMD + all unit tests, about 3 minutes
./gradlew integration                                    # all integration tests (needs Docker), about 10 minutes
.claude/scripts/gradle-summary.sh                        # results of the last run, without the log
.claude/scripts/next-migration.sh                        # next free Flyway version in both folders
.claude/scripts/sql-object-history.sh <name> [primary|replica]   # where a SQL object was last defined
.claude/scripts/coverage-for-changed.sh                  # JaCoCo coverage of the files you changed
```
- Run one Gradle invocation at a time; they share `build/`.
- `check` already includes the unit tests. `build` also runs the integration tests.
- Gradle output is very large. Redirect it to `build/tmp/claude/gradle.log` and read the summary script,
  or delegate the run to the `gradle-runner` agent.
- `test` and `integration` stop at the first failing test. To see every failure in one run:
  `./gradlew integration --init-script .claude/scripts/no-fail-fast.init.gradle`.
- Compiler warnings are errors and any Checkstyle warning fails the build.
- The mandatory final step in AGENTS.md (`./gradlew check test integration`) is what the `verify` skill
  runs, in the right order.

## Do not run without the user naming the target
- `./gradlew functional`, `smoke`, `tests`: they call whatever deployed environment `TEST_URL` points at.
  The functional tests also create users, cases and tasks through real IDAM, CCD, Camunda and Role
  Assignment services.
- Pact publishing tasks, `sonar`, `fortifyScan`, `dependencyCheck`.
- `./gradlew bootRun`: needs the `wa-kube-environment` minikube stack and its environment variables.
- Any connection to a deployed database. For those, write the query and let the user run it.

## Database changes
- Existing Flyway migrations are immutable, and a hook blocks edits to them and badly numbered new files.
- Primary and replica migrations are separate folders with separate numbering.
- Every column of primary `tasks` is replicated as soon as it exists. A new column needs a replica
  migration too, or replication stops.
- Every update of a primary `tasks` row, even one that only flips `indexed`, becomes a `task_history` row
  on the replica. Extra saves and bulk updates change reporting data.
- SQL functions are redefined many times. Always start from the latest definition
  (`sql-object-history.sh`), never from the first file a search finds.
- An exception inside a replica trigger function halts replication for every task behind it.
- Use the `new-migration` skill, then the `migration-reviewer` agent.

## Skills and agents
| Use | For |
|---|---|
| `/verify` | the checks before calling any change done |
| `/new-migration` | any schema, function, trigger, index, enum or reference-data change |
| `/add-task-attribute` | a new field on a task, end to end across both databases |
| `/add-work-type` | new work types and every list that must match |
| `/debug-replication` | missing or wrong reporting data, stalled or lagging replication |
| `/gradle-dependency-upgrades` | dependency bumps and CVE suppressions |
| agent `gradle-runner` | running Gradle and getting back a short pass/fail report |
| agent `migration-reviewer` | independent read-only review of database and replication changes |

Where AGENTS.md calls for an ExecPlan, use plan mode, and move the durable outcomes into `docs/` before
the change is finished.

## Collaboration, scope and uncertainty
AGENTS.md section V applies to every task here, and to every brief written for a subagent. In practice:
- **Ask, do not assume.** If intent, architecture or requirements are unclear, ask before writing code.
  When running unattended, take the most reasonable reading, carry on, and list each assumption in the
  final message under "Assumptions".
- **Keep it proportional.** The simplest change that solves the problem. No new abstraction, flag or
  configuration for a need nobody has stated.
- **Do not touch unrelated code.** Bad code or a design smell outside the request goes in the final
  message under "Noticed, not changed", with file and line, for a separate discussion.
- **Flag uncertainty.** Say what is confirmed, and by which file or test, and what is inferred. Where a
  small, local, low-risk experiment would settle a question (a focused test, a query against the
  Testcontainers database), run it and share the hypothesis and the result. What the repository cannot
  show (production configuration, what runs on a schedule, where a hand-run script was applied) is
  reported as unknown, not guessed.
- **Suggest better approaches.** If a longer-lasting fix exists than the tactical one requested, describe
  it with its trade-off and let the user choose before doing the larger piece.

## Git
Branches are named `<TICKET>_<short_description>` (for example `RWA-1234_add_case_flag`). Commit only when
asked, stage only files that belong to the change, never rewrite history.
