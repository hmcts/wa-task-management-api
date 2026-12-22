---
paths:
  - "src/functionalTest/**"
  - "src/contractTest/**"
  - "src/smokeTest/**"
---

# Functional, smoke and contract tests

**Never run `functional`, `smoke` or `tests` without the user naming the target environment in this
conversation.** All three send requests to whatever `TEST_URL` points at.

## Smoke (`src/smokeTest`, task `smoke`)
One JUnit 5 test, no Spring context: `GET /` on `TEST_URL` and expect a welcome response. Check a change
with `./gradlew compileSmokeTestJava checkstyleSmokeTest`.

## Functional (`src/functionalTest`, task `functional`)
- These call a deployed API at `TEST_URL` and real IDAM, S2S, CCD, Camunda and Role Assignment services.
  They create real users, cases and tasks in whatever environment the shell variables point at, which is
  shared AAT if the HMCTS variables are exported.
- They are JUnit 4: `@RunWith(SpringIntegrationSerenityRunner.class)`, `org.junit.Test`, public methods,
  Hamcrest and REST Assured (`SerenityRest`). Follow that style inside this source set; do not convert to
  JUnit 5.
- The Spring context they start is only a bean container (profile `functional`, in-memory H2, Flyway off).
  All behaviour under test happens over HTTP.
- To check a functional test compiles and passes Checkstyle without running it:
  `./gradlew compileFunctionalTestJava checkstyleFunctionalTest`.
- A local run needs wa-kube-environment on minikube with the WA CCD definitions and the BPMN/DMN deployed
  (README, "Run tests"). `GetSystemTaskSearchControllerTest` also needs `WA_SEARCH_EMAIL` set on the API
  process: `application.yaml` defaults it to empty, whatever the README says.

## Contract (`src/contractTest`, task `contract`)
- Consumer tests for the services this API calls: `consumer/ccd`, `consumer/idam`,
  `consumer/roleassignment` and `wataskconfigurationapi/consumer/{ccd,roleassignment}`. There is no
  consumer pact for Camunda.
- `consumer/wa/**` are consumer-side pacts whose provider is this API (`wa_task_management_api_*`).
  Provider tests (`provider/**`) verify this API against the pacts held in the Pact broker.
- Run consumer tests only, with no broker needed: `./gradlew contract --tests '*.consumer.*'`.
  Plain `./gradlew contract` also runs the provider tests, which read the broker at `PACT_BROKER_FULL_URL`
  (default `http://localhost:9292`).
- Mock-server ports are fixed (8991, 8891, 8892). Never run two contract runs at once.
- `pactPublish`, `runAndPublishConsumerPactTests` and `runProviderPactVerification` write to the broker.
  Run them only when the user asks.
- Change a Feign client in `src/main/.../clients` or the request it sends: update the matching consumer
  test where one exists (CCD, IDAM, Role Assignment). Change a controller's request or response shape: update the matching provider test and tell the
  user that consumers (ExUI and the other WA services) are affected.
