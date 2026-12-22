---
paths:
  - "src/main/java/**/controllers/**"
  - "src/main/java/**/auth/**"
  - "src/main/java/**/exceptions/**"
  - "src/main/java/**/config/SecurityConfiguration.java"
  - "src/main/java/**/services/TaskManagementService.java"
  - "src/main/java/**/services/RoleAssignmentVerificationService.java"
---

# REST endpoints and access control

Every request passes up to four checks. A new or changed endpoint must be deliberate about each one.

| Layer | Where | What it decides |
|---|---|---|
| 1. S2S token | `ServiceAuthFilter`, wired in `config/SecurityConfiguration.java` | calling service is in `idam.s2s-authorised.services` (`WA_S2S_AUTHORIZED_SERVICES`) |
| 2. IDAM JWT | same class, OAuth2 resource server, issuer allow-list | a valid user token, unless the path is in the `permitAll` list |
| 3. Client tier | `auth/restrict/ClientAccessControlService` | `hasExclusiveAccess` (system callers: task monitor, case event handler, workflow API, Camunda) or `hasPrivilegedAccess` (ExUI, case disposer); lists in `config.exclusiveAccessClients` / `config.privilegedAccessClients` |
| 4. Role assignments | `auth/access/AccessControlService` then `PermissionRequirementBuilder` checks in the service | the user's Role Assignment Service roles match a `task_roles` row carrying the needed permission |

There are **no `@PreAuthorize` annotations** in this codebase. All authorisation is explicit code, so a
missing call is a missing check and nothing will flag it.

## Adding or changing an endpoint
1. Controller extends `BaseController`, uses constructor injection and carries `@Operation` / `@ApiResponse`
   annotations (the published OpenAPI spec is generated from them).
2. Controllers only validate, authorise at layer 3 and delegate. Business rules and layer 4 live in
   `services/`.
3. User endpoint: `accessControlService.getRoles(authToken)` in the controller, then a
   `PermissionRequirements` check in the service through `RoleAssignmentVerificationService`. A failed check
   writes a `sensitive_task_event_logs` row and returns 403; a task id that does not exist returns 404.
4. System endpoint with no user token: guard with `hasExclusiveAccess` or `hasPrivilegedAccess`, throw
   `GenericForbiddenException(GENERIC_FORBIDDEN_ERROR)` otherwise, and add the path to the `permitAll`
   matchers in `SecurityConfiguration`. Those matchers look like digit regexes (`/task/{\\d+}`) but match
   any single path segment, so `/task/operation` and `/task/delete` are already JWT-exempt. Check what a new
   `/task/<word>` path inherits.
5. A new calling service must be added to the S2S allow-list default in `application.yaml`
   (`idam.s2s-authorised.services`). The charts in this repo do not override `WA_S2S_AUTHORIZED_SERVICES`,
   but an environment can do so outside this repo, so tell the user the deployed configuration needs the
   same entry.
6. Responses set `cacheControl(CacheControl.noCache())`. Most class-level mappings declare
   `consumes = APPLICATION_JSON_VALUE` (`WorkTypesController` and `TaskTypesController` do not), so a GET
   in such a class needs `consumes = ALL_VALUE`.
7. Test endpoints must refuse to run when `environment` is `prod`, as `TaskSearchTestingController` does.

## Permissions
- `auth/permission/entities/PermissionTypes` lists them; each maps to a boolean column on `task_roles`
  (`REFER` is transient and not stored).
- `PermissionRequirementBuilder` chains evaluate strictly left to right with no operator precedence. Build
  nested requirements explicitly instead of relying on AND-before-OR.
- Role matching for permission checks (`cft/query/RoleAssignmentFilter.buildRoleAssignmentConstraints`):
  `SPECIFIC`, or (`STANDARD` or `CHALLENGED`) and not `EXCLUDED`. `BASIC` grants never match there.
  `GET /task/{task-id}/roles` uses `buildQueryToRetrieveRoleInformation` instead, which matches on role
  name and `read` only, whatever the grant type.
- A new permission type touches `PermissionTypes`, `entity/TaskRoleResource`, `CFTTaskMapper`
  (`mapPermissions` and `evaluatePermissionsFoundAndCollectResults`), a primary migration, and the search
  signature functions if it should be searchable.

## Errors
Two advice classes produce two response shapes. Match the one the neighbouring endpoints use.
- `controllers/advice/ApplicationProblemControllerAdvice`: `application/problem+json` for the
  `exceptions/v2/*` family. A new v2 exception needs the class (extends `AbstractThrowableProblem`), an
  entry in `exceptions/v2/enums/ErrorMessages`, **and a line in the explicit `@ExceptionHandler` list** in
  that advice. Leave it out of the list and the client gets a generic 500.
- `controllers/advice/CallbackControllerAdvice`: the older `{timestamp, error, status, message}` shape.

## Tests an endpoint change needs
Unit test for the controller and for the service rule; an `@IntegrationTest` controller test for the
database path; a Pact provider test if the request or response shape changed; and, because integration
tests run with security filters off, a functional test or explicit security test when the change is to
who may call the endpoint.
