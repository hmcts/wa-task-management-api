package uk.gov.hmcts.reform.wataskmanagementapi.provider;

import au.com.dius.pact.provider.junit5.PactVerificationContext;
import au.com.dius.pact.provider.junit5.PactVerificationInvocationContextProvider;
import au.com.dius.pact.provider.junitsupport.Provider;
import au.com.dius.pact.provider.junitsupport.State;
import au.com.dius.pact.provider.spring.junit5.MockMvcTestTarget;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import uk.gov.hmcts.reform.wataskmanagementapi.SpringBootContractProviderBaseTest;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.idam.IdamService;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.idam.entities.UserInfo;
import uk.gov.hmcts.reform.wataskmanagementapi.cft.enums.CFTTaskState;
import uk.gov.hmcts.reform.wataskmanagementapi.config.TaskSearchConfiguration;
import uk.gov.hmcts.reform.wataskmanagementapi.controllers.SystemTaskSearchController;
import uk.gov.hmcts.reform.wataskmanagementapi.entity.TaskResource;
import uk.gov.hmcts.reform.wataskmanagementapi.repository.TaskResourceRepository;
import uk.gov.hmcts.reform.wataskmanagementapi.services.CFTTaskMapper;
import uk.gov.hmcts.reform.wataskmanagementapi.services.SystemTaskSearchService;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.when;
import static uk.gov.hmcts.reform.wataskmanagementapi.SpringBootContractBaseTest.AUTH_TOKEN;

@Provider("wa_task_management_api_search_by_case_id")
public class TaskManagementGetTasksByCaseIdPactTest extends SpringBootContractProviderBaseTest {

    private static final String CASE_ID = "1793986596864362";
    private static final String JURISDICTION = "PROBATE";

    @Mock
    private IdamService idamService;
    @Mock
    private TaskResourceRepository taskRepository;

    @BeforeEach
    void setUp(PactVerificationContext context) {
        if (context != null) {
            String email = "probate-search@example.test";
            when(idamService.getUserInfoForAuthorization(AUTH_TOKEN))
                .thenReturn(UserInfo.builder().email(email).build());
            TaskSearchConfiguration configuration = new TaskSearchConfiguration();
            configuration.setJurisdictionUsers(Map.of(JURISDICTION, email));
            SystemTaskSearchService service = new SystemTaskSearchService(
                configuration, taskRepository, new CFTTaskMapper(objectMapper));
            MockMvcTestTarget target = new MockMvcTestTarget();
            target.setControllers(new SystemTaskSearchController(idamService, service));
            target.setMessageConverters(mappingJackson2HttpMessageConverter);
            context.setTarget(target);
        }
    }

    @TestTemplate
    @ExtendWith(PactVerificationInvocationContextProvider.class)
    void pactVerificationTestTemplate(PactVerificationContext context) {
        if (context != null) {
            context.verifyInteraction();
        }
    }

    @State("tasks exist for the requested case ID")
    public void tasksExistForCase() {
        TaskResource task = new TaskResource("70000000-0000-0000-0000-000000000001",
            "Resolve Stopped Case", "ResolveStoppedCase", CFTTaskState.UNASSIGNED, CASE_ID);
        task.setJurisdiction(JURISDICTION);
        task.setCreated(OffsetDateTime.parse("2026-11-11T09:00:00Z"));
        task.setDueDateTime(OffsetDateTime.parse("2026-11-12T16:00:00Z"));
        when(taskRepository.findByCaseIdAndJurisdictionIgnoreCase(CASE_ID, JURISDICTION))
            .thenReturn(List.of(task));
    }

    @State("no tasks exist for the requested case ID")
    public void noTasksExistForCase() {
        when(taskRepository.findByCaseIdAndJurisdictionIgnoreCase("1793986596864399", JURISDICTION))
            .thenReturn(List.of());
    }
}
