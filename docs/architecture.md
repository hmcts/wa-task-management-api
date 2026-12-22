# Architecture reference

What the service does, how a request travels through it, and which pieces have to change together.
The database schema, search indexing and logical replication are covered separately in
[database.md](database.md) and [replication-and-reporting.md](replication-and-reporting.md).

Class names below are relative to `src/main/java/uk/gov/hmcts/reform/wataskmanagementapi/`.

## Purpose

The Task Management API owns the **CFT Task Database**: the queryable record of every Work Allocation
task for HMCTS services. Camunda runs the workflow (BPMN) and hosts the decision tables (DMN); this service
keeps its own PostgreSQL copy of each task, decides who may see and act on it, and keeps Camunda's task
state in step.

- **Users** reach it through ExUI (S2S name `xui_webapp`): search, view, claim, assign, complete, cancel.
- **System callers** (`wa_task_monitor`, `wa_case_event_handler`, `wa_workflow_api`, `camunda_bpm`)
  initiate and terminate tasks, add warning notes and run bulk operations.
- **Reporting** reads a second database that the primary feeds through PostgreSQL logical replication.

## Request path

```
client -> S2S filter -> IDAM JWT -> controller (client tier check) -> service (role-assignment check)
       -> pessimistic lock on the task row -> change -> Camunda call -> save -> response
```

User mutations run that whole sequence inside one `@Transactional` method of
`services/TaskManagementService`. Camunda is called inside the database transaction, so a database failure
after the Camunda call does not undo Camunda.

The four authorisation layers and the steps for adding an endpoint are in
`.claude/rules/api-and-access-control.md`.

## Endpoints

| Method and path | Controller | Caller and check |
|---|---|---|
| `GET /task/{task-id}` | `TaskActionsController` | user; READ |
| `POST /task/{task-id}/claim` | `TaskActionsController` | user; (CLAIM or ASSIGN) with (OWN or EXECUTE) |
| `POST /task/{task-id}/unclaim` | `TaskActionsController` | user; UNCLAIM or UNASSIGN, and UNASSIGN is required when the task is assigned to someone else |
| `POST /task/{task-id}/assign` | `TaskActionsController` | user; depends on current and new assignee (below) |
| `POST /task/{task-id}/complete` | `TaskActionsController` | user; body `completion_options` additionally needs a privileged client |
| `POST /task/{task-id}/cancel` | `TaskActionsController` | user; CANCEL or CANCEL_OWN |
| `GET /task/{task-id}/roles` | `TaskActionsController` | user; a matching role with READ |
| `POST /task/{task-id}/notes` | `TaskActionsController` | exclusive client, no user token |
| `POST /task/delete` | `TaskActionsController` | privileged client and LaunchDarkly flag `wa-delete-task-by-case-id` |
| `POST /task/{task-id}/initiation` | `ExclusiveTaskActionsController` | exclusive client |
| `DELETE /task/{task-id}` | `ExclusiveTaskActionsController` | exclusive client (terminate) |
| `POST /task/operation` | `TaskOperationController` | exclusive client |
| `POST /task` | `TaskSearchController` | user; the production search |
| `POST /task/search-for-completable` | `TaskSearchController` | user; OWN or EXECUTE |
| `POST /task/extended-search` | `TaskSearchTestingController` | user; refused when `environment=prod` |
| `GET /task/searchByCaseId` | `SystemTaskSearchController` | IDAM email listed in `search.jurisdictionUsers`; no role assignments |
| `GET /task/task-types` | `TaskTypesController` | user with any role assignment |
| `GET /work-types` | `WorkTypesController` | user with any role assignment |
| `GET /task/{task-id}/history`, `/reportable`, `/assignments` | `MIReportingTestingController` | profiles `replica` or `preview` only; test support |

No OpenAPI file is checked in. `src/integrationTest/.../config/OpenAPIPublisherTest` generates it and
`.github/workflows/publish-openapi.yml` publishes it on every push to master.

## Task states

`cft/enums/CFTTaskState`: `UNCONFIGURED`, `PENDING_AUTO_ASSIGN`, `CONFIGURED`, `UNASSIGNED`, `ASSIGNED`,
`PENDING_RECONFIGURATION`, `COMPLETED`, `CANCELLED`, `TERMINATED`. Each carries a short code used in search
signatures. This is a different type from Camunda's `TaskState`; the Camunda copy of the state lives in the
task's local variable `cftTaskState`.

## Flows

### Initiation (`POST /task/{id}/initiation` -> `TaskManagementService.initiateTask`)
1. The controller checks the request has the fields in `config.initiationRequestRequiredFields`.
2. `CFTTaskDatabaseService.insertAndLock` inserts a skeleton row and holds its lock. A second initiation of
   the same id fails here with `DatabaseConflictException` (503), which makes initiation idempotent.
3. `CFTTaskMapper.mapToTaskResource` copies the request attributes on to the entity.
4. `ConfigureTaskService` runs the `services/configurators` in order: `ConstantVariablesConfigurator`,
   `RequiredVariablesConfigurator`, `CaseRelatedVariablesConfigurator`. The last one reads the case from
   CCD, evaluates the configuration and permissions DMNs and calculates the dates.
5. `TaskMandatoryFieldsValidator` checks `config.taskMandatoryFields`.
6. `TaskAutoAssignmentService` assigns the task when a role flagged auto-assignable with OWN has a
   SPECIFIC case role holder; lowest `assignment_priority` wins.
7. Camunda's `cftTaskState` is set and the task is saved.
8. The controller then calls `updateTaskIndex` in a new transaction to set `indexed = true`. Until that
   runs the task is invisible to search.

### Reconfiguration (`POST /task/operation`)
- `MARK_TO_RECONFIGURE` (`services/operation/MarkTaskReconfigurationService`): for a case id, sets
  `reconfigure_request_time` and **`indexed = false`** on active tasks. Marked tasks drop out of user
  search until they are reconfigured.
- `EXECUTE_RECONFIGURE` (`ExecuteTaskReconfigurationService` -> `TaskReconfigurationService`, `@Async` ->
  `TaskReconfigurationTransactionHandler`, one new transaction per task): lock, re-run the DMNs, validate,
  re-check the assignee, clear the request time, set `last_reconfiguration_time` and `indexed = true`.
  The HTTP call returns before the work finishes.
- Only DMN rows with `canReconfigure = true` are applied, and only for the attributes handled in
  `CFTTaskMapper.reconfigureTaskAttribute`. Permissions (`task_roles`) are replaced on every reconfigure.
- `EXECUTE_RECONFIGURE_FAILURES` only logs tasks whose reconfiguration is overdue.

### Other `/task/operation` types
`TaskOperationService` calls every `TaskOperationPerformService` bean and each one ignores operation types
that are not its own. Types (`controllers/request/enums/TaskOperationType`): `MARK_TO_RECONFIGURE`,
`EXECUTE_RECONFIGURE`, `EXECUTE_RECONFIGURE_FAILURES`, `UPDATE_SEARCH_INDEX` (`UpdateSearchIndexService`,
re-flags tasks left with `indexed = false`), `CLEANUP_SENSITIVE_LOG_ENTRIES`, `PERFORM_REPLICATION_CHECK`
(`ReplicationChecker`, replica profiles only). Filters are polymorphic on `@type`; a new filter class must
be registered in the `@JsonSubTypes` of `controllers/request/entities/TaskFilter`.

Nothing in this service schedules these. An external exclusive client (the task monitor) calls the
endpoint. The only `@Scheduled` job here is `schedulers/LogicalReplicationCreatorScheduler`.

### Search (`POST /task` -> `CFTTaskDatabaseService.searchForTasks`)
1. `controllers/request/SearchTaskRequestMapper` validates and normalises the request.
2. `SearchFilterSignatureBuilder` turns the filters into signature strings
   (`state:jurisdiction:roleCategory:workType:region:location`, `*` for "any").
3. `RoleSignatureBuilder` turns the user's role assignments into signature strings
   (`jurisdiction:region:location:roleName:caseId:permission:classification:authorisation`).
4. `repository/TaskResourceCustomRepositoryImpl` runs a native query: `WHERE indexed AND
   filter_signatures(...) && :filterSignature AND role_signatures(...) && :roleSignature`, first for the
   page of ids, then for the count. Entities are then loaded by id.
5. The response carries the union of the user's permissions on each task.

The permission letter in the role signature depends on the request context: `AVAILABLE_TASKS` asks for own
and claim, `ALL_WORK` for manage, everything else for read. EXCLUDED grants become a `case_id NOT IN`.

A second, older search (`cft/query/CftQueryService` with `TaskResourceDao` and JPA Criteria) serves
`/task/extended-search`, `/task/search-for-completable` and the single-task permission check. The two
paths apply slightly different matching rules, so a change to role matching has to be made, and tested, in
both. No feature flag switches between them.

### Claim, assign, unclaim
`claimTask` refuses with 409 when the task is assigned to someone else. `assignTask` is a no-op when the
assignee is unchanged and treats a null assignee as unclaim. What the assigner needs:

| From -> to | Required on the assigner |
|---|---|
| unassigned -> another user | ASSIGN |
| unassigned -> self | ASSIGN or CLAIM |
| another user -> self | UNASSIGN_CLAIM, or UNASSIGN and CLAIM, or UNASSIGN_ASSIGN, or UNASSIGN and ASSIGN |
| self -> another user | UNCLAIM_ASSIGN, or UNCLAIM and ASSIGN, or UNASSIGN_ASSIGN, or UNASSIGN and ASSIGN |
| another user -> a third user | UNASSIGN_ASSIGN, or UNASSIGN and ASSIGN |
| anyone -> nobody | UNASSIGN or UNCLAIM |

The new assignee must hold OWN or EXECUTE.

### Complete, cancel, terminate
- **Complete** needs OWN, EXECUTE, COMPLETE or COMPLETE_OWN; without COMPLETE the caller must be the
  assignee. It is idempotent, and tolerates Camunda having completed the task already.
- **Cancel** raises the BPMN escalation `wa-esc-cancellation` in Camunda. If Camunda no longer knows the
  task, the task is set to TERMINATED instead of failing.
- **Terminate** (`DELETE /task/{id}`) removes `cftTaskState` from Camunda history, records the
  `termination_process` and sets TERMINATED.
- **Delete by case** only stamps `case_deletion_timestamp`. No code in this service removes the rows.

### Dates and calendars
`services/calendar/` holds one `DateCalculator` per date type and interval rule, driven by
`DateTypeConfigurator`. Default order: `nextHearingDate`, `dueDate`, `priorityDate`, then intermediate
dates. Bank holidays come from calendar URLs named in the DMN output and are cached. `priority_date`
defaults to the due date.

## Camunda DMN

Decision keys are `<table>-<jurisdiction>-<caseType>` in lower case, with the jurisdiction as Camunda
tenant (`domain/DecisionTable`: `wa-task-configuration`, `wa-task-permissions`, `wa-task-completion`,
`wa-task-types`). `services/DmnEvaluationService` evaluates them;
`services/CaseConfigurationProviderService` combines CCD case data with the results.

- Configuration rows become task attributes through `CFTTaskMapper.mapVariableToTaskResourceProperty`,
  keyed by `domain/camunda/CamundaVariableDefinition`. **A DMN or initiation key that is not in that enum is
  silently ignored.**
- Permission rows become `task_roles` rows through `CFTTaskMapper.mapPermissions`. An unknown permission
  name throws.

## External services

| Client (`clients/`) | Service | Property | JSON |
|---|---|---|---|
| `CamundaServiceApi` | Camunda engine-rest | `camunda.url` | camelCase |
| `CcdDataServiceApi` | CCD data store | `core_case_data.api.url` | camelCase |
| `RoleAssignmentServiceApi` | Role Assignment Service | `role-assignment-service.url` | camelCase |
| `IdamWebApi` | IDAM user info and tokens | `idam.api.baseUrl` | snake_case |
| `BankHolidaysApi` | calendar JSON, URL built at call time | from DMN data | built by hand in `PublicHolidayService` with the injected `feignDecoder`; fields use explicit `@JsonProperty` |

`services/CamundaRetryService` retries Camunda writes. IDAM user info, the system user token, task types
and calendars are cached with Caffeine (`config/CaffeineConfiguration`, `caffeine.*` properties).

## Configuration switches

- `config.*` in `application.yaml`: client tiers, `allowedJurisdictions`, `allowedCaseTypes`,
  `taskMandatoryFields`, `initiationRequestRequiredFields`, `search.defaultMaxResults`.
- `search.jurisdictionUsers`: system users allowed to call `/task/searchByCaseId`, per jurisdiction.
- `environment`: `prod` disables the test-only endpoints; `local-arm-arch` changes how the replication
  subscription address is built.
- Spring profiles: `replica` and `preview` switch on the second datasource, replica Flyway migrations, the
  replication scheduler and the reporting test endpoints.
- LaunchDarkly (`config/features/FeatureFlag`): one production flag, `wa-delete-task-by-case-id`, checked
  by an interceptor on `/task/delete`.

## Things that must change together

| Change | Touch all of |
|---|---|
| New task attribute | see the `add-task-attribute` skill: migration(s), `entity/TaskResource`, `CamundaVariableDefinition`, `CFTTaskMapper` (four methods), `domain/task/Task`, `services/TaskMapper`, and the replica side when it is reported |
| New work type | `work_types` insert migration **and** `SearchTaskRequestMapper.ALLOWED_WORK_TYPES` |
| New permission type | `PermissionTypes`, `TaskRoleResource`, `CFTTaskMapper`, a migration, the signature SQL functions |
| Search signature format or abbreviations | `RoleSignatureBuilder`, `SearchFilterSignatureBuilder`, the short codes on `CFTTaskState` / `RoleCategory` / classification, **and** the SQL functions `filter_signatures` / `role_signatures`. A mismatch returns no results and no error |
| New v2 exception | exception class, `ErrorMessages` entry, `ApplicationProblemControllerAdvice` handler list |
| New jurisdiction or case type | `config.allowedJurisdictions` / `allowedCaseTypes` defaults, the Helm values under `charts/`, and the integration and functional test YAML |
| New calling service | `idam.s2s-authorised.services`, and a client tier if it needs one |
| Feign client request or response | the matching Pact consumer test (CCD, IDAM and Role Assignment have them; Camunda has none) |

## Traps

- **`indexed`**: a change to a task's roles alone does not refresh its search entry; the row has to go
  through `indexed = false` -> `true`. A change to the task's own searchable columns (state, assignee,
  location and so on) refreshes it without the flip. A task stuck at `false` is invisible to users;
  `UPDATE_SEARCH_INDEX` repairs it. Every flip is replicated and adds a `task_history` row on the replica.
- **Locks**: `TaskResourceRepository.findById` takes `PESSIMISTIC_WRITE` and fails immediately if the row
  is locked; `findByIdAndWaitForLock` asks for a 5-second lock timeout. Use `getByTaskId` for a plain read.
- **Shared `ObjectMapper`**: `CamelCaseFeignConfiguration` reconfigures an injected mapper for the camelCase
  clients. REST responses use their own mapper, but classes that inject `ObjectMapper` may depend on the
  current behaviour. Do not tidy this up as a side effect of other work.
- **Time zones**: `CFTTaskMapper.mapDate` uses the JVM default zone; role-assignment validity checks use
  Europe/London.
- **`TerminationProcess` values are irregular** (`EXUI_CASE-EVENT_COMPLETION` has a hyphen). An unknown
  value on the request is ignored, not rejected.
- **Integration tests do not exercise the security filter chain** (filters off, permit-all test config).
