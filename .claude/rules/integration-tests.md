---
paths:
  - "src/integrationTest/**"
  - "src/testUtils/**"
---

# Integration tests (`src/integrationTest`, Gradle task `integration`)

Docker must be running. PostgreSQL comes from Testcontainers and the real Flyway migrations run against it,
so these tests are the first place a bad migration shows up.

## Pick the lightest style that proves the behaviour
| Style | Use for | Notes |
|---|---|---|
| `@DataJpaTest` + `@ActiveProfiles("integration")` + `@AutoConfigureTestDatabase(replace = NONE)` + `@Sql` | repository and query logic (`cft/query/{ia,wa}`) | fastest; one primary container |
| `@IntegrationTest` (`config/IntegrationTest.java`) | controllers and services end to end | full context, profile `integration`, IDAM / security / LaunchDarkly replaced by test configs |
| `@ReplicaIntegrationTest` | anything asserting on the replica: `task_history`, `reportable_task`, `task_assignments`, replication health | starts two containers plus logical replication; slow; only four classes use it |

- External clients are replaced with `@MockitoBean`. `@MockBean` is not used anywhere; do not introduce it.
- Controller tests use `MockMvc` with `@AutoConfigureMockMvc(addFilters = false)` and
  `IntegrationSecurityTestConfig` permits every request. They prove controller, service and database
  behaviour. They do not prove the S2S filter or JWT rules; a change to `SecurityConfiguration` needs a
  functional test or an explicit security test.
- Seed data with `@Sql` scripts under `src/integrationTest/resources/scripts/{ia,wa}` (clean up with
  `scripts/cleanup/data.sql`) or by saving entities through `CFTTaskDatabaseService`. Helpers:
  `utils/TaskTestUtils`, `ServiceMocks`, `ControllerTestStubs`, `IntegrationTestUtils`.
- Replication is asynchronous. Every read from the replica goes inside Awaitility `await().until(...)`,
  as `MIReplicaReportingServiceTest` does; `ReplicaIntegrationTestUtils` has the set-up and tear-down.
  A direct read straight after a write is a flaky test.

## Environment traps
- Tests run on **PostgreSQL 11.4** (`application-integration.yaml`, `application-replica.yaml`). Deployed
  databases run a newer major version (`infrastructure/variables.tf`). SQL in migrations has to work on
  both, so avoid syntax newer than 11 (`CREATE OR REPLACE TRIGGER`, `MERGE`, publication row filters or
  column lists).
- Do not export `ENVIRONMENT` when running replica tests. The default `local-arm-arch` is what makes
  `SubscriptionCreator` use the container network address; any other value makes it connect to the wrong
  host.
- `config/OpenAPIPublisherTest` is run by a GitHub workflow by class name to publish the API spec. Do not
  rename or move it.

## Running
```bash
./gradlew integration --tests '*PostClaimByIdControllerTest'
./gradlew integration --tests '*cft.query.wa.CftQueryServiceClaimTaskTest'   # same class name exists under ia
./gradlew integration --tests '*MIReplicaReportingServiceTest'               # replica style, slow
```
- `integration` is `failFast`. Read results with `.claude/scripts/gradle-summary.sh integration`.
- `./gradlew build` and `./gradlew jacocoTestReport` both depend on `integration`, so they need Docker too.
