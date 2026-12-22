---
paths:
  - "src/test/**"
---

# Unit tests (`src/test`, Gradle task `test`)

AGENTS.md section IV sets the quality bar. This file records how that applies to the code as it is today.

## Shape
- Plain JUnit 5 with `@ExtendWith(MockitoExtension.class)`. No Spring context: `@SpringBootTest` belongs in
  `src/integrationTest`.
- Class `<ClassUnderTest>Test` in the mirrored package. Methods are snake_case sentences:
  `should_return_403_when_user_has_no_role_assignments`.
- Build the subject in `@BeforeEach` through its constructor (the prevailing style) so a new dependency
  shows up as a compile error.
- New assertions use AssertJ. Older files mix Jupiter, Hamcrest and JUnit 4 assertions; leave them alone
  unless the test itself is being rewritten.
- One behaviour per test. Cover the failure path of every collaborator call (`assertThatThrownBy` with the
  exact exception type and message, or the HTTP status for controllers).

## Time and fixtures
- **There is no `Clock` bean.** Production code calls `OffsetDateTime.now()` and `ZonedDateTime.now()`
  directly; `services/SystemDateProvider` is the only seam and returns a formatted string. For new
  time-dependent logic, pass the time in as a parameter. A `Clock` abstraction is a change to propose on
  its own, not to add inside a feature. For existing code, assert on a captured value
  with a tolerance rather than on equality with `now()`.
- **`src/test` cannot see `src/testUtils`.** testUtils depends on the test classpath, not the reverse, and
  is for integration and functional tests. Shared unit fixtures live in `src/test/.../data/`
  (`RoleAssignmentCreator`, `RoleAssignmentForSearchDataCreator`) and `src/test/.../services/CamundaHelpers`.
  Extend those before building another large fixture inline.

## Running
```bash
./gradlew test --tests '*CFTTaskMapperTest'
./gradlew test --tests '*CFTTaskMapperTest.should_map_task_attributes_to_cft_task'
./gradlew test --tests '*TaskManagementServiceUnitTest$*'             # every @Nested class inside it
```
- Some class names exist in both `src/test` and `src/integrationTest` (`CFTTaskDatabaseServiceTest`, for
  one). The Gradle task picks the source set, so `test --tests` only ever runs the unit version.
- `test` is `failFast`: the first failure stops the task, so later failures are not reported yet.
- Console output is huge. Read `.claude/scripts/gradle-summary.sh test` instead of the log.
- The nightly build runs Pitest over these tests with an 80% mutation threshold. A test that only
  executes code without asserting on its result will pass here and fail there.
