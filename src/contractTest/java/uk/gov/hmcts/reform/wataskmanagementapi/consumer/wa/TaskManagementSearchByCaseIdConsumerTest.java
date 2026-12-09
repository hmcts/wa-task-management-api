package uk.gov.hmcts.reform.wataskmanagementapi.consumer.wa;

import au.com.dius.pact.consumer.MockServer;
import au.com.dius.pact.consumer.dsl.DslPart;
import au.com.dius.pact.consumer.dsl.PactDslWithProvider;
import au.com.dius.pact.consumer.junit5.PactTestFor;
import au.com.dius.pact.core.model.PactSpecVersion;
import au.com.dius.pact.core.model.RequestResponsePact;
import au.com.dius.pact.core.model.annotations.Pact;
import io.restassured.response.ValidatableResponse;
import net.serenitybdd.rest.SerenityRest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ContextConfiguration;
import uk.gov.hmcts.reform.wataskmanagementapi.SpringBootContractBaseTest;
import uk.gov.hmcts.reform.wataskmanagementapi.provider.service.CamundaConsumerApplication;

import static au.com.dius.pact.consumer.dsl.LambdaDsl.newJsonBody;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;

@PactTestFor(providerName = "wa_task_management_api_search_by_case_id", pactVersion = PactSpecVersion.V3)
@ContextConfiguration(classes = CamundaConsumerApplication.class)
public class TaskManagementSearchByCaseIdConsumerTest extends SpringBootContractBaseTest {

    private static final String ENDPOINT = "/task/searchByCaseId";
    private static final String CASE_ID = "1793986596864362";
    private static final String EMPTY_CASE_ID = "1793986596864399";
    private static final String TASK_ID = "70000000-0000-0000-0000-000000000001";

    @Pact(provider = "wa_task_management_api_search_by_case_id", consumer = "wa_task_management_api")
    public RequestResponsePact tasksForCase(PactDslWithProvider builder) {
        DslPart response = newJsonBody(body -> body.minArrayLike("tasks", 1, 1, task -> task
            .stringType("id", TASK_ID)
            .stringType("type", "ResolveStoppedCase")
            .stringType("task_state", "unassigned")
            .stringValue("jurisdiction", "PROBATE")
            .stringValue("case_id", CASE_ID))).build();
        return searchInteraction(builder, "tasks exist for the requested case ID", CASE_ID, response);
    }

    @Pact(provider = "wa_task_management_api_search_by_case_id", consumer = "wa_task_management_api")
    public RequestResponsePact noTasksForCase(PactDslWithProvider builder) {
        DslPart response = newJsonBody(body -> body.array("tasks")).build();
        return searchInteraction(builder, "no tasks exist for the requested case ID", EMPTY_CASE_ID, response);
    }

    private RequestResponsePact searchInteraction(PactDslWithProvider builder, String state, String caseId,
                                                  DslPart response) {
        return builder.given(state)
            .uponReceiving("a system user searches for tasks for case " + caseId)
            .path(ENDPOINT)
            .query("case_id=" + caseId)
            .method(HttpMethod.GET.name())
            .matchHeader(AUTHORIZATION, AUTH_TOKEN)
            .matchHeader(SERVICE_AUTHORIZATION, SERVICE_AUTH_TOKEN)
            .willRespondWith()
            .status(HttpStatus.OK.value())
            .body(response)
            .toPact();
    }

    @Test
    @PactTestFor(pactMethod = "tasksForCase")
    void returnsMatchingTasks(MockServer mockServer) {
        searchByCaseId(mockServer, CASE_ID)
            .body("tasks[0].id", equalTo(TASK_ID))
            .body("tasks[0].case_id", equalTo(CASE_ID));
    }

    @Test
    @PactTestFor(pactMethod = "noTasksForCase")
    void returnsEmptyTasks(MockServer mockServer) {
        searchByCaseId(mockServer, EMPTY_CASE_ID).body("tasks", empty());
    }

    private ValidatableResponse searchByCaseId(MockServer mockServer, String caseId) {
        return SerenityRest.given()
            .header(AUTHORIZATION, AUTH_TOKEN)
            .header(SERVICE_AUTHORIZATION, SERVICE_AUTH_TOKEN)
            .queryParam("case_id", caseId)
            .get(mockServer.getUrl() + ENDPOINT)
            .then()
            .statusCode(HttpStatus.OK.value());
    }
}
