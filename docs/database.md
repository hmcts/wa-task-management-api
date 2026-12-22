# Database reference: primary

The primary PostgreSQL database (`cft_task_db`) as defined by `src/main/resources/db/migration` up to
**V1.0.43**. The replica database, logical replication and the reporting tables are in
[replication-and-reporting.md](replication-and-reporting.md).

The migrations are the source of truth. Objects are redefined across many files, so before changing one,
find its current definition:

```bash
.claude/scripts/sql-object-history.sh <function|table|index|column> [primary|replica]
.claude/scripts/next-migration.sh
```

Class names below are relative to `src/main/java/uk/gov/hmcts/reform/wataskmanagementapi/`.

> Other search designs (materialised signature arrays, GiST `intarray` hash indexes, refresh triggers)
> exist on unmerged branches only. Master uses the GIN design described here: there are no triggers on the
> primary and no signature columns.

## Layout

- One schema, `cft_task_db`. Hibernate `default_schema` and Flyway `defaultSchema` both come from
  `POSTGRES_NAME`, while most SQL hard-codes `cft_task_db.`, so the database name and schema name must stay
  equal.
- All timestamps are `TIMESTAMP` without time zone. There are no generated columns.
- There is no `ddl-auto` and no schema validation. An entity that disagrees with the DDL fails only when a
  query touches the column, so every mapping change needs an integration test that reads and writes it.

## Tables

### `tasks` (entity `entity/TaskResource`, repository `repository/TaskResourceRepository`)
Primary key `task_id`. Autovacuum is tuned per table in V1.0.43.

| Column | Type | Notes |
|---|---|---|
| `task_id` | TEXT PK | Camunda task id |
| `task_name`, `task_type`, `title`, `description` | TEXT | |
| `state` | `task_state_enum` | feeds the filter signature |
| `task_system` | `task_system_enum` | |
| `security_classification` | `security_classification_enum` | feeds the role signature |
| `business_context` | `business_context_enum` | |
| `execution_type_code` | `execution_type_enum` | FK to `execution_types` |
| `termination_process` | `termination_process_enum` | V1.0.36 |
| `due_date_time` | TIMESTAMP NOT NULL | |
| `priority_date` | TIMESTAMP NOT NULL | V1.0.16, defaults to the due date in code |
| `created` | TIMESTAMP NOT NULL DEFAULT now | |
| `major_priority`, `minor_priority` | INTEGER, defaults 5000 / 500 | |
| `assignee` | TEXT | IDAM user id; part of `search_index` |
| `auto_assigned`, `has_warnings` | BOOLEAN DEFAULT false | |
| `notes` | JSONB | list of warning notes |
| `additional_properties` | JSONB | string map from the DMN |
| `work_type` | TEXT | joins to `work_types` in JPA; no SQL foreign key; feeds the filter signature |
| `role_category` | TEXT | feeds the filter signature |
| `case_id`, `case_type_id`, `case_category`, `case_name` | TEXT | `case_id` is indexed and part of `search_index` |
| `jurisdiction`, `region`, `region_name`, `location`, `location_name` | TEXT | jurisdiction, region and location feed both signatures |
| `assignment_expiry`, `termination_reason` | TIMESTAMP / TEXT | |
| `reconfigure_request_time`, `last_reconfiguration_time` | TIMESTAMP | reconfiguration bookkeeping |
| `next_hearing_id`, `next_hearing_date` | TEXT / TIMESTAMP | |
| `last_updated_timestamp`, `last_updated_user`, `last_updated_action` | TIMESTAMP / TEXT / TEXT | the audit trail the replica turns into `task_history`; the action is a `enums/TaskAction` value |
| `indexed` | BOOLEAN NOT NULL DEFAULT false | search visibility switch, see below |
| `case_deletion_timestamp` | TIMESTAMP | V1.0.40 |

**Never add a NOT NULL column without a default.** `TaskResourceRepository.insertAndLock` inserts only
`task_id, created, due_date_time, priority_date`, and every seed script under
`src/integrationTest/resources/scripts` would break as well.

### `task_roles` (entity `entity/TaskRoleResource`)
One row per role that has permissions on a task. Primary key `task_role_id` (UUID), `task_id` FK to
`tasks` with no cascade in SQL (JPA cascades from `TaskResource.taskRoleResources`).

- `role_name`, `role_category`, `authorizations TEXT[]`, `assignment_priority`, `auto_assignable`,
  `created`.
- One BOOLEAN per permission, default false: `read`, `own`, `execute`, `manage`, `cancel`, `complete`,
  `complete_own`, `cancel_own`, `claim`, `unclaim`, `assign`, `unassign`, `unclaim_assign`,
  `unassign_claim`, `unassign_assign`. `refer` was dropped in V1.0.22 and survives only as a `@Transient`
  field.
- This table is **not replicated**.

### `work_types` (entity `entity/WorkTypeResource`)
`work_type_id` PK, `label`. Rows are inserted by migrations only, so a new work type is a new migration,
plus `controllers/request/SearchTaskRequestMapper.ALLOWED_WORK_TYPES`. Replicated.

### `execution_types`, `sensitive_task_event_logs`
- `execution_types`: reference data seeded in V1.0.6 and V1.0.8.
- `sensitive_task_event_logs` (V1.0.29): one row per failed access check, with the user's roles and the
  task as JSONB and an `expiry_time` 90 days out. Operation `CLEANUP_SENSITIVE_LOG_ENTRIES` deletes expired
  rows.

### Enum types

| Type | Labels |
|---|---|
| `task_state_enum` | UNCONFIGURED, PENDING_AUTO_ASSIGN, ASSIGNED, UNASSIGNED, COMPLETED, CANCELLED, TERMINATED, PENDING_RECONFIGURATION |
| `execution_type_enum` | MANUAL, BUILT_IN, CASE_EVENT |
| `security_classification_enum` | PUBLIC, PRIVATE, RESTRICTED |
| `task_system_enum` | SELF, CTSC |
| `business_context_enum` | CFT_TASK |
| `termination_process_enum` | EXUI_USER_COMPLETION, EXUI_CASE_EVENT_COMPLETION, EXUI_USER_CANCELLATION, EXUI_CASE_EVENT_CANCELLATION |

- The Java constant name is what gets stored, so a Java enum constant and its Postgres label must be
  spelled identically. `CFTTaskState.CONFIGURED` has no Postgres label and cannot be saved.
- Add a label with `ALTER TYPE ... ADD VALUE IF NOT EXISTS` in a migration that contains nothing else
  (V1.0.38 is the model). On PostgreSQL 11 that statement cannot share a transaction with other statements.
- Every enum column is plain TEXT on the replica.

### JPA mapping conventions (copy these exactly)
```java
@Enumerated(EnumType.STRING)
@JdbcType(PostgreSQLEnumJdbcType.class)
@Column(columnDefinition = "task_state_enum")
private CFTTaskState state;

@Column(columnDefinition = TIMESTAMP)
@JdbcTypeCode(Types.TIMESTAMP)
private OffsetDateTime dueDateTime;

@Type(JsonType.class)
@Column(columnDefinition = JSONB)
private Map<String, String> additionalProperties;
```
`TEXT[]` maps through hypersistence `StringArrayType`. Column names come from the snake_case naming
strategy; each field also carries `@Schema(name = "snake_case")` for the API documentation.

## Search: signatures, the GIN index and `indexed`

User search (`POST /task`) never joins `task_roles`. It compares two arrays of strings that the database
computes for each task with two arrays the service computes for the request.

### Signature formats
- **Filter signature**: `state:jurisdiction:role_category:work_type:region:location`.
  `filter_signatures(task_id, state, jurisdiction, role_category, work_type, region, location)` returns
  every combination of "the task's value" and `*` for each position (64 strings). State is abbreviated by
  `abbreviate_state` (`U`, `A`, anything else null) and role category by `abbreviate_role_category`
  (`J`, `L`, `A`, `C`, `E`).
- **Role signature**:
  `jurisdiction:region:location:role_name:case_id:permission:classification:authorization`.
  `role_signatures(task_id, jurisdiction, region, location, case_id, security_classification)` builds one
  set for organisational roles (case id `*`, authorisations from the role) and one for case roles (the
  task's case id, authorisation `*`).
  - `permission` is a letter from the view `task_permissions`: `r` where the role has `read`, `m` where it
    has `manage`, `a` ("available") where it has `own and claim`.
  - `classification` lists the abbreviation (`U`, `P`, `R`) of every level at or above the task's, through
    the view `classifications`.

The current definitions are in V1.0.26 (`filter_signatures`, `role_signatures`), V1.0.25 (helpers, views,
`reindex_all_tasks`) and V1.0.41 (`abbreviate_role_category`).

### The index
```sql
create index search_index on cft_task_db.tasks using gin (
    cft_task_db.filter_signatures(task_id, state, jurisdiction, role_category, work_type, region, location),
    cft_task_db.role_signatures(task_id, jurisdiction, region, location, case_id, security_classification),
    case_id,
    assignee)
    where state in ('ASSIGNED','UNASSIGNED') and indexed;
```
It needs the `btree_gin` extension for the two scalar columns. Only active, indexed tasks are in it.

### The `indexed` contract
`role_signatures` is declared `immutable` but reads `task_roles` through a view. PostgreSQL recomputes a
task's index entry when a column named in the index changes (state, jurisdiction, region, location, role
category, work type, case id, security classification, assignee, `indexed`), which is why claim, assign
and complete need nothing extra. It does **not** recompute it when only the task's `task_roles` rows
change. For that case the contract, stated in the V1.0.25 header, is:

1. set `indexed = false` (the row leaves the partial index),
2. change the task and its `task_roles`,
3. set `indexed = true` (the row re-enters with freshly computed signatures).

Where the code does this:
- after initiation: `ExclusiveTaskActionsController` calls `TaskManagementService.updateTaskIndex`;
- reconfiguration: `MarkTaskReconfigurationService` sets false, `TaskReconfigurationTransactionHandler`
  sets true;
- repair: operation `UPDATE_SEARCH_INDEX` (`UpdateSearchIndexService`) sets true on active tasks left at
  false;
- everything at once: `call cft_task_db.reindex_all_tasks();`
  (`src/main/resources/scripts/reindex_all_tasks_search_data.sql`), run by hand.

A task with `indexed = false` is invisible to user search. Integration tests that seed tasks directly must
flip the flag (`IntegrationTestIndexUtils.updateIndexedAttribute`).

Each flip is an ordinary `UPDATE` of the task row, so it is replicated, and the replica writes a
`task_history` row for it that repeats the task's last action. Initiation therefore produces two history
rows (`PostTaskReplicationMIControllerTest` expects two `Configure` rows), and a full reindex touches the
history of every task. See [replication-and-reporting.md](replication-and-reporting.md).

### The Java half
- `services/signature/SearchFilterSignatureBuilder` and `RoleSignatureBuilder` produce the request-side
  strings in the same field order and with the same abbreviations: the `getAbbreviation` codes on
  `cft/enums/CFTTaskState`, `auth/role/entities/enums/RoleCategory` and
  `auth/role/entities/enums/Classification`. A new role category needs its letter in both the Java enum
  and `abbreviate_role_category` (V1.0.41 added `ENFORCEMENT` / `E` that way).
- `repository/TaskResourceCustomRepositoryImpl` holds the native SQL:
  `WHERE indexed AND filter_signatures(...) && CAST(:filterSignature AS text[]) AND role_signatures(...)
  && CAST(:roleSignature AS text[])`, plus optional assignee, case id and task type filters, sort and
  paging. It runs once for ids and once for the count.

### Four places that must agree
1. the SQL functions,
2. the index expression,
3. the function calls in `TaskResourceCustomRepositoryImpl` (text and argument order must equal the index
   expression or the planner will not use the index),
4. the two Java builders.

Neither kind of mismatch raises an error:
- the Java builders and the SQL functions disagreeing on format or abbreviations returns **no rows**;
- the query text and the index expression disagreeing returns correct rows by scanning the table, which
  in production means a timeout.

- Changing a function's **arguments** means dropping and recreating `search_index` in the same migration,
  as V1.0.26 did, and updating the Java call.
- Changing a function's **body**, or a helper such as `abbreviate_role_category`, does not rewrite existing
  index entries. Follow it with a full reindex, and say so in the PR: `reindex_all_tasks()` updates every
  row, then every active row again, and all of those updates are replicated. It is an operational step,
  not something to hide in a migration without agreement.

### Other search path
`cft/query/TaskResourceDao` and `RoleAssignmentFilter` build JPA Criteria queries that do join
`task_roles` and use the dialect function `contains_text` (`config/CustomPostgreSQL94Dialect`). They serve
the single-task permission check, `/task/search-for-completable` and `/task/extended-search`.

## Other indexes

| Index | Table | Columns |
|---|---|---|
| `idx_tasks_case_id` | `tasks` | `case_id` (V1.0.31) |
| `idx_fk_task_id` | `task_roles` | `task_id` |
| `idx_role_name`, `idx_read`, `idx_read_own`, `idx_cancel`, `idx_manage`, `idx_own_claim`, `task_roles_read_idx` | `task_roles` | permission lookups (V1.0.15, V1.0.23) |
| `idx_sensitive_task_event_log_exp` | `sensitive_task_event_logs` | `expiry_time` |

V1.0.24 dropped the btree indexes V1.0.15 had put on `tasks`.

## Locks and native queries
- `findById`: `PESSIMISTIC_WRITE` with lock timeout 0, so it fails at once if the row is locked.
  `findByIdAndWaitForLock` and `findByIdAndStateIn`: the same lock with a 5000 ms JPA lock-timeout hint.
  Whether Hibernate's PostgreSQL dialect turns a positive value into a timed wait has not been verified
  here; assume these wait for the lock. `getByTaskId`: no lock.
- `insertAndLock`: native insert of the skeleton row at initiation. A duplicate key here is how a repeated
  initiation is rejected.
- `TaskResourceRepository` also holds the native statements that create the replication slot and
  publication (see the replication document).

## Server settings and roles
- Extensions: `btree_gin` only. Azure must allow an extension before a migration can create it:
  `azure.extensions` in `infrastructure/main.tf`.
- Primary server parameters set in `infrastructure/main.tf`: `wal_level = logical`,
  `statement_timeout = 60000`, `work_mem = 8192`.
- **Nothing in this repo exempts Flyway from the 60-second statement timeout.** A statement that scans or
  rewrites the whole of `tasks` (new index, `UPDATE` without a batch, `ALTER TABLE` that rewrites) may be
  cancelled in production and stop the application from starting. Raise any such statement with the user
  before writing it.
- V1.0.30 gives the application user the `REPLICATION` attribute.
- PostgreSQL versions: 11.4 in integration tests, 14 by default in `infrastructure/variables.tf`, 17 on
  ITHC. SQL must run on all three.

## Flyway
- Files are `V1.0.<n>__<snake_case_description>.sql`. No repeatable migrations and no Java migrations;
  a function is versioned by redefining it in a new file.
- Primary and replica folders are numbered independently.
- Migrations run when the application starts. The primary folder always runs. The replica folder runs only
  under the `replica` or `preview` profile, immediately after the primary one
  (`config/db/FlywayReplicaMigrationConfiguration`).
- Placeholders (`${...}` inside SQL): `dbPrimaryUserName`, `dbReplicaUserName`, `dbReaderUserName`. The
  first two read `POSTGRES_USERNAME` and `REPLICATION_USERNAME` without a fallback (the datasource
  properties do have one), so set both when running the application locally.
- Other branches may already use the next version number. Before opening a PR, fetch and re-run
  `next-migration.sh`; renumber if master has moved.
- `src/main/resources/scripts/*.sql` and `src/main/resources/adhoc.migration/` are one-off scripts run by
  hand. Flyway never runs them, and nothing in the repo records where they were applied.

## Quirks to leave alone unless the task is to fix them
- `V1.0.16__...sql.sql` has a double extension, and its name promises NOT NULL priorities it does not add.
- `TaskRoleResource.created` declares `TIMESTAMP WITH TIME ZONE`; the column is plain `TIMESTAMP`.
- `task_roles.migrated` is added by the manual `adhoc.migration` script only; no migration creates it.
- `role_signatures` joins a `case_ids` CTE it does not use, which only repeats rows.
