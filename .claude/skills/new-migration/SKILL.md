---
name: new-migration
description: Write a new Flyway migration for the primary or replica database - correct version and name, starting from the latest definition of any object it replaces, with the matching change on the other database. Use for any schema, function, trigger, index, enum or reference-data change.
argument-hint: "<primary | replica | both> <what should change>"
---

# New Flyway migration

Request: $ARGUMENTS

Existing migrations are immutable and a hook blocks edits to them. Everything below is about writing a
new file correctly.

## 1. Read first
- Primary change: `docs/database.md` (the section for the object involved).
- Replica change, or any change to `tasks` columns: `docs/replication-and-reporting.md`, sections
  "Triggers and functions on the replica" and "Changing things safely".

## 2. Get the file names
```bash
.claude/scripts/next-migration.sh
```
Name: `V1.0.<n>__<snake_case_description>.sql`. The two folders are numbered independently. If two
migrations are needed in one folder, take consecutive numbers.

## 3. If the migration replaces a function, view, trigger or index
```bash
.claude/scripts/sql-object-history.sh <object_name> primary
.claude/scripts/sql-object-history.sh <object_name> replica
```
Read the file marked `LATEST DEFINITION` in full and copy the whole object from it. Then make the change.
Never start from an earlier version and never write a partial body.

## 4. Decide what the other database needs
| Primary change | Replica counterpart |
|---|---|
| column on `tasks` | same column on replica `tasks` (TEXT for an enum); the replica migration must not arrive later than the primary one |
| value needed in reporting | `task_history` and `reportable_task` columns; full replacement of `add_task_history` and `add_reportable_task` |
| new state, role category, jurisdiction, case type, termination process | label CASE blocks in `add_reportable_task` |
| change to `task_roles`, indexes, search functions | none (not replicated) |

For a new task attribute end to end, use the `add-task-attribute` skill instead; it includes this one.

## 5. Write the SQL
- Schema-qualify every object (`cft_task_db.`, `analytics.`).
- Valid on PostgreSQL 11.4, 14 and 17.
- `ALTER TYPE ... ADD VALUE IF NOT EXISTS` alone in its own file.
- New `tasks` columns nullable or defaulted.
- Replica triggers: `ENABLE ALWAYS`, restated whenever a trigger is recreated.
- Replica trigger functions: no new exception for bad data; `RAISE WARNING` and return.
- `add_reportable_task`: update DECLARE, the cursor SELECT, `FETCH INTO`, INSERT and UPDATE together.
- New replica table: `GRANT SELECT ON ... TO "${dbReaderUsername}";`
- Search functions: keep the function, the `search_index` expression, `TaskResourceCustomRepositoryImpl`
  and the Java signature builders identical in argument order and abbreviations.

## 6. Stop and ask before writing if the migration would
- scan or rewrite all of `tasks` (index build, unbatched update, rewriting `ALTER TABLE`): the primary has
  a 60-second statement timeout;
- need a full search reindex afterwards (a changed signature function body or abbreviation);
- need an extension that `infrastructure/main.tf` does not allow;
- change the publication, the slot or the subscription.

Explain the production consequence and the options, then let the user choose.

## 7. Java and tests
- Update entities, enums and native queries that the SQL change affects.
- Add or extend an integration test that exercises the new object.
  - Primary: any `@IntegrationTest` or `@DataJpaTest` class runs all primary migrations.
  - Replica: only `@ReplicaIntegrationTest` classes run replica migrations; reporting functions are covered
    in `MIReplicaReportingServiceTest`.
```bash
./gradlew integration --tests '*<TestClass>'
./gradlew integration --tests '*MIReplicaReportingServiceTest' --tests '*ReplicationCheckerTest'
```

## 8. Review and report
- Run the `migration-reviewer` agent on the new files and act on what it finds.
- Run `next-migration.sh` again after `git fetch origin master`; renumber if master moved.
- In the summary, list each file, what it does, and any step someone must take in an environment
  (ordering between databases, reindex, manual script).
