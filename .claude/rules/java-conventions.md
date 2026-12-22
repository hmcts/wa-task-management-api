---
paths:
  - "src/**/*.java"
---

# Java conventions the build enforces

Compilation, Checkstyle and PMD all fail the build, so match these while writing rather than fixing afterwards.

- **Compiler**: every source set compiles with `-Xlint:unchecked -Werror`. An unchecked operation breaks
  the build, in tests too: an unchecked cast, or a raw type assigned to a parameterised one
  (`List<String> list = mock(List.class)`). Use typed `@Mock` fields and typed collections.
- **Checkstyle** (`config/checkstyle/checkstyle.xml`, all source sets, zero warnings allowed):
  - 120 columns, 4-space indent, 4-space continuation, no tabs, braces always.
  - Imports: third-party first (including `uk.gov.hmcts...`), blank line, `java.*`/`javax.*`, blank line,
    static imports. Alphabetical inside each group. No star imports, no unused imports.
  - At most 4 consecutive capitals in a class, method or variable name: `CFTTaskMapper` is at the limit,
    `IDAMTokenGenerator` fails. `static final` constants are exempt.
  - Binary operators go at the start of the wrapped line. Overloads sit next to each other.
- **PMD** (`config/pmd/ruleset.xml`) runs on `src/main` only. Suppress a rule only the way the codebase
  already does it, with a class-level `@SuppressWarnings("PMD.RuleName")`, and only when a refactor is not
  reasonable.
- **Style in use**: constructor injection, Lombok (`@Slf4j`, `@Getter`, `@Builder`, `@EqualsAndHashCode`,
  `@ToString`), parameterised SLF4J logging with the task id. Never log tokens, case data or user details.
- **JSON** is snake_case globally, unknown request properties are rejected and absent values are omitted
  (`config/JacksonConfiguration.java`). Feign clients for Camunda, CCD and Role Assignment use camelCase.
- **Look-alike types**: there are two `SecurityClassification` enums (`cft/enums` and `domain/camunda`), and
  `CFTTaskState` is not Camunda's `TaskState`. Check the import before using either.

Quick checks: `./gradlew compileJava compileTestJava` for compile errors,
`./gradlew checkstyleMain checkstyleTest pmdMain` for static analysis without running tests.
