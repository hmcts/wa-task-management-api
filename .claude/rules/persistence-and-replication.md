---
paths:
  - "src/main/java/**/entity/**"
  - "src/main/java/**/repository/**"
  - "src/main/java/**/cft/replicarepository/**"
  - "src/main/java/**/cft/query/**"
  - "src/main/java/**/config/db/**"
  - "src/main/java/**/services/signature/**"
  - "src/main/java/**/services/MIReportingService.java"
  - "src/main/java/**/services/CFTTaskDatabaseService.java"
  - "src/main/java/**/services/operation/**"
  - "src/main/java/**/schedulers/**"
  - "src/main/java/**/enums/TaskAction.java"
  - "src/main/java/**/cft/enums/**"
  - "src/main/resources/scripts/**"
  - "src/integrationTest/java/**/db/**"
  - "infrastructure/*.tf"
---

# Persistence, search indexing and replication

Read `docs/database.md` before changing entities, repositories or search, and
`docs/replication-and-reporting.md` before changing anything that feeds the replica. The points below are
the ones that cause silent failures.

## Two databases
- **Primary** (`spring.datasource`, `repository/`, entities in `entity/`): everything the API serves.
- **Replica** (`spring.datasource-replica`, `cft/replicarepository/`, profiles `replica` / `preview` only):
  fed by PostgreSQL logical replication of `tasks` and `work_types`, then turned into `task_history`,
  `reportable_task` and `task_assignments` by triggers on the replica. User endpoints never read it.
- The slot (`main_slot_v1`), publication (`task_publication`) and subscription (`task_subscription`) are
  created by Java, not Flyway: `LogicalReplicationCreatorScheduler` -> `MIReportingService` ->
  `TaskResourceRepository` / `SubscriptionCreator`. The names are string literals in those classes and
  already exist in every environment; renaming one would create a second object, not rename the first.

## Entities
- There is no schema validation at start-up. A wrong mapping fails only when a query touches it, so a
  mapping change needs an integration test that writes and reads the field.
- Copy the existing mapping patterns exactly: Postgres enums use `@Enumerated(STRING)` +
  `@JdbcType(PostgreSQLEnumJdbcType.class)` + `columnDefinition`; timestamps are `OffsetDateTime` with
  `@JdbcTypeCode(Types.TIMESTAMP)` on a `TIMESTAMP` column; JSONB uses hypersistence `JsonType`.
- A Java enum constant is stored by name and must equal the Postgres enum label.
  `CFTTaskState.CONFIGURED` has no label and cannot be saved.
- A new `TaskResource` column also needs: a primary migration, the same column on replica `tasks`, and a
  decision about `task_history` / `reportable_task`. Use the `add-task-attribute` skill.

## Search
- A task is visible to user search only while `indexed = true` and its state is ASSIGNED or UNASSIGNED.
- Code that changes a task's `task_roles` must take the row through `indexed = false` -> `true`; a
  role-only change does not refresh the GIN entry. Updating the task's own searchable columns (state,
  assignee, location and so on) refreshes it without the flip, which is why claim and assign do not touch
  `indexed`.
- `RoleSignatureBuilder` and `SearchFilterSignatureBuilder` mirror the SQL functions `role_signatures` and
  `filter_signatures`. A format mismatch returns no rows and no error.
- The native SQL in `TaskResourceCustomRepositoryImpl` must repeat the index expression exactly. A
  mismatch there still returns the right rows, by scanning the table. Never change one side alone.
- Two search implementations exist: the signature query (production `POST /task`) and the Criteria path in
  `cft/query` (single-task permission checks, completable search, extended search). A change to matching
  rules goes in both.

## Things the replica depends on
- Every `UPDATE` of a primary `tasks` row is replicated and becomes one `task_history` row on the replica
  that repeats the task's last action, whether or not a reported column changed. That includes `indexed`
  flips, reindexing and backfills. An extra save of a task is therefore visible in reporting, and repeated
  assign-type actions raise `number_of_reassignments`.
- `tasks.last_updated_action` holds a `TaskAction` value, and the replica's PL/pgSQL compares those strings
  literally to derive assignments, completion and reassignment counts. Renaming a value or adding an
  action that assigns, unassigns or ends a task changes reporting.
- A task reaches `reportable_task` only if its first replicated change is `Configure` (UNASSIGNED) or
  `AutoAssign` (ASSIGNED). Code that writes a task's first row with any other action makes it invisible to
  reporting.
- `last_updated_timestamp`, `last_updated_user` and `last_updated_action` must be set on every write that
  should appear in history (`TaskActionAttributesBuilder`, `TaskManagementService`).

## Locks
`TaskResourceRepository.findById` takes a pessimistic write lock and fails immediately when the row is
locked. `findByIdAndWaitForLock` waits briefly. `getByTaskId` reads without a lock. Pick deliberately.

## Hand-run scripts
`src/main/resources/scripts/*.sql` are data fixes run manually in an environment, each with a rollback
twin. They are not migrations. A script that updates replica `tasks` fires the reporting triggers and adds
history rows; say so in the PR when writing one.

## Infrastructure
`infrastructure/main.tf` holds the server parameters this code relies on (`wal_level = logical`,
`azure.extensions`, `statement_timeout`). Changing them is a production change: confirm with the user.
