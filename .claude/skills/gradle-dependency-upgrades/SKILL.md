---
name: gradle-dependency-upgrades
description: Upgrade Gradle dependencies in this repo - Spring Boot alignment, CVE remediation, HMCTS shared library bumps, and OWASP suppressions for false positives. Use when asked to upgrade or bump a dependency, fix a CVE or a failing security scan, align Spring versions, or review what is out of date.
argument-hint: "[dependency or CVE id]"
---

# Dependency upgrades

Target for this run: $ARGUMENTS (empty means "review what is out of date and propose a set").

## 1. See what is available
```bash
mkdir -p build/tmp/claude && ./gradlew dependencyUpdates --console=plain > build/tmp/claude/dependency-updates.log 2>&1; echo "exit=$?"
```
Read `build/dependencyUpdates/report.txt`. The task already rejects unstable candidates (`rejectVersionIf`
in `build.gradle`). Renovate raises minor and patch updates by itself after a 30-day release age
(`.github/renovate.json`), so check for an open PR before duplicating one:
`gh pr list --label dependencies --state open`.

## 2. Decide what to change, in this order
1. **Spring Boot plugin version** (`org.springframework.boot` in the `plugins` block). It drives every
   BOM-managed version. Prefer bumping it over pinning individual Spring artifacts.
2. **Explicit overrides that exist for CVEs.** `build.gradle` pins several versions the BOM would otherwise
   manage: the `spring-security` and `logback` dependency sets, `tomcat-embed-*`, `log4j`, `slf4j`,
   `commons-io`, `json-smart`, `snakeyaml`, and a forced `hibernate-core`. After a Boot bump, compare each pin
   with what the BOM now provides and remove pins the BOM already satisfies. Keep a pin only when it is
   higher than the BOM and still needed, and say which CVE it is for.
3. **HMCTS libraries**: `service-auth-provider-java-client`, `core-case-data-store-client`,
   `java-logging`, `document-management-client`, `fortify-client`. These come from the HMCTS Azure Artifacts
   repository declared in `repositories`.
4. Everything else.

Check how a version is actually resolved before and after:
```bash
./gradlew dependencyInsight --dependency <artifact> --configuration runtimeClasspath --console=plain
```

## 3. Things in this build that bite
- `hibernate-core` appears twice: a dependency on `org.hibernate:hibernate-core` and a `resolutionStrategy`
  that forces `org.hibernate.orm:hibernate-core`. Run `dependencyInsight --dependency hibernate-core` and
  report the resolved version before touching either. `hypersistence-utils-hibernate-63` must match the
  Hibernate line in use.
- `spring-boot-starter-oauth2-client` is pinned to a 2.7.x version on a Boot 3 application. Do not "fix"
  it in passing; raise it with the user as its own change.
- `flyway-core` (runtime) and the Flyway Gradle plugin are on different major versions. A `flyway-core`
  major bump changes PostgreSQL support packaging (`flyway-database-postgresql` from Flyway 10) and must
  be proven with the replica integration tests.
- The Pact plugin carries a comment: if its version changes, confirm the Serenity report still works.
- The PostgreSQL JDBC driver, Testcontainers and Hibernate together decide whether the replica tests pass.
  After bumping any of them run `./gradlew integration --tests '*ReplicationCheckerTest'` early.
- Compilation uses `-Werror`. A library that newly deprecates or changes generics can fail the build with
  a warning; fix the call site rather than relaxing the compiler flags.

## 4. CVEs and suppressions
- The security scan runs in the nightly Jenkins pipeline. Running `./gradlew dependencyCheckAnalyze`
  locally downloads the NVD database, is slow, and calls an external service: ask the user first.
- Fix a real CVE by upgrading. Use `config/owasp/suppressions.xml` only for a false positive (the CVE
  does not apply to the artifact or the code path), and write the entry with a `<notes>` explanation, the
  narrowest match (`<packageUrl>` plus `<cve>`), and an `until` date so it expires:
  ```xml
  <suppress until="2027-06-30Z">
    <notes>CVE-XXXX-NNNN applies to <component> only when <condition>; not used here. Ticket RWA-NNNN.</notes>
    <packageUrl regex="true">^pkg:maven/group/artifact@.*$</packageUrl>
    <cve>CVE-XXXX-NNNN</cve>
  </suppress>
  ```
  The file is currently empty. Never add a blanket suppression.

## 5. Verify
1. `./gradlew dependencies --configuration runtimeClasspath --console=plain` before and after, and diff
   the two outputs for transitive changes nobody asked for.
2. Run the `verify` skill in full (static analysis, unit and integration tests).
3. `./gradlew contract --tests '*.consumer.*'` whenever Pact, Jackson, Spring Web or Feign moved.

## 6. Report
One upgrade theme per commit. List each artifact as `old -> new`, why (CVE id, alignment, or routine),
every pin removed or added, the verification that ran, and anything left for the nightly scan to confirm.
