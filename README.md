# Task Management API

[![GitHub branch status](https://img.shields.io/github/checks-status/hmcts/wa-task-management-api/master?label=Build%20Status)](https://github.com/hmcts/wa-task-management-api)
![Codecov](https://img.shields.io/codecov/c/github/hmcts/wa-task-management-api)

[![License: MIT](https://img.shields.io/github/license/hmcts/wa-task-management-api)](https://opensource.org/licenses/MIT)

Last reviewed on: **15/04/2025**

#### What does this app do?

Provides API endpoints that enable clients to create and manage Tasks in the CFT Task Database.

<!--
    Sequence Diagram Source:
    http://www.plantuml.com/plantuml/uml/lPLHQzim4CUVSv_Yo9vDdbT8QDfiOz2nGFi5BjB55hPEddHQLag_-vAORKxcCTgaqQF-Vtx7_MJmTLAAcdq3bRECwn1q5Nu0fDf9Iv4yfefis3WfKMFcWuI_PHR3-0IZUOnXSnkQ4771tDxNZpTDvkszqH1lGhGSkzHIh5VxwCwj-Su9_oSbKvSnPB5Tuzty_U9syH56C5fIL6TSIw9zHdz-ltDCsbHE6Pu1r6d3-42fnYyaLB9dKPmlFmDGra16tNTInY3G_i7Xs3IEHGjgs_5Xe5jKuJjKrt173KC-YwLYrVgYRKZN8Ven04odQ1fo7gTJWFw0OZP8nIjSVhr_kCB9BfqyEViysGC0Xll5R7XuZyHIEk4YSjA_gBWzaJL7mPIDuPJ-EQYO7Hh2xR7yM-Qmf9s0B2ShoF8s4h9SJeC9lcrO-HGFlnZd5T47Ny84fUHAESL3HpYxXGvx4GU9APeALu_ex0jCVFfm8E8r1Zh4e83-vhlBDrjxuxJ2_K-7bMDwtQTmnkS_NlpC3txDOhDlVW80
    See: https://plantuml.com/ docs for reference
-->

![task-management](task-management-api.png)

#### Access Management Process

All requests to Task Management will check the requester has the appropriate permissions to access the Task resource they are interacting with.
If the required permissions are not present then the request will not be fulfilled.

<!--
    Sequence Diagram Source:
    http://www.plantuml.com/plantuml/uml/XPBDRjGm4CVFdQUmojaF05ANfhlggKWL8EuJPpPhnVQOyQGBGhmxJWmgsHQHGmxp-t_CIBujYg9p373o0vaZi_Ry3Q1CFcKKZAQSSE2pJwDHcMb3wEjCoP7v0LUT29_t75ZCWIX_chxVXPdgt2dB7Sj0qkY0ClKhUl17Ul29_aFHJQFmd8QcUDEzFUmFzt05LuyewftFcBHblEpVQ2wIpYUl13y1r6iWyndBP3vWmf4Y9JNMTCvHAMssZ01mLaQd_WcL32V8p-dcsWLVHHPplZPOZ0jRh3NVnfRVT7xLQTpgC5hXG1PByMDQfCKMaYVlQDNZXTvXh2UXxNEqEQ0UMM9Re2h11RlJQDwPJBAGvShEgUS4eD7kS64ZwSTQsJqtWf3EaeninytZ_fYMi2ye7lj01KpzVjjq0nPJM-A4PSyYvFIH9FeQpAcy1y2WhxERc_RegjlkZCFNB_ch6TV9dcCEfBHMruL3jLqI2eN-LNh42b-QxrbwFmoKgZiDS5j_Smo_0000
    See: https://plantuml.com/ docs for reference
-->

![task-management](access-management-process.png)

## System-user task search

`GET /task/searchByCaseId?case_id={caseId}` returns `{"tasks": [...]}` for the case and
jurisdiction mapped to the authenticated system user. Both `Authorization` (IDAM)
and `ServiceAuthorization` (S2S) headers are required. This endpoint uses the
configured system-user mapping rather than ExUI role assignments. It returns all
matching task states, with an empty list when none match.

Configure the mapping under `search.jurisdictionUsers`. Probate uses
`PROBATE_SEARCH_EMAIL`, supplied by the `probate-search-email` secret in the
WA Key Vault. The secret must contain the dedicated Probate system user's email
address. It is mapped in the base, preview and AAT Helm values. Provision that
secret before deploying the Helm change. An empty configuration grants no search
access. Email addresses are matched exactly against the
IDAM user-info `sub` field (mapped to `UserInfo.email`).

Probate calls this endpoint using its `probate_backend` S2S identity. This service
is included in the application's default S2S allowlist. Environments that override
`WA_S2S_AUTHORIZED_SERVICES` must also include `probate_backend` in their list.

The controller checks IDAM user info on each request using the uncached
`IdamService.getUserInfoForAuthorization` method. Standard IDAM 4xx responses,
except 429 (rate limiting), or unavailable user details return 401 with
`IDAM user not available`. A valid user with no configured jurisdiction receives 403 with
`User does not belong to any jurisdiction`. IDAM dependency failures retain the
existing downstream error handling. JWT and S2S validation remain unchanged.

The happy-path functional test creates `wa-task-search-functional@fake.hmcts.net`
using the existing IDAM helper and verifies that the API returns its WA task for
the requested case. It cleans up the task and leaves user cleanup to IDAM.

The WA mapping uses
`${WA_SEARCH_EMAIL:wa-task-search-functional@fake.hmcts.net}` in `application.yaml`.
When `WA_SEARCH_EMAIL` is absent, the functional-test email is authorized for
jurisdiction `wa`. An explicitly supplied value overrides this default; an empty
value disables the WA mapping. The default applies in every environment,
including production, unless overridden. The preview and AAT Helm templates set
the same email directly and do not reference the `wa-search-email` secret.

The API deployment must use an image containing this configuration. Running the
nightly functional test does not update the shared AAT API deployment, and a
variable supplied to the Jenkins test runner does not configure that API.

For local runs, the API uses the default email unless `WA_SEARCH_EMAIL` is set.
Run the test with the usual functional-test credentials and `TEST_URL` pointing
to that API:

```shell
./gradlew functional --tests '*GetSystemTaskSearchControllerTest'
```

## Building and deploying the application

### Building the application

The project uses [Gradle](https://gradle.org) as a build tool. It already contains
`./gradlew` wrapper script, so there's no need to install gradle.

To build the project execute the following command:

```bash
  ./gradlew build
```

To perform appropriate checks with the build:

```bash
  ./gradlew check
```

### Running the application

#### Prerequisites:
- The Task Management minikube local environment will be required to run the application fully.
- If minikube is running follow the README in https://github.com/hmcts/wa-kube-environment
- If you are running minikube with Apple silicone with ARM Architecture e.g. m1-4 make sure to set the environment with the below command
   ```
   export environment=local-arm-arch
   ```
- Check if minikube IP is set as environment variable.
    ```
    echo $OPEN_ID_IDAM_URL
    ```
  You should see the ip and port as output, eg: http://192.168.64.14:30196.
  If you do not see, then from your wa-kube-environment map environment variables
    ```
    source .env
    ```

#### Logical Replication:
- Switch on logical replication running with the following environment variable:
     ```
     export SPRING_PROFILES_ACTIVE=replica;
     ```

#### Run:

- You can either run as Java Application from your IDE or use gradle:

    ```bash
      ./gradlew clean bootRun
    ```

- In order to test if the application is up, you can call its health endpoint:

    ```bash
      curl http://localhost:8087/health
    ```

  You should get a response similar to this:

    ```
      {"status":"UP","diskSpace":{"status":"UP","total":249644974080,"free":137188298752,"threshold":10485760}}
    ```

- To access any service endpoint, you must set headers Service Authorization, Authorization
    - To set Service Authorization header, from wa-kube-environment Goto wa-kube-environment/scripts/actions
      and execute command
       ```
        ./idam-service-token.sh wa_task_management_api
       ```
      The command will generate a long token prefixed with your name. Copy the token till the name and set in Service
      Authorization header
      Service Authorization: Bearer 'your token'
    - To set Authorization header, from the same path execute command
       ```
        ./idam-user-token.sh "${TEST_CASEOFFICER_USERNAME}" "${TEST_CASEOFFICER_PASSWORD}"
       ```
      The command should generate a long token, copy the whole token and set in Authorization header
      Authorization: Bearer 'your token'
      Note: if the command returns null, then make sure the environment variable is set and
      you have sourced the environment variables.


#### Run tests
- To run integration tests you must have Docker running on your machine.
- To run integration tests, you can run the command:
  ```bash
       ./gradlew integration
  ```

- To run all functional tests or single test you can run as Junit, make sure the env is set
    ```
        OPEN_ID_IDAM_URL=http://'minikubeIP:port'
        Using simulator: OPEN_ID_IDAM_URL=http://sidam-simulator
    ```
  - Your minikube environment should be running correctly.
  - WA CCD definition should be uploaded into your CCD environment: https://github.com/hmcts/wa-ccd-definitions
  - Make sure the BPMN and DMN are deployed onto Camunda locally which should have been completed with the minikube setup steps.
    - WA BPMN project is wa-standalone-task-bpmn: https://github.com/hmcts/wa-standalone-task-bpmn
    - WA DMN project is wa-task-configuration-template: https://github.com/hmcts/wa-task-configuration-template

- To run all tests including junit, integration and functional. You can run the command
   ```
       ./gradlew test integration functional
   ```
  or
  ```
  ./gradlew tests
  ```

### Preview functional-test environment

Each PR deploys its own Camunda alongside Task Management. The functional tests
and preview TM application both use that Camunda instance. Standalone-task tests
also create tasks directly through Camunda. Camunda sends immediate
task-initiation requests to the preview TM service, so initiation and subsequent
task reads use the same TM database.
Shared AAT Camunda would initiate tasks into AAT's TM database instead, causing
preview task reads to return 404.

The BPMN starts with an `idempotencyCheck` external task normally handled by
Workflow API's background worker. Functional-test setup fetches and completes
that step directly through Camunda for its own newly created case, setting
`isDuplicate` to `false`. Fixtures use fresh cases and, where supplied, fresh keys;
Workflow deduplication is outside the TM tests. The fetch is scoped to the case
ID with a unique worker ID, so parallel tests do not consume each other's tasks.
If a shared AAT worker has already claimed or completed the step, setup continues
with normal user-task polling. The BPMN definition and TM initiation remain
unchanged, and no Workflow deployment is required.

The preview uses the existing ephemeral PostgreSQL instance with separate
`cft_task_db`, `cft_task_db_replica` and `camunda` databases.
Its dummy preview-only password is defined once as `PREVIEW_POSTGRES_PASSWORD`
in the Jenkinsfile's `onPR()` block. The preview values reuse
`${PREVIEW_POSTGRES_PASSWORD}` for PostgreSQL, TM, replication and Camunda.
This is separate from the shared AAT `POSTGRES_PASSWORD` secret. Changing the
preview password requires a new database-layout annotation value so an existing
preview's ephemeral PostgreSQL data is reinitialized with the new credential.
The database-layout pod annotation recreates existing ephemeral PostgreSQL pods
when this layout is introduced, so the new initialization scripts take effect.
The Camunda chart dependency is disabled in the base values and enabled only in
`values.preview.template.yaml`. AAT and nightly Camunda test targets retain their
existing configuration.

`Jenkinsfile_CNP` sets the preview Camunda test target to
`https://camunda-wa-task-management-api-pr-<PR>.preview.platform.hmcts.net/engine-rest`.

After chart installation, Jenkins runs
`bash bin/deploy-preview-camunda-definitions.sh` before functional tests. This
script downloads BPMN definitions from `wa-standalone-task-bpmn` and DMN
definitions from `wa-task-configuration-template`, using the `master` branches
configured at the top of the Jenkinsfile. DMNs use tenant `wa`, and BPMNs are
deployed without a tenant, following the existing definition-deployment convention.
The script requires Bash, Git, curl and Python 3. It obtains a TM S2S token,
waits for Camunda readiness, fails on unsuccessful uploads and removes its
temporary files. Preview Camunda's inbound API authentication filter is disabled
with `CAMUNDA_API_AUTH_ENABLED: false`; TM authentication remains enabled for
Camunda's initiation requests.

Jenkins needs `microservicekey-camunda-bpm` from the S2S vault, in addition to the
existing TM secrets. The definition uploader uses `S2S_SECRET_TASK_MANAGEMENT_API`, which is
already loaded for TM. Preview Camunda uses the published Camunda image from its
chart; that image must include immediate initiation.

If preview tasks are missing, check that the definition-deployment hook passed
and that the test runner and TM both use preview Camunda. Then inspect
Camunda's initiation logs and its `TASK_MANAGEMENT_API_URL`, which must name the
preview TM service. All functional tests remain enabled; preview does not use
manual initiation as a fallback.

### Running contract or pact tests:

You can run contract or pact tests as follows:

```
./gradlew contract
```

You can then publish your pact tests locally by first running the pact docker-compose:

```
docker-compose -f docker-pactbroker-compose.yml up

```

and then using it to publish your tests:

```
./gradlew pactPublish
```

To run and publish the consumer Pact tests locally in one step, use the combined
task with `clean`. Cleaning removes stale files so `build/pacts` contains only
pacts generated by the current run:

```
./gradlew clean runAndPublishConsumerPactTests
```

Note:

- The broker URL defaults to `http://localhost:9292`, and the consumer tag
  defaults to `Dev` through `PACT_BRANCH_NAME`.
- Publication guards allow local publishing only to `localhost` on port 9292.
  Publishing to the primary Pact Broker can only be done via the CI pipeline.
  This helps prevent accidental local publication of incomplete contracts that
  could disrupt selection of the latest CI-published contracts.

## License

This project is licensed under the MIT License - see the [LICENSE](LICENSE) file for details
