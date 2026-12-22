---
name: add-task-attribute
description: Add a new attribute (column) to a task end to end - primary and replica migrations, the JPA entity, Camunda variable and DMN mapping, the API response, reconfiguration, optional reporting and search, and the tests. Use when a ticket asks for a new field on a task or on the task API.
argument-hint: "<attribute name> <type> <where the value comes from>"
---

# Add a task attribute

Request: $ARGUMENTS

A task attribute crosses two databases and about ten Java classes. Missing one does not fail the build:
the value is silently dropped at that hop.

## 1. Settle these before writing code
Answer from the ticket; ask the user for any that are unclear.

1. **Source**: Camunda process variable at initiation, the configuration DMN, set by the service itself,
   or supplied by an API caller?
2. **Reconfigurable**: can the configuration DMN change it later (`canReconfigure`)? Is it an *input* the
   reconfiguration DMN needs?
3. **In the API response** (`GET /task/{id}`, search results)?
4. **In reporting**: must it reach `task_history` and `reportable_task` on the replica, or is the plain
   replica `tasks` copy enough? (`indexed` and `case_deletion_timestamp` stop at `tasks`;
   `termination_process` goes all the way.)
5. **Searchable or sortable**? A new sort key is small. A new *filter* inside the signature is a redesign
   of the search index: stop and discuss.

## 2. Database
Use the `new-migration` skill for the mechanics. For a column `my_attribute`:

- **Replica** `dbreplica/migration`: `ALTER TABLE cft_task_db.tasks ADD COLUMN my_attribute <type>;`
  (TEXT if the primary type is an enum). Always, even when reporting does not need it: every primary
  `tasks` column is published, and a replica without the column stops applying changes.
- **Primary** `db/migration`: `ALTER TABLE cft_task_db.tasks ADD COLUMN my_attribute <type>;` nullable or
  with a default.
- **If reporting needs it** (question 4), also on the replica:
  - add the column to `cft_task_db.task_history` and `cft_task_db.reportable_task`;
  - replace `add_task_history` in full from its latest definition, adding the column to both lists;
  - replace `add_reportable_task` in full from its latest definition, adding it to DECLARE, the cursor
    SELECT, `FETCH INTO`, INSERT and UPDATE.
  Find the latest definitions with `.claude/scripts/sql-object-history.sh <name> replica`.

## 3. Java, in the order the value flows
Paths are under `src/main/java/uk/gov/hmcts/reform/wataskmanagementapi/`.

| # | Class | What to add | Needed when |
|---|---|---|---|
| 1 | `entity/TaskResource` | field with `@Schema(name = "my_attribute")` and the mapping annotations used by a neighbouring field of the same type; getter and setter | always |
| 2 | `domain/camunda/CamundaVariableDefinition` | constant with the camelCase variable name and type | value comes from Camunda or a DMN |
| 3 | `services/CFTTaskMapper.mapToTaskResource` | read the variable at initiation | value comes from a Camunda variable |
| 4 | `services/CFTTaskMapper.mapVariableToTaskResourceProperty` | `case` for the configuration DMN result | value comes from the configuration DMN |
| 5 | `services/CFTTaskMapper.reconfigureTaskAttribute` | `case`, applied only when the DMN row has `canReconfigure` | reconfigurable |
| 6 | `domain/camunda/ReconfigureInputVariableDefinition` (and a `@Mapping` in `services/TaskEntityToReconfigureInputVariableDefMapper` if the names differ) | field | the reconfiguration DMN needs it as input |
| 7 | `domain/task/Task` and `services/CFTTaskMapper.mapToTaskWithPermissions` | field with `@Schema`, set from the entity | returned by the API |
| 8 | `services/TaskMapper.mapToTaskObject` | read the Camunda variable | the Camunda-backed task view should show it |
| 9 | `entity/BaseTaskHistoryResource` or `entity/ReportableTaskResource`, `entity/replica/ReplicaTaskResource` | field | reporting needs it and the test endpoints should show it |
| 10 | `domain/search/SortField`, `services/TaskSearchSortProvider` | sort key in camelCase and snake_case | sortable |

Notes:
- `TaskResource` has many constructors used by tests and mappers. Prefer a setter for the new field, as
  `terminationProcess` and `caseDeletionTimestamp` do, over widening a constructor.
- `Task` is serialised in snake_case and the object mapper omits absent values.
- The reconfiguration mapper is MapStruct with unmapped targets ignored: a field with the same name on
  both sides maps by itself, a different name maps to nothing without `@Mapping`.
- If the attribute is a new Postgres enum: own migration for the type, Java constant names equal to the
  labels, and the three-annotation mapping shown in `docs/database.md`.
- If the service sets the value during an action, set it where the action sets `lastUpdatedAction`, so one
  replicated change carries both.

## 4. Tests
| Test | Covers |
|---|---|
| `src/test/.../services/CFTTaskMapperTest` | rows 3, 4, 5, 7 |
| `src/test/.../services/TaskEntityToReconfigureInputVariableDefMapperTest` | row 6 |
| an integration test that saves and reloads a `TaskResource` with the field set (for example in `src/integrationTest/.../repository/TaskResourceRepositoryTest`) | the column mapping; nothing else would catch a wrong type |
| `src/integrationTest/.../services/MIReplicaReportingServiceTest` | the value arriving in replica `tasks`, and in `task_history` / `reportable_task` if reported |
| controller integration test for the endpoint that returns it | the JSON name |

Functional tests under `src/functionalTest` assert on response bodies against a deployed environment.
Update their expectations if the response changed, and compile them; do not run them.

## 5. Verify and report
Run the `verify` skill (include the replica classes), then the `migration-reviewer` agent.

Report: the answers to the five questions, each file changed, and the release note for whoever deploys it:
the replica column must exist no later than the primary one, and whether existing rows need a backfill.
