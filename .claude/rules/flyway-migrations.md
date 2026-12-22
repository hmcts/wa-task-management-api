---
paths:
  - "src/main/resources/db/migration/**"
  - "src/main/resources/dbreplica/migration/**"
---

# Flyway migrations

Two folders, two databases, numbered independently:
`src/main/resources/db/migration` (primary) and `src/main/resources/dbreplica/migration` (replica, applied
only under the `replica` or `preview` profile, straight after the primary).

## Rules a hook enforces
`.claude/hooks/guard-flyway-migrations.sh` blocks the edit otherwise.
- A migration that exists on `origin/master` is immutable. Change behaviour with a new file.
- New files are named `V1.0.<n>__<snake_case_description>.sql`, with `<n>` above the highest version on
  master and unused in the folder. Get it from `.claude/scripts/next-migration.sh`.

## Rules nothing enforces
- **Start from the latest definition.** Functions are versioned by `CREATE OR REPLACE` in a new file;
  `add_reportable_task` alone has 14 definitions. Run `.claude/scripts/sql-object-history.sh <name>` and
  copy from the file it marks `LATEST DEFINITION`. Copying an older body silently reverts later fixes.
- **Schema-qualify everything**: `cft_task_db.` (or `analytics.` on the replica).
- **PostgreSQL 11.4 runs the integration tests; environments run 14 and 17.** No syntax newer than 11.
- **`ALTER TYPE ... ADD VALUE`** goes in a migration that contains nothing else (primary V1.0.38 is the
  model), and the Java enum constant must be spelled exactly like the label.
- **No NOT NULL column on `tasks` without a default**: initiation inserts a four-column skeleton row.
- **Large statements**: the primary server has a 60-second `statement_timeout`. Anything that scans or
  rewrites all of `tasks` (index build, unbatched `UPDATE`, rewriting `ALTER TABLE`) needs the user's
  agreement on how it will run in production before it is written.
- **Extensions** must be allow-listed in `infrastructure/main.tf` (`azure.extensions`) before a migration
  can create them. Today: `btree_gin` on the primary, `pg_cron` on the replica.
- **Placeholders** available as `${name}`: `dbPrimaryUserName`, `dbReplicaUserName`, `dbReaderUserName`.
- `src/main/resources/scripts/` and `adhoc.migration/` are hand-run scripts, not migrations.

## Primary and replica travel together
| Primary change | Replica counterpart |
|---|---|
| new column on `tasks` | same column on replica `tasks` (TEXT for enums), in the same PR or an earlier release. Every `tasks` column is published as soon as it exists; a replica without it stops applying changes |
| value that reporting needs | also `task_history`, `reportable_task`, and full replacements of `add_task_history` and `add_reportable_task` |
| new state, role category, jurisdiction, case type, termination process | label CASE blocks in `add_reportable_task` |
| new `TaskAction` value, or a renamed one | the action-string comparisons in `add_reportable_task`, `add_task_assignments`, `upsert_task_assignment` |
| change to `task_roles` | none: `task_roles` is not replicated. But see `indexed` below |
| new table that reporting needs | create on both sides, add to the publication, refresh the subscription, GRANT to the reader role |

## Replica specifics
- Triggers on replica `tasks` must be `ENABLE ALWAYS` or they do not fire for replicated rows. A migration
  that recreates a trigger must repeat `alter table cft_task_db.tasks enable always trigger <name>;`.
- An exception inside a trigger function stops replication at that change. Use `RAISE WARNING` and return
  for data problems.
- `add_reportable_task` keeps five lists in step by hand (DECLARE, cursor SELECT, `FETCH INTO`, INSERT,
  UPDATE). Change all five or none.
- A new replica table needs its own `GRANT SELECT ... TO "${dbReaderUsername}"`.

## Search (primary)
- `filter_signatures` / `role_signatures`, the `search_index` expression, the native query in
  `TaskResourceCustomRepositoryImpl` and the Java signature builders must agree exactly. Changing a
  function's arguments means recreating the index in the same migration; changing only a body means a full
  reindex afterwards (`call cft_task_db.reindex_all_tasks();`), which is an operational step to agree with
  the user.
- A change to `task_roles` made by SQL must be bracketed by `indexed = false` ... `true` on the task.
- Any `UPDATE` of primary `tasks` rows is replicated and adds a `task_history` row per task on the replica.
  A backfill or bulk update is a reporting change as well as a 60-second-timeout risk: agree it first.

## Testing a migration
```bash
./gradlew integration --tests '*<TestClassCoveringTheChange>'       # primary migrations run in every integration test
./gradlew integration --tests '*MIReplicaReportingServiceTest' --tests '*ReplicationCheckerTest'   # the only tests that run replica migrations
```
Then delegate a review to the `migration-reviewer` agent before reporting the work as done.

Full detail: `docs/database.md` and `docs/replication-and-reporting.md`.
