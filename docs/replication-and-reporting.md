# Replication and reporting reference

How task changes travel from the primary database to the replica, and how the replica turns them into
reporting (MI) tables. Current as of replica migration **V1.0.48** and primary **V1.0.43**. The primary
schema and search indexing are in [database.md](database.md).

Class names are relative to `src/main/java/uk/gov/hmcts/reform/wataskmanagementapi/`; replica migrations
are in `src/main/resources/dbreplica/migration/`.

## The pipeline

```
PRIMARY cft_task_db                                REPLICA cft_task_db
tasks, work_types
   |  publication  task_publication
   |  slot         main_slot_v1 (pgoutput)
   +---------------------------------->  subscription task_subscription
                                         tasks   (plain copy, enums as TEXT)
                                           | BEFORE row triggers
                                           v
                                         task_history     one row per replicated change
                                           | AFTER row triggers
                                           v
                                         reportable_task  one row per task, derived by replaying history
                                         task_assignments one row per assignment period
                                           |
                                           v
                                         analytics.*      snapshot tables built from reportable_task
```

- Only `tasks` and `work_types` are published. `task_roles`, `execution_types` and
  `sensitive_task_event_logs` never reach the replica, so the replica has no permission data.
- Inserts, updates and deletes are published. `TRUNCATE` is not.
- The publication has no column list and no row filter: **every column of primary `tasks` is published the
  moment it exists.**
- No `REPLICA IDENTITY` is set anywhere, so the primary key identifies rows.
- User-facing endpoints never read the replica. It serves reporting consumers and the test endpoints in
  `MIReportingTestingController`.

## How replication is set up

Flyway does not create the replication objects. Java creates them at runtime, under the `replica` or
`preview` Spring profile only.

| Step | Where | Statement |
|---|---|---|
| every 30 s | `schedulers/LogicalReplicationCreatorScheduler` | calls `MIReportingService.logicalReplicationCheck()` |
| 1 | `MIReportingService` | stop with an error log unless `SHOW wal_level` is `logical` |
| 2 | `TaskResourceRepository.CREATE_REPLICATION_SLOT`, on the primary | `SELECT * FROM pg_create_logical_replication_slot('main_slot_v1', 'pgoutput');` if the slot is missing |
| 3 | `TaskResourceRepository.CREATE_PUBLICATION`, on the primary | `CREATE PUBLICATION task_publication FOR TABLE cft_task_db.tasks, cft_task_db.work_types WITH (publish = 'insert,update,delete');` if missing. If it exists with only one table, add `work_types` and refresh the subscription |
| 4 | `cft/replicarepository/SubscriptionCreator`, on the replica | `CREATE SUBSCRIPTION task_subscription CONNECTION '<primary>' PUBLICATION task_publication WITH (slot_name = main_slot_v1, create_slot = FALSE);` if `pg_subscription` has no such row |

There is no distributed lock around this job. Every pod runs it.

### Connection details
- The subscription's connection string is `postgresql://<host>:<port>/<db>?user=<primary user>&password=...`.
  Host, port and database are parsed from the live primary datasource URL; user and password are
  `primary.username` / `primary.password` (`POSTGRES_USERNAME`, `POSTGRES_PASSWORD`).
- When `environment` equals `local-arm-arch`, the host and port come from `replication.subscriptionUrl`
  instead. Integration tests rely on this to reach the primary container by its Docker network alias.
- The `CREATE SUBSCRIPTION` statement itself is sent over a direct JDBC connection to the replica as
  `replication.username` / `replication.password` (`REPLICATION_USERNAME`, `REPLICATION_PASSWORD`).
- Datasources: `spring.datasource` (primary, `POSTGRES_HOST` / `POSTGRES_PORT` / `POSTGRES_NAME`) and
  `spring.datasource-replica` (`POSTGRES_REPLICA_HOST` / `POSTGRES_REPLICA_PORT` / `POSTGRES_REPLICA_NAME`,
  user `REPLICATION_USERNAME`). Java config: `config/db/DatasourceConfiguration` and
  `config/db/ReplicaDataSourceConfiguration`.
- Helm: `values.aat.template.yaml` sets `SPRING_PROFILES_ACTIVE: "replica"` and the preview template sets
  `"preview,replica"`. The base `values.yaml` sets no profile, so production's profile is configured
  outside this repo.

### Prerequisites
- `wal_level = logical` on the primary (`infrastructure/main.tf`; `-c wal_level=logical` in the test
  containers).
- The `REPLICATION` role attribute on the application user of each database (primary V1.0.30, replica
  V1.0.1).

### Migration order
`config/db/FlywayReplicaMigrationConfiguration` migrates the primary folder, then the replica folder, in
one start-up. Without the `replica` or `preview` profile only the primary folder runs, which is also why
the plain `integration` test profile never executes a replica migration.

## Replica schema

### `tasks`
The subscription target. Same column names as the primary; every enum column is TEXT. One replica-only
column: `report_refresh_request_time` (V1.0.16). Extra replica-only columns are safe as long as they are
nullable or defaulted. Entity `entity/replica/ReplicaTaskResource` exists for integration tests only.

### `task_history` (entity `entity/TaskHistoryResource`)
Append-only. `update_id SERIAL` primary key, then a copy of the task columns at the time of the change,
with the audit columns renamed:

| `tasks` column | `task_history` column |
|---|---|
| `last_updated_user` | `updated_by` |
| `last_updated_timestamp` | `updated` |
| `last_updated_action` | `update_action` |

It does **not** carry `indexed` or `case_deletion_timestamp`.

### `reportable_task` (entity `entity/ReportableTaskResource`)
One row per task (`task_id` primary key), rebuilt from that task's history on every change.

- The task columns, as in `task_history`.
- Labels: `state_label`, `role_category_label`, `jurisdiction_label`, `case_type_label`,
  `termination_process_label`, `final_state_label`.
- Dates: `created_date`, `due_date`, `last_updated_date`, `completed_date`, `completed_date_time`,
  `first_assigned_date`, `first_assigned_date_time`.
- Measures: `wait_time(_days)`, `handling_time(_days)`, `processing_time(_days)`,
  `due_date_to_completed_diff_days` / `_time`, `is_within_sla`, `number_of_reassignments`.
- `outcome`, `agent_name` (V1.0.41), `report_refresh_time`.

### `task_assignments` (entity `entity/TaskAssignmentsResource`)
One row per period a task spent with one assignee: `assignment_id`, `task_id`, `assignee`,
`assignment_start`, `assignment_end`, `assignment_end_reason`, `service` (the jurisdiction), `location`,
`role_category`, `task_name`, `report_refresh_time`.

### `work_types`
Filled by replication only.

### Schema `analytics` (V1.0.44)
Snapshot tables for dashboards: `snapshot_batches`, `snapshot_state`, `snapshot_task_rows` and
`snapshot_task_daily_facts` (both partitioned by snapshot), `snapshot_user_completed_facts`,
`snapshot_wait_time_by_assigned_date`, `snapshot_filter_facet_facts`. No JPA mapping.

- `analytics.run_snapshot_refresh_batch()` copies from `reportable_task` with explicit column lists,
  publishes a new snapshot and prunes old ones. Nothing in this repo calls or schedules it; `pg_cron` is
  allowed on the replica server (`infrastructure/main.tf`) but no job is defined here.
- `snapshot_task_rows` was created `LIKE cft_task_db.reportable_task`, so its columns were fixed when
  V1.0.44 ran. A later `reportable_task` column does not appear there by itself.

### Grants
V1.0.14 and V1.0.45 grant `USAGE` and `SELECT ON ALL TABLES` in `cft_task_db` and `analytics` to the reader
role (`"${dbReaderUsername}"`). `ON ALL TABLES` covers only tables that existed when the migration ran and
there are no default privileges, so **a new replica table needs its own GRANT** in the migration that
creates it.

## Triggers and functions on the replica

All five triggers sit on replica `tasks` and are `ENABLE ALWAYS`. A normal trigger does not fire for rows
applied by logical replication; `ENABLE ALWAYS` is what makes them fire. They also fire for any ordinary
write made directly on the replica.

**There is no change detection.** Every replicated insert or update of a task that has a case id adds a
`task_history` row, whether or not a reported column changed, and the row repeats the task's last action.
On the primary that includes the `indexed` flip that follows initiation (a newly initiated task has two
history rows with the same action; `PostTaskReplicationMIControllerTest` expects exactly that), operation
`UPDATE_SEARCH_INDEX`, `reindex_all_tasks()` and any backfill or data-fix script. Because
`number_of_reassignments` is a count of history rows, a repeated assign-type row (for example the second
`AutoAssign` row of an auto-assigned task) counts as a reassignment the next time the task is recomputed.
That last consequence is read from the code; no test in this repo exercises it.

| Trigger | Fires | Calls | Trigger created in |
|---|---|---|---|
| `trg_on_task_insert` | BEFORE INSERT OR UPDATE, when `NEW.case_id is not null` | `on_task_insert()` -> `add_task_history(new)` | V1.0.26 |
| `trg_on_task_delete` | BEFORE DELETE | `on_task_delete()` -> `add_task_history(old)` | V1.0.26 |
| `trg_reportable_task_after_task_upsert` | AFTER INSERT OR UPDATE, when `NEW.case_id is not null` | `reportable_task_after_task_upsert()` -> `add_reportable_task(task_id)` | V1.0.4 |
| `trg_reportable_task_after_task_delete` | AFTER DELETE | `reportable_task_after_task_delete()` -> `add_reportable_task(task_id)` | V1.0.4 |
| `trg_task_assignment_after_task_upsert` | AFTER INSERT OR UPDATE | `task_assignment_after_task_upsert()` -> `add_task_assignments(task_id)` | V1.0.5 |

Latest definition of each function (confirm with `.claude/scripts/sql-object-history.sh <name> replica`
before editing, because this table goes stale with the next migration):

| Function | Latest definition |
|---|---|
| `add_task_history(l_task cft_task_db.tasks)` | V1.0.36 |
| `on_task_insert()`, `on_task_delete()` | V1.0.36 |
| `add_reportable_task(l_task_id text)` | V1.0.46 (14 definitions so far) |
| `reportable_task_after_task_upsert()`, `reportable_task_after_task_delete()` | V1.0.29 |
| `add_task_assignments(l_task_id text)` | V1.0.32 |
| `upsert_task_assignment(...)` | V1.0.40 |
| `task_assignment_after_task_upsert()` | V1.0.31 |
| `mark_report_tasks_for_refresh(...)` | V1.0.24 (7 arguments); a 6-argument overload from V1.0.21 still exists |
| `refresh_report_tasks(max_rows_to_process)` | V1.0.19 |

### `add_task_history`
Inserts one `task_history` row from the task row, with an **explicit column list**. A new `tasks` column
is not copied until this function is replaced.

### `add_reportable_task`
Opens a cursor over the task's `task_history` rows in `updated` order and upserts the single
`reportable_task` row.

- **A task is only reported if its first history row is (`Configure`, `UNASSIGNED`) or (`AutoAssign`,
  `ASSIGNED`).** Otherwise the function raises a WARNING ("Task with an incomplete history and will
  therefore not be reported on") and returns without writing.
- Labels come from CASE blocks inside the function. A new state, role category, jurisdiction, case type
  or termination process needs its label added here, or it is reported with the raw value (or no label).
- `number_of_reassignments` counts history rows whose action is one of `AutoUnassignAssign`,
  `UnassignAssign`, `UnassignClaim`, `UnclaimAssign`, `Assign`, `AutoAssign`, `Claim`, minus one, never
  below zero.
- `final_state_label`: `Complete` -> `COMPLETED`, `Cancel` -> `USER_CANCELLED`, `AutoCancel` ->
  `AUTO_CANCELLED`.
- `wait_time` is set once, when the task first becomes ASSIGNED. On `Complete` the function fills the
  completed, processing, handling and SLA columns, `outcome = 'Completed'` and `agent_name` (the user who
  made the change). `Cancel` sets `outcome = 'Cancelled'`; `Terminate` sets it to `'Cancelled'` only if no
  outcome is recorded yet.
- The body keeps five things in step by hand: the DECLARE block, the cursor's SELECT list, the
  `FETCH ... INTO` list, the INSERT and the UPDATE. A column added to only some of them shifts every
  following value into the wrong variable.

### `add_task_assignments` and `upsert_task_assignment`
Replay the history into `task_assignments`. Like `add_reportable_task`, `add_task_assignments` starts
recording a task only if its first history row is (`Configure`, `UNASSIGNED`) or (`AutoAssign`,
`ASSIGNED`); otherwise it raises a WARNING and writes nothing. Assign-type actions with an assignee open a
row, closing any open one. `Complete`, `Terminate` or `Cancel` with an assignee, and `Unassign`, `Unclaim` or
`AutoUnassign` without one, close the open row. End reasons: `REASSIGNED`, `UNCLAIMED`, `UNASSIGNED`,
`CANCELLED`, otherwise the state.

### The action strings are a contract with Java
The SQL compares `update_action` with literal strings. They are the values of `enums/TaskAction`:
`Claim`, `Unclaim`, `Complete`, `Configure`, `AutoAssign`, `AutoUnassign`, `AutoUnassignAssign`, `Assign`,
`Unassign`, `UnassignAssign`, `UnassignClaim`, `UnclaimAssign`, `Cancel`, `AutoCancel`, `Terminate`,
`MarkForReconfigure`, `AddWarning`, `TerminateException`. The service writes them to
`tasks.last_updated_action`. Renaming a value, or adding a new action that assigns or ends a task, changes
reporting unless the replica functions are updated in the same release.

### Mark and refresh
`mark_report_tasks_for_refresh(...)` stamps `report_refresh_request_time` on replica `tasks` rows;
`refresh_report_tasks(n)` re-runs `add_reportable_task` and `add_task_assignments` for stamped tasks and
clears the stamp. Both **update replica `tasks`, so the triggers fire**: each mark and each refresh adds a
`task_history` row with the task's last action, which can inflate `number_of_reassignments`. Only
integration tests (`src/integrationTest/.../db/MIReplicaDBDao`) and hand-run scripts under
`src/main/resources/scripts/` call them.

## Checking replication

- **In the service**: operation `PERFORM_REPLICATION_CHECK` on `POST /task/operation`
  (`services/operation/ReplicationChecker`). It takes the most recently updated primary tasks and waits up
  to 20 seconds for a matching `task_history` row. A miss logs
  `TASK_REPLICATION_ERROR: Task replication not found for [...]`. What calls it on a schedule is outside
  this repo.
- **By task**: `GET /task/{task-id}/history`, `/reportable`, `/assignments` (replica profiles only, and
  they return 403 when `environment` is `prod`).
- **There is no lag or slot monitoring in this repo.** These standard queries show the state:

```sql
-- on the PRIMARY: is the slot there, is someone consuming it, how much WAL is it holding back
select slot_name, active, restart_lsn, confirmed_flush_lsn,
       pg_size_pretty(pg_wal_lsn_diff(pg_current_wal_lsn(), confirmed_flush_lsn)) as lag
from pg_replication_slots where slot_name = 'main_slot_v1';

select application_name, state, sent_lsn, replay_lsn from pg_stat_replication;

select * from pg_publication_tables where pubname = 'task_publication';

-- on the REPLICA: is the subscription enabled and is its worker running
select subname, subenabled from pg_subscription where subname = 'task_subscription';
select subname, pid, received_lsn, latest_end_lsn, latest_end_time from pg_stat_subscription;

-- on BOTH: the only check that catches a silent gap (compare the two results)
select date_trunc('day', last_updated_timestamp) as day, count(*)
from cft_task_db.tasks
where last_updated_timestamp > now() - interval '14 days'
group by 1 order by 1;
```

## Failure modes

1. **A trigger error stops replication.** Nothing swallows an error: the history trigger functions have no
   handler (since V1.0.36), and the reportable-task and assignment wrappers catch every exception and raise
   it again (V1.0.29, V1.0.31). The apply worker fails on that change and retries it; nothing behind it is
   applied until it succeeds. Inside these functions, treat bad data with a WARNING and an early return, as
   the incomplete-history branch does, and reserve exceptions for conditions that really must halt
   replication.
2. **A lost slot is silently recreated.** If `main_slot_v1` disappears while the subscription still exists,
   step 2 above creates a fresh slot at the current WAL position. Changes made in between are never
   replayed, and every status query looks healthy afterwards. Only a count comparison shows the gap.
3. **A slot nobody consumes retains WAL.** The slot is created before, and independently of, the
   subscription. If the subscription cannot be created, or is disabled, WAL accumulates on the primary.
4. **A column on the primary that the replica lacks.** The apply worker cannot apply rows carrying a
   column the subscriber does not have. See the ordering rule below.
5. **Initial copy produces incomplete histories.** A new subscription copies existing rows by default.
   Each copied task gets a single history row carrying its latest action. Unless that happens to be
   (`Configure`, `UNASSIGNED`) or (`AutoAssign`, `ASSIGNED`), the task fails the first-row rule and is
   missing from `reportable_task` and `task_assignments`. Either way its earlier history is absent until
   it is rebuilt.
6. **Writes made directly on the replica** (data fixes, mark and refresh) fire the same triggers and add
   history rows.
7. **Deletes** add a history row from the old values; the `reportable_task` row stays.
8. **Several pods** run the 30-second job without a lock and can race to create the same object. The
   losing statement fails and the next run checks again.

## Changing things safely

### A new column on `tasks`
1. **Replica migration first or together**: add the same column name to replica `cft_task_db.tasks`
   (TEXT for an enum, the same base type otherwise), nullable.
2. **Primary migration**: add the column, nullable or with a default.
3. The replica column must exist before the first change carrying the new column is replicated. In one
   deployment the start-up runs primary then replica back to back, which has worked in practice
   (`case_deletion_timestamp`: primary V1.0.40 with replica V1.0.43 in one commit). Releasing the replica
   column first is the safe order. `termination_process` was written that way round (replica V1.0.35 and
   primary V1.0.36, in separate commits); the repo does not show whether they were deployed separately.
4. No `ALTER SUBSCRIPTION ... REFRESH PUBLICATION` is needed for a column. It is needed only when a
   **table** is added to the publication.
5. Decide, and state in the PR, whether the value must reach reporting. If it must:
   - add the column to `task_history` and `reportable_task`;
   - replace `add_task_history` in full, starting from its latest definition;
   - replace `add_reportable_task` in full, starting from its latest definition, updating all five lists;
   - add fields to `BaseTaskHistoryResource` / `ReportableTaskResource` if the test endpoints should show
     it;
   - decide separately about `analytics.snapshot_task_rows` and `run_snapshot_refresh_batch()`.
   Stopping at replica `tasks` is legitimate: `indexed` and `case_deletion_timestamp` do.
6. Cover it in `MIReplicaReportingServiceTest`; no other test style runs replica migrations.

### A new value for a state, role category, jurisdiction, case type or termination process
Primary: the enum label (own migration) or `abbreviate_*` function if it feeds a search signature.
Replica: the label CASE blocks in `add_reportable_task`. Java: the enum constant, spelled identically.

### Replacing a replica function
- Always a complete `CREATE OR REPLACE` in a new migration, copied from the **latest** definition. V1.0.36
  shows the risk of starting from an older file: it dropped the exception handlers V1.0.30 had added.
- If a migration drops and recreates a trigger, it must repeat
  `alter table cft_task_db.tasks enable always trigger <name>;` or the trigger stops firing for replicated
  rows.
- SQL must run on PostgreSQL 11.4 (tests), 14 and 17.

### A new replica table
Schema-qualify it, add the GRANT to `"${dbReaderUsername}"`, and add it to the publication only if it
should be fed from the primary (which also means creating it on the primary and refreshing the
subscription).

## Tests that exercise replication

- `src/integrationTest/resources/application-replica.yaml` points both datasources at the custom driver
  `db/TCExtendedContainerDatabaseDriver`, which starts two `postgres:11.4` containers on one Docker network
  (`cft_task_db`, `cft_task_db_replica`) with `wal_level=logical`.
- `@ReplicaIntegrationTest` classes: `MIReplicaReportingServiceTest` (the main suite for the reporting
  functions), `ReplicationCheckerTest`, `PostTaskCompleteByIdControllerReplicaTest`,
  `TaskManagementTimeZoneTest`.
- `ReplicaIntegrationTestUtils` waits for `MIReportingService.hasReplicationStarted()`. Every replica read
  must sit inside `await().until(...)`.
- Functional coverage against a deployed environment: `PostTaskReplicationMIControllerTest`.

```bash
./gradlew integration --tests '*MIReplicaReportingServiceTest' --tests '*ReplicationCheckerTest'
```

## Known quirks (copy faithfully; fix only as a deliberate, agreed change)
- `add_reportable_task` assigns `completed_date_time = l_rt_completed_date`, the DATE variable, so the
  stored completion time is midnight.
- Replica index `idx_t_task_id` is on `tasks(state)`, not `task_id`.
- The 6-argument `mark_report_tasks_for_refresh` computes a default from `current_time - 30`.
- `analytics.run_snapshot_refresh_batch()` filters on the literal `'PENDING AUTO ASSIGN'`, which is not a
  real state value.
- `ReplicaTaskResource` has no `caseDeletionTimestamp` field.
- `SubscriptionCreator` builds the connection string by concatenation, without URL-encoding and without
  `sslmode`, and logs a truncated copy of it. The number of characters cut off is the length of the
  replica password, while the string ends with the primary password, so do not treat the logged value as
  free of credentials.
- `analytics.run_snapshot_refresh_batch()` reads the setting `hash_mem_multiplier`, which exists from
  PostgreSQL 13. It is expected to fail on the 11.4 test containers (not tried), so the integration tests
  cannot cover changes to it.

## Not determinable from this repo
How production activates the replica profile; what schedules `PERFORM_REPLICATION_CHECK` and the analytics
snapshot refresh; where the hand-run scripts under `src/main/resources/scripts/` have been applied.
