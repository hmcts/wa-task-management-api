package uk.gov.hmcts.reform.wataskmanagementapi.services;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.RoleAssignment;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.RoleAttributeDefinition;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.enums.Classification;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.enums.GrantType;
import uk.gov.hmcts.reform.wataskmanagementapi.config.LaunchDarklyFeatureFlagProvider;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.RequestContext;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SearchRequest;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.TaskSearchRoleCriteria;
import uk.gov.hmcts.reform.wataskmanagementapi.repository.TaskResourceRepository;
import uk.gov.hmcts.reform.wataskmanagementapi.repository.TaskRoleSearchPage;
import uk.gov.hmcts.reform.wataskmanagementapi.services.utils.SearchResult;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static uk.gov.hmcts.reform.wataskmanagementapi.cft.enums.CFTTaskState.ASSIGNED;
import static uk.gov.hmcts.reform.wataskmanagementapi.config.features.FeatureFlag.WA_TASK_SEARCH_GIN_INDEX;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("unchecked")
class CFTTaskSearchServiceTest {

    private static final String SERVICE_USER_ID = "wa-task-management-api";
    private static final String SERVICE_EMAIL = "wa-task-management-api@hmcts.net";
    private static final String EXCLUDED_CASE_ID = "case-excluded";

    @Mock
    private TaskResourceRepository tasksRepository;
    @Mock
    private LaunchDarklyFeatureFlagProvider launchDarklyFeatureFlagProvider;

    private CFTTaskSearchService cftTaskSearchService;

    @BeforeEach
    void setUp() {
        cftTaskSearchService = new CFTTaskSearchService(tasksRepository, launchDarklyFeatureFlagProvider);
    }

    @Test
    void should_use_legacy_search_index_when_feature_flag_enabled() {
        SearchRequest searchRequest = SearchRequest.builder()
            .cftTaskStates(List.of(ASSIGNED))
            .jurisdictions(List.of("IA"))
            .regions(List.of("1"))
            .locations(List.of("765324"))
            .build();
        List<RoleAssignment> roleAssignments = List.of(
            roleAssignment(
                "hmcts-judiciary",
                Classification.PUBLIC,
                GrantType.STANDARD,
                Map.of(
                    RoleAttributeDefinition.JURISDICTION.value(), "IA",
                    RoleAttributeDefinition.REGION.value(), "1",
                    RoleAttributeDefinition.BASE_LOCATION.value(), "765324"
                ),
                List.of()
            ),
            roleAssignment(
                "excluded-role",
                Classification.PUBLIC,
                GrantType.EXCLUDED,
                Map.of(RoleAttributeDefinition.CASE_ID.value(), EXCLUDED_CASE_ID),
                List.of()
            )
        );

        when(launchDarklyFeatureFlagProvider.getBooleanValue(
            WA_TASK_SEARCH_GIN_INDEX,
            SERVICE_USER_ID,
            SERVICE_EMAIL
        )).thenReturn(true);
        when(tasksRepository.searchTasksIdsUsingSearchIndex(
            eq(1), eq(25), anySet(), anySet(), eq(List.of(EXCLUDED_CASE_ID)), eq(searchRequest)
        )).thenReturn(List.of("task-1"));
        when(tasksRepository.searchTasksCountUsingSearchIndex(
            anySet(), anySet(), eq(List.of(EXCLUDED_CASE_ID)), eq(searchRequest)
        )).thenReturn(1L);

        SearchResult result = cftTaskSearchService.searchForTaskIds(
            1, 25, searchRequest, roleAssignments
        );

        assertThat(result.taskIds()).containsExactly("task-1");
        assertThat(result.totalRecords()).isEqualTo(1);

        ArgumentCaptor<Set<String>> filterSignatureCaptor = ArgumentCaptor.forClass(Set.class);
        ArgumentCaptor<Set<String>> roleSignatureCaptor = ArgumentCaptor.forClass(Set.class);
        verify(tasksRepository).searchTasksIdsUsingSearchIndex(
            eq(1),
            eq(25),
            filterSignatureCaptor.capture(),
            roleSignatureCaptor.capture(),
            eq(List.of(EXCLUDED_CASE_ID)),
            eq(searchRequest)
        );
        assertThat(filterSignatureCaptor.getValue()).containsExactly("A:IA:*:*:1:765324");
        assertThat(roleSignatureCaptor.getValue()).containsExactly("IA:1:765324:hmcts-judiciary:*:r:U:*");
        verify(tasksRepository, never()).searchTasksUsingTaskRoles(
            eq(1), eq(25), anyCollection(), anyList(), eq(searchRequest)
        );
    }

    @Test
    void should_use_task_roles_search_when_feature_flag_disabled() {
        SearchRequest searchRequest = SearchRequest.builder()
            .requestContext(RequestContext.ALL_WORK)
            .build();
        List<RoleAssignment> roleAssignments = List.of(
            roleAssignment(
                "task-supervisor",
                Classification.RESTRICTED,
                GrantType.STANDARD,
                Map.of(),
                List.of("skill-1")
            ),
            roleAssignment(
                "excluded-role",
                Classification.PUBLIC,
                GrantType.EXCLUDED,
                Map.of(RoleAttributeDefinition.CASE_ID.value(), EXCLUDED_CASE_ID),
                List.of()
            )
        );

        when(launchDarklyFeatureFlagProvider.getBooleanValue(
            WA_TASK_SEARCH_GIN_INDEX,
            SERVICE_USER_ID,
            SERVICE_EMAIL
        )).thenReturn(false);
        when(tasksRepository.searchTasksUsingTaskRoles(
            eq(2), eq(50), anyCollection(), eq(List.of(EXCLUDED_CASE_ID)), eq(searchRequest)
        )).thenReturn(new TaskRoleSearchPage(List.of("task-2", "task-3"), 12L));

        SearchResult result = cftTaskSearchService.searchForTaskIds(
            2, 50, searchRequest, roleAssignments
        );

        assertThat(result).isEqualTo(new SearchResult(List.of("task-2", "task-3"), 12L));

        ArgumentCaptor<Collection<TaskSearchRoleCriteria>> roleCriteriaCaptor = ArgumentCaptor.forClass(
            Collection.class
        );
        verify(tasksRepository).searchTasksUsingTaskRoles(
            eq(2),
            eq(50),
            roleCriteriaCaptor.capture(),
            eq(List.of(EXCLUDED_CASE_ID)),
            eq(searchRequest)
        );
        assertThat(roleCriteriaCaptor.getValue())
            .containsExactly(new TaskSearchRoleCriteria(
                null,
                null,
                null,
                "task-supervisor",
                null,
                "m",
                "R",
                null
            ));
        verify(tasksRepository, never()).searchTasksIdsUsingSearchIndex(
            eq(2), eq(50), anySet(), anySet(), anyList(), eq(searchRequest)
        );
    }

    @Test
    void should_answer_task_roles_page_and_total_from_a_single_repository_call() {
        SearchRequest searchRequest = SearchRequest.builder().build();
        RoleAssignment roleAssignment = roleAssignment(
            "task-supervisor",
            Classification.PUBLIC,
            GrantType.STANDARD,
            Map.of(),
            List.of()
        );

        when(launchDarklyFeatureFlagProvider.getBooleanValue(
            WA_TASK_SEARCH_GIN_INDEX,
            SERVICE_USER_ID,
            SERVICE_EMAIL
        )).thenReturn(false);
        when(tasksRepository.searchTasksUsingTaskRoles(
            eq(0), eq(25), anyCollection(), eq(List.of()), eq(searchRequest)
        )).thenReturn(new TaskRoleSearchPage(List.of("task-1"), 1L));

        cftTaskSearchService.searchForTaskIds(0, 25, searchRequest, List.of(roleAssignment));

        verify(tasksRepository, never()).searchTasksIdsUsingTaskRoles(
            anyInt(), anyInt(), anyCollection(), anyList(), eq(searchRequest)
        );
        verify(tasksRepository, never()).searchTasksCountUsingTaskRoles(
            anyCollection(), anyList(), eq(searchRequest)
        );
    }

    @Test
    void should_build_available_task_role_criteria_with_authorizations_and_wildcard() {
        SearchRequest searchRequest = SearchRequest.builder()
            .requestContext(RequestContext.AVAILABLE_TASKS)
            .build();
        RoleAssignment roleAssignment = roleAssignment(
            "tribunal-caseworker",
            Classification.PRIVATE,
            GrantType.STANDARD,
            Map.of(RoleAttributeDefinition.JURISDICTION.value(), "IA"),
            List.of("skill-1", "skill-2", "skill-1")
        );

        when(launchDarklyFeatureFlagProvider.getBooleanValue(
            WA_TASK_SEARCH_GIN_INDEX,
            SERVICE_USER_ID,
            SERVICE_EMAIL
        )).thenReturn(false);
        when(tasksRepository.searchTasksUsingTaskRoles(
            eq(0), eq(25), anyCollection(), eq(List.of()), eq(searchRequest)))
            .thenReturn(TaskRoleSearchPage.EMPTY);

        cftTaskSearchService.searchForTaskIds(0, 25, searchRequest, List.of(roleAssignment));

        ArgumentCaptor<Collection<TaskSearchRoleCriteria>> roleCriteriaCaptor = ArgumentCaptor.forClass(
            Collection.class
        );
        verify(tasksRepository).searchTasksUsingTaskRoles(
            eq(0),
            eq(25),
            roleCriteriaCaptor.capture(),
            eq(List.of()),
            eq(searchRequest)
        );
        assertThat(roleCriteriaCaptor.getValue())
            .containsExactly(
                new TaskSearchRoleCriteria("IA", null, null, "tribunal-caseworker", null, "a", "P", null),
                new TaskSearchRoleCriteria("IA", null, null, "tribunal-caseworker", null, "a", "P", "skill-1"),
                new TaskSearchRoleCriteria("IA", null, null, "tribunal-caseworker", null, "a", "P", "skill-2")
            );
    }

    @Test
    void should_return_empty_result_when_task_roles_search_finds_nothing() {
        SearchRequest searchRequest = SearchRequest.builder().build();
        RoleAssignment roleAssignment = roleAssignment(
            "task-supervisor",
            Classification.PUBLIC,
            GrantType.STANDARD,
            Map.of(),
            List.of()
        );

        when(launchDarklyFeatureFlagProvider.getBooleanValue(
            WA_TASK_SEARCH_GIN_INDEX,
            SERVICE_USER_ID,
            SERVICE_EMAIL
        )).thenReturn(false);
        when(tasksRepository.searchTasksUsingTaskRoles(
            eq(0), eq(25), anyCollection(), eq(List.of()), eq(searchRequest)
        )).thenReturn(TaskRoleSearchPage.EMPTY);

        SearchResult result = cftTaskSearchService.searchForTaskIds(
            0, 25, searchRequest, List.of(roleAssignment)
        );

        assertThat(result.taskIds()).isEmpty();
        assertThat(result.totalRecords()).isZero();
    }

    @Test
    void should_propagate_task_roles_search_failure() {
        SearchRequest searchRequest = SearchRequest.builder().build();
        RoleAssignment roleAssignment = roleAssignment(
            "task-supervisor",
            Classification.PUBLIC,
            GrantType.STANDARD,
            Map.of(),
            List.of()
        );

        when(launchDarklyFeatureFlagProvider.getBooleanValue(
            WA_TASK_SEARCH_GIN_INDEX,
            SERVICE_USER_ID,
            SERVICE_EMAIL
        )).thenReturn(false);
        when(tasksRepository.searchTasksUsingTaskRoles(
            eq(0), eq(25), anyCollection(), eq(List.of()), eq(searchRequest)
        )).thenThrow(new IllegalStateException("task role search failed"));

        assertThatThrownBy(() -> cftTaskSearchService.searchForTaskIds(
            0, 25, searchRequest, List.of(roleAssignment)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("task role search failed");
    }

    @Test
    void should_not_count_legacy_search_when_no_task_ids_are_returned() {
        SearchRequest searchRequest = SearchRequest.builder().build();
        RoleAssignment roleAssignment = roleAssignment(
            "hmcts-judiciary",
            Classification.PUBLIC,
            GrantType.STANDARD,
            Map.of(),
            List.of()
        );

        when(launchDarklyFeatureFlagProvider.getBooleanValue(
            WA_TASK_SEARCH_GIN_INDEX,
            SERVICE_USER_ID,
            SERVICE_EMAIL
        )).thenReturn(true);
        when(tasksRepository.searchTasksIdsUsingSearchIndex(
            eq(0), eq(25), anySet(), anySet(), eq(List.of()), eq(searchRequest)))
            .thenReturn(List.of());

        SearchResult result = cftTaskSearchService.searchForTaskIds(
            0, 25, searchRequest, List.of(roleAssignment)
        );

        assertThat(result.taskIds()).isEmpty();
        assertThat(result.totalRecords()).isZero();
        verify(tasksRepository, never())
            .searchTasksCountUsingSearchIndex(anySet(), anySet(), anyList(), eq(searchRequest));
    }

    @Test
    void should_search_bucketed_search_index_with_the_legacy_signatures() {
        SearchRequest searchRequest = SearchRequest.builder()
            .cftTaskStates(List.of(ASSIGNED))
            .jurisdictions(List.of("IA"))
            .regions(List.of("1"))
            .locations(List.of("765324"))
            .build();
        RoleAssignment roleAssignment = roleAssignment(
            "hmcts-judiciary",
            Classification.PUBLIC,
            GrantType.STANDARD,
            Map.of(
                RoleAttributeDefinition.JURISDICTION.value(), "IA",
                RoleAttributeDefinition.REGION.value(), "1",
                RoleAttributeDefinition.BASE_LOCATION.value(), "765324"
            ),
            List.of()
        );
        Set<String> expectedFilterSignatures = Set.of("A:IA:*:*:1:765324");
        Set<String> expectedRoleSignatures = Set.of("IA:1:765324:hmcts-judiciary:*:r:U:*");

        when(tasksRepository.searchTasksIdsUsingBucketedSearchIndex(
            eq(1), eq(25), anySet(), anySet(), eq(List.of(EXCLUDED_CASE_ID)), eq(searchRequest)
        )).thenReturn(List.of("task-1", "task-2"));
        when(tasksRepository.searchTasksCountUsingBucketedSearchIndex(
            anySet(), anySet(), eq(List.of(EXCLUDED_CASE_ID)), eq(searchRequest)
        )).thenReturn(7L);

        SearchResult result = cftTaskSearchService.searchUsingBucketedSearchIndex(
            1, 25, searchRequest, List.of(roleAssignment), List.of(EXCLUDED_CASE_ID)
        );

        assertThat(result.taskIds()).containsExactly("task-1", "task-2");
        assertThat(result.totalRecords()).isEqualTo(7);
        verify(tasksRepository).searchTasksIdsUsingBucketedSearchIndex(
            1, 25, expectedFilterSignatures, expectedRoleSignatures, List.of(EXCLUDED_CASE_ID), searchRequest);
        verify(tasksRepository).searchTasksCountUsingBucketedSearchIndex(
            expectedFilterSignatures, expectedRoleSignatures, List.of(EXCLUDED_CASE_ID), searchRequest);
        verify(tasksRepository, never()).searchTasksIdsUsingSearchIndex(
            anyInt(), anyInt(), anySet(), anySet(), anyList(), eq(searchRequest));
        verify(tasksRepository, never()).searchTasksUsingTaskRoles(
            anyInt(), anyInt(), anyCollection(), anyList(), eq(searchRequest));
        verifyNoInteractions(launchDarklyFeatureFlagProvider);
    }

    @Test
    void should_not_count_bucketed_search_when_no_task_ids_are_returned() {
        SearchRequest searchRequest = SearchRequest.builder().build();
        RoleAssignment roleAssignment = roleAssignment(
            "hmcts-judiciary",
            Classification.PUBLIC,
            GrantType.STANDARD,
            Map.of(),
            List.of()
        );

        when(tasksRepository.searchTasksIdsUsingBucketedSearchIndex(
            eq(0), eq(25), anySet(), anySet(), eq(List.of()), eq(searchRequest)))
            .thenReturn(List.of());

        SearchResult result = cftTaskSearchService.searchUsingBucketedSearchIndex(
            0, 25, searchRequest, List.of(roleAssignment), List.of()
        );

        assertThat(result.taskIds()).isEmpty();
        assertThat(result.totalRecords()).isZero();
        verify(tasksRepository, never())
            .searchTasksCountUsingBucketedSearchIndex(anySet(), anySet(), anyList(), eq(searchRequest));
    }

    @Test
    void should_propagate_bucketed_search_failure_without_counting() {
        SearchRequest searchRequest = SearchRequest.builder().build();
        RoleAssignment roleAssignment = roleAssignment(
            "task-supervisor",
            Classification.PUBLIC,
            GrantType.STANDARD,
            Map.of(),
            List.of()
        );

        when(tasksRepository.searchTasksIdsUsingBucketedSearchIndex(
            eq(0), eq(25), anySet(), anySet(), eq(List.of()), eq(searchRequest)))
            .thenThrow(new IllegalStateException("bucketed search failed"));

        assertThatThrownBy(() -> cftTaskSearchService.searchUsingBucketedSearchIndex(
            0, 25, searchRequest, List.of(roleAssignment), List.of()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("bucketed search failed");
        verify(tasksRepository, never())
            .searchTasksCountUsingBucketedSearchIndex(anySet(), anySet(), anyList(), eq(searchRequest));
    }

    private RoleAssignment roleAssignment(String roleName,
                                          Classification classification,
                                          GrantType grantType,
                                          Map<String, String> attributes,
                                          List<String> authorisations) {
        return RoleAssignment.builder()
            .roleName(roleName)
            .classification(classification)
            .grantType(grantType)
            .attributes(attributes)
            .authorisations(authorisations)
            .build();
    }
}
