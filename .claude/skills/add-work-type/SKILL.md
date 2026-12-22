---
name: add-work-type
description: Add one or more work types - the insert migration, the search allow-list and every test that lists work types. Use when a ticket asks for a new work type or work type label.
argument-hint: "<work_type_id> \"<Label>\" [more pairs]"
---

# Add a work type

Request: $ARGUMENTS

Work types live in the `work_types` table and are inserted only by migrations. Search validates the
`work_type` filter against a hard-coded list, so a work type that is in the table but not in the list can
be stored on a task and returned by `GET /work-types`, yet cannot be searched for.

## 1. Migration
```bash
.claude/scripts/next-migration.sh
```
New file `src/main/resources/db/migration/V1.0.<n>__add_new_work_types.sql`:
```sql
INSERT INTO cft_task_db.work_types (work_type_id, label) VALUES
    ('my_work_type', 'My Work Type');
```
- Ids are lower snake_case and are the value the configuration DMN returns as `workType`.
- No replica migration: `work_types` rows reach the replica through replication.
- To change a label, write an `UPDATE ... WHERE work_type_id = '...'` in a new migration. No migration
  has done this yet; do not copy V1.0.5, which drops and recreates the table.

## 2. The search allow-list
Append the ids to `ALLOWED_WORK_TYPES` in
`src/main/java/uk/gov/hmcts/reform/wataskmanagementapi/controllers/request/SearchTaskRequestMapper.java`,
in the same order as the migration.

## 3. Tests that enumerate work types
Each of these lists every work type and fails, or silently stops covering the new one, if left alone.
Find them all with a search for the most recently added id:
```bash
rg -l "queries_stf" src
```
Today that is:
| File | What to update |
|---|---|
| `src/integrationTest/.../services/CFTWorkTypeDatabaseServiceTest` | the expected count and the id at each position |
| `src/integrationTest/.../controllers/WorkTypesControllerTest` | the expected list returned by `GET /work-types` |
| `src/integrationTest/.../controllers/PostTaskSearchControllerTest` | the "must be one of [...]" message and the list of searchable work types |
| `src/integrationTest/resources/scripts/search_task_work_types.sql` | one seeded task per work type |
| `src/contractTest/.../provider/WorkTypeProviderTest` | the list the provider state returns (compile only) |
| `src/functionalTest/.../watasks/controllers/GetWorkTypesControllerTest` | expected list (compile only; functional tests run against a deployed environment) |

`src/test/.../controllers/request/SearchTaskRequestMapperTest` reads `ALLOWED_WORK_TYPES` itself and needs
no edit; run it anyway.

## 4. Verify
```bash
./gradlew test --tests '*SearchTaskRequestMapperTest'
./gradlew integration --tests '*CFTWorkTypeDatabaseServiceTest' --tests '*WorkTypesControllerTest' --tests '*PostTaskSearchControllerTest'
./gradlew compileFunctionalTestJava compileContractTestJava checkstyleFunctionalTest checkstyleContractTest
```
Then the `verify` skill for the full run.

## 5. Report
The ids and labels added, the migration file, and a reminder that the configuration DMN of the owning
service must return the new id before any task uses it.
