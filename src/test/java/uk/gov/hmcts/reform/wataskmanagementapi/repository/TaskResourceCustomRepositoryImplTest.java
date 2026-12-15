package uk.gov.hmcts.reform.wataskmanagementapi.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.Query;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import uk.gov.hmcts.reform.wataskmanagementapi.cft.enums.CFTTaskState;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.RequestContext;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SearchRequest;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SortField;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SortOrder;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SortingParameter;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.TaskSearchRoleCriteria;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static uk.gov.hmcts.reform.wataskmanagementapi.repository.TaskResourceCustomRepositoryImpl.PAGE_RESULT_MAPPER;
import static uk.gov.hmcts.reform.wataskmanagementapi.repository.TaskResourceCustomRepositoryImpl.RESULT_MAPPER;
import static uk.gov.hmcts.reform.wataskmanagementapi.repository.TaskResourceCustomRepositoryImpl.SEARCH_BUCKET_COUNT;
import static uk.gov.hmcts.reform.wataskmanagementapi.repository.TaskResourceCustomRepositoryImpl.SEARCH_BUCKET_EXPRESSION;

@ExtendWith(MockitoExtension.class)
class TaskResourceCustomRepositoryImplTest {

    private static final String OLD_SIGNATURE_CONSTRAINTS =
        "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, t.work_type, "
        + "t.region, t.location) && CAST(:filterSignature AS text[]) "
        + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
        + "t.security_classification) && CAST(:roleSignature AS text[]) ";
    private static final String BUCKETED_SIGNATURE_CONSTRAINTS =
        "AND {h-schema}filter_signatures_v2(t.task_id, t.state, t.jurisdiction, t.role_category, t.work_type, "
        + "t.region, t.location) && CAST(:filterSignature AS text[]) "
        + "AND {h-schema}role_signatures_v2(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
        + "t.security_classification) && CAST(:roleSignature AS text[]) ";
    private static final String BUCKET_CONDITION =
        "AND (get_byte(decode(md5(t.task_id), 'hex'), 0) & 15) = g.bucket";
    private static final String BUCKETED_INDEX_MIGRATION = "/db/migration/V1.0.46__add_search_index_bucketed.sql";

    private static final String CANDIDATE_PROJECTION =
        "t.task_id, t.jurisdiction, t.region, t.location, t.case_id, t.security_classification";
    private static final String DEFAULT_SORT_PROJECTION = "t.major_priority, t.priority_date, t.minor_priority";
    private static final String DEFAULT_ORDER =
        "major_priority ASC, priority_date ASC, minor_priority ASC, task_id ASC";

    @Mock
    private EntityManager entityManager;

    @Mock
    private Query query;

    private final Set<String> filterSignature = Set.of("*:IA:*:*:1:765324");
    private final Set<String> roleSignature = Set.of("IA:*:*:tribunal-caseofficer:*:r:U:*");
    private final List<TaskSearchRoleCriteria> roleCriteria = List.of(
        new TaskSearchRoleCriteria("IA", null, null, "tribunal-caseofficer", null, "r", "U", null)
    );

    private TaskResourceCustomRepositoryImpl taskResourceCustomRepository;

    @BeforeEach
    void setUp() {
        taskResourceCustomRepository = new TaskResourceCustomRepositoryImpl(false);
        taskResourceCustomRepository.setEntityManager(entityManager);
        lenient().when(entityManager.createNativeQuery(anyString(), eq(RESULT_MAPPER))).thenReturn(query);
        lenient().when(entityManager.createNativeQuery(anyString(), eq(PAGE_RESULT_MAPPER))).thenReturn(query);
        lenient().when(entityManager.createNativeQuery(anyString())).thenReturn(query);
        lenient().when(query.getResultList()).thenReturn(List.of());
        lenient().when(query.getSingleResult()).thenReturn(BigInteger.ONE);
    }

    @Test
    void should_build_legacy_search_index_page_query() {
        SearchRequest searchRequest = SearchRequest.builder().build();

        taskResourceCustomRepository.searchTasksIdsUsingSearchIndex(
            1, 25, filterSignature, roleSignature, List.of(), searchRequest);

        String queryString = "SELECT t.task_id FROM {h-schema}tasks t WHERE indexed "
                             + OLD_SIGNATURE_CONSTRAINTS
                             + "AND state IN ('ASSIGNED', 'UNASSIGNED') "
                             + "ORDER BY major_priority ASC, priority_date ASC, minor_priority ASC, task_id ASC "
                             + "OFFSET :firstResult LIMIT :maxResults";
        verify(entityManager).createNativeQuery(queryString, RESULT_MAPPER);
        verify(query).setParameter("filterSignature", filterSignature.toArray(new String[0]));
        verify(query).setParameter("roleSignature", roleSignature.toArray(new String[0]));
        verify(query).setParameter("firstResult", 1);
        verify(query).setParameter("maxResults", 25);
    }

    @Test
    void should_build_legacy_search_index_count_query() {
        SearchRequest searchRequest = SearchRequest.builder().build();

        Long count = taskResourceCustomRepository.searchTasksCountUsingSearchIndex(
            filterSignature, roleSignature, List.of(), searchRequest);

        String queryString = "SELECT count(*) FROM {h-schema}tasks t WHERE indexed "
                             + OLD_SIGNATURE_CONSTRAINTS
                             + "AND state IN ('ASSIGNED', 'UNASSIGNED') ";
        verify(entityManager).createNativeQuery(queryString);
        verify(query).setParameter("filterSignature", filterSignature.toArray(new String[0]));
        verify(query).setParameter("roleSignature", roleSignature.toArray(new String[0]));
        assertThat(count).isEqualTo(1L);
    }

    @Test
    void should_build_task_role_page_query_and_bind_pagination() {
        taskResourceCustomRepository.searchTasksIdsUsingTaskRoles(
            25, 10, roleCriteria, List.of("excluded-case"), SearchRequest.builder().build());

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(sql.capture(), eq(RESULT_MAPPER));
        assertThat(sql.getValue())
            .startsWith("SELECT t.task_id")
            .contains("FROM {h-schema}tasks t", "EXISTS (", "FROM {h-schema}task_roles tr")
            .contains("OFFSET 0", "t.case_id <> :excludedCaseId")
            .containsOnlyOnce("t.state IN ('ASSIGNED', 'UNASSIGNED')")
            .doesNotContain("count(*)", "ORDER BY t.task_id OFFSET 0")
            .endsWith("OFFSET :firstResult LIMIT :maxResults");
        verify(query).setParameter("scope_r_0_jurisdiction", "IA");
        verify(query).setParameter("scope_r_0_roleNames", List.of("tribunal-caseofficer"));
        verify(query).setParameter("excludedCaseId", "excluded-case");
        verify(query).setParameter("firstResult", 25);
        verify(query).setParameter("maxResults", 10);
    }

    @Test
    void should_apply_search_filters_and_index_ordered_sorting_to_task_role_page_query() {
        SearchRequest searchRequest = searchRequestWithFilters(
            new SortingParameter(SortField.CASE_ID, SortOrder.DESCENDANT));

        taskResourceCustomRepository.searchTasksIdsUsingTaskRoles(
            0, 25, roleCriteria, List.of("excluded-1", "excluded-2"), searchRequest);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(sql.capture(), eq(RESULT_MAPPER));
        assertThat(sql.getValue())
            .startsWith("SELECT t.task_id \nFROM {h-schema}tasks t")
            .contains("ORDER BY case_id DESC")
            .doesNotContain("ORDER BY t.task_id OFFSET 0");
        assertSearchFiltersApplied(sql.getValue());
        verifySearchFilterParameters();
    }

    @Test
    void should_apply_search_filters_and_non_index_sorting_to_task_role_page_query() {
        SearchRequest searchRequest = searchRequestWithFilters(
            new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.DESCENDANT));

        taskResourceCustomRepository.searchTasksIdsUsingTaskRoles(
            0, 25, roleCriteria, List.of("excluded-1", "excluded-2"), searchRequest);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(sql.capture(), eq(RESULT_MAPPER));
        assertThat(sql.getValue())
            .startsWith("SELECT t.task_id \nFROM (SELECT t.task_id, ")
            .contains("t.case_name", "ORDER BY t.task_id OFFSET 0) t", "ORDER BY case_name DESC");
        assertSearchFiltersApplied(sql.getValue());
        verifySearchFilterParameters();
    }

    @ParameterizedTest(name = "{0} keeps the flat page query")
    @MethodSource("indexOrderedSorts")
    void should_keep_flat_page_query_when_the_order_is_index_provided(String description,
                                                                      List<SortingParameter> sortingParameters,
                                                                      String userOrder) {
        SearchRequest searchRequest = SearchRequest.builder().sortingParameters(sortingParameters).build();

        taskResourceCustomRepository.searchTasksIdsUsingTaskRoles(0, 25, roleCriteria, List.of(), searchRequest);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(sql.capture(), eq(RESULT_MAPPER));
        assertThat(sql.getValue())
            .startsWith("SELECT t.task_id \nFROM {h-schema}tasks t")
            .doesNotContain("OFFSET 0) t", "count(*)")
            .endsWith(pageOrder(userOrder));
    }

    @ParameterizedTest(name = "{0} uses the sorted candidate subquery")
    @MethodSource("everyCandidateSorts")
    void should_use_sorted_candidate_subquery_when_the_order_needs_every_candidate(
        String description, List<SortingParameter> sortingParameters, String sortProjection, String userOrder) {
        SearchRequest searchRequest = SearchRequest.builder().sortingParameters(sortingParameters).build();

        taskResourceCustomRepository.searchTasksIdsUsingTaskRoles(0, 25, roleCriteria, List.of(), searchRequest);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(sql.capture(), eq(RESULT_MAPPER));
        assertThat(sql.getValue())
            .startsWith("SELECT t.task_id \nFROM (SELECT " + candidateProjection(sortProjection))
            .contains("ORDER BY t.task_id OFFSET 0) t")
            .doesNotContain("count(*)")
            .endsWith(pageOrder(userOrder));
    }

    @Test
    void should_preserve_available_task_constraints_in_page_and_count_queries() {
        SearchRequest searchRequest = SearchRequest.builder()
            .requestContext(RequestContext.AVAILABLE_TASKS)
            .users(List.of("ignored-user"))
            .build();

        taskResourceCustomRepository.searchTasksIdsUsingTaskRoles(
            0, 25, roleCriteria, List.of(), searchRequest);
        taskResourceCustomRepository.searchTasksCountUsingTaskRoles(roleCriteria, List.of(), searchRequest);

        ArgumentCaptor<String> pageSql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> countSql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(pageSql.capture(), eq(RESULT_MAPPER));
        verify(entityManager).createNativeQuery(countSql.capture());
        assertThat(List.of(pageSql.getValue(), countSql.getValue())).allSatisfy(sql ->
            assertThat(sql)
                .contains("t.assignee IS NULL")
                .containsOnlyOnce("t.state IN ('ASSIGNED', 'UNASSIGNED')")
                .doesNotContain(":assignee"));
    }

    @Test
    void should_build_uncapped_task_role_count_query() {
        Long count = taskResourceCustomRepository.searchTasksCountUsingTaskRoles(
            roleCriteria, List.of("excluded-case"), SearchRequest.builder().build());

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(sql.capture());
        assertThat(sql.getValue())
            .startsWith("SELECT count(*)")
            .contains("ORDER BY t.task_id OFFSET 0) t", "EXISTS (", "t.case_id <> :excludedCaseId")
            .containsOnlyOnce("t.state IN ('ASSIGNED', 'UNASSIGNED')")
            .containsOnlyOnce("ORDER BY")
            .doesNotContain("LIMIT", ":firstResult", "major_priority", "task_search_permissions");
        verify(query).setParameter("scope_r_0_jurisdiction", "IA");
        verify(query).setParameter("scope_r_0_roleNames", List.of("tribunal-caseofficer"));
        verify(query).setParameter("excludedCaseId", "excluded-case");
        assertThat(count).isEqualTo(1L);
    }

    @Test
    void should_not_probe_the_search_active_flag_in_task_role_queries_by_default() {
        SearchRequest sortedByCaseName = SearchRequest.builder()
            .sortingParameters(List.of(new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT)))
            .build();

        taskResourceCustomRepository.searchTasksIdsUsingTaskRoles(
            0, 25, roleCriteria, List.of(), SearchRequest.builder().build());
        taskResourceCustomRepository.searchTasksCountUsingTaskRoles(
            roleCriteria, List.of(), SearchRequest.builder().build());
        taskResourceCustomRepository.searchTasksUsingTaskRoles(0, 25, roleCriteria, List.of(), sortedByCaseName);

        assertThat(capturedTaskRoleStatements()).hasSize(3)
            .allSatisfy(sql -> assertThat(sql).contains("AND tr.read").doesNotContain("search_active"));
    }

    @Test
    void should_probe_only_search_active_task_roles_in_page_count_and_combined_queries_when_enabled() {
        TaskResourceCustomRepositoryImpl searchActiveRepository = new TaskResourceCustomRepositoryImpl(true);
        searchActiveRepository.setEntityManager(entityManager);
        SearchRequest sortedByCaseName = SearchRequest.builder()
            .sortingParameters(List.of(new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT)))
            .build();

        searchActiveRepository.searchTasksIdsUsingTaskRoles(
            0, 25, roleCriteria, List.of(), SearchRequest.builder().build());
        searchActiveRepository.searchTasksCountUsingTaskRoles(
            roleCriteria, List.of(), SearchRequest.builder().build());
        searchActiveRepository.searchTasksUsingTaskRoles(0, 25, roleCriteria, List.of(), sortedByCaseName);

        assertThat(capturedTaskRoleStatements()).hasSize(3)
            .allSatisfy(sql -> assertThat(sql).containsOnlyOnce("AND tr.read AND tr.search_active"));
    }

    /**
     * The index-ordered page, the count and the combined page-with-total statements, in that order.
     */
    private List<String> capturedTaskRoleStatements() {
        ArgumentCaptor<String> page = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> count = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> combined = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(page.capture(), eq(RESULT_MAPPER));
        verify(entityManager).createNativeQuery(count.capture());
        verify(entityManager).createNativeQuery(combined.capture(), eq(PAGE_RESULT_MAPPER));
        return List.of(page.getValue(), count.getValue(), combined.getValue());
    }

    @Test
    void should_not_apply_user_sorting_to_task_role_count_query() {
        SearchRequest searchRequest = SearchRequest.builder()
            .sortingParameters(List.of(new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.DESCENDANT)))
            .build();

        taskResourceCustomRepository.searchTasksCountUsingTaskRoles(roleCriteria, List.of(), searchRequest);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(sql.capture());
        assertThat(sql.getValue())
            .startsWith("SELECT count(*)")
            .containsOnlyOnce("ORDER BY")
            .doesNotContain("case_name", "LIMIT");
    }

    @ParameterizedTest(name = "{0} runs one combined page and total query")
    @MethodSource("everyCandidateSorts")
    void should_answer_task_role_page_and_total_from_one_combined_query_when_the_order_needs_every_candidate(
        String description, List<SortingParameter> sortingParameters, String sortProjection, String userOrder) {
        SearchRequest searchRequest = SearchRequest.builder().sortingParameters(sortingParameters).build();

        taskResourceCustomRepository.searchTasksUsingTaskRoles(0, 25, roleCriteria, List.of(), searchRequest);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(sql.capture(), eq(PAGE_RESULT_MAPPER));
        assertThat(sql.getValue())
            .startsWith("SELECT t.task_id, count(*) OVER () AS total_records \nFROM (SELECT "
                        + candidateProjection(sortProjection))
            .contains("ORDER BY t.task_id OFFSET 0) t")
            .endsWith(pageOrder(userOrder));
        verify(entityManager, never()).createNativeQuery(anyString());
        verify(entityManager, never()).createNativeQuery(anyString(), eq(RESULT_MAPPER));
        verify(query, never()).getSingleResult();
    }

    @Test
    void should_map_combined_query_rows_to_task_ids_and_total() {
        when(query.getResultList()).thenReturn(List.of(new Object[] {"task-1", 7L}, new Object[] {"task-2", 7L}));

        TaskRoleSearchPage page = taskResourceCustomRepository.searchTasksUsingTaskRoles(
            10, 2, roleCriteria, List.of("excluded-case"), requestSortedByCaseName());

        assertThat(page).isEqualTo(new TaskRoleSearchPage(List.of("task-1", "task-2"), 7L));
    }

    @Test
    void should_bind_role_filter_and_pagination_parameters_for_combined_task_role_query() {
        SearchRequest searchRequest = SearchRequest.builder()
            .jurisdictions(List.of("IA"))
            .sortingParameters(List.of(new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT)))
            .build();

        taskResourceCustomRepository.searchTasksUsingTaskRoles(
            10, 2, roleCriteria, List.of("excluded-case"), searchRequest);

        verify(query).setParameter("scope_r_0_jurisdiction", "IA");
        verify(query).setParameter("scope_r_0_roleNames", List.of("tribunal-caseofficer"));
        verify(query).setParameter("jurisdiction", "IA");
        verify(query).setParameter("excludedCaseId", "excluded-case");
        verify(query).setParameter("firstResult", 10);
        verify(query).setParameter("maxResults", 2);
    }

    @Test
    void should_return_empty_page_when_combined_query_returns_no_rows() {
        TaskRoleSearchPage page = taskResourceCustomRepository.searchTasksUsingTaskRoles(
            500, 25, roleCriteria, List.of(), requestSortedByCaseName());

        assertThat(page).isEqualTo(TaskRoleSearchPage.EMPTY);
        assertThat(page.taskIds()).isEmpty();
        assertThat(page.totalRecords()).isZero();
    }

    @Test
    void should_propagate_failure_of_combined_query() {
        when(query.getResultList()).thenThrow(new PersistenceException("combined page failed"));

        assertThatThrownBy(() -> taskResourceCustomRepository.searchTasksUsingTaskRoles(
            0, 25, roleCriteria, List.of(), requestSortedByCaseName()))
            .isInstanceOf(PersistenceException.class)
            .hasMessage("combined page failed");
    }

    @ParameterizedTest(name = "{0} runs the page and then the count")
    @MethodSource("indexOrderedSorts")
    void should_run_page_then_count_when_the_order_is_index_provided(String description,
                                                                     List<SortingParameter> sortingParameters,
                                                                     String userOrder) {
        SearchRequest searchRequest = SearchRequest.builder().sortingParameters(sortingParameters).build();
        when(query.getResultList()).thenReturn(List.of("task-1", "task-2"));
        when(query.getSingleResult()).thenReturn(BigInteger.valueOf(42));

        TaskRoleSearchPage page = taskResourceCustomRepository.searchTasksUsingTaskRoles(
            0, 2, roleCriteria, List.of(), searchRequest);

        assertThat(page).isEqualTo(new TaskRoleSearchPage(List.of("task-1", "task-2"), 42L));
        ArgumentCaptor<String> pageSql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> countSql = ArgumentCaptor.forClass(String.class);
        InOrder inOrder = inOrder(entityManager);
        inOrder.verify(entityManager).createNativeQuery(pageSql.capture(), eq(RESULT_MAPPER));
        inOrder.verify(entityManager).createNativeQuery(countSql.capture());
        assertThat(pageSql.getValue())
            .startsWith("SELECT t.task_id \nFROM {h-schema}tasks t")
            .endsWith(pageOrder(userOrder));
        assertThat(countSql.getValue()).startsWith("SELECT count(*)");
        verify(entityManager, never()).createNativeQuery(anyString(), eq(PAGE_RESULT_MAPPER));
    }

    @Test
    void should_skip_count_when_index_ordered_task_role_page_is_empty() {
        TaskRoleSearchPage page = taskResourceCustomRepository.searchTasksUsingTaskRoles(
            500, 25, roleCriteria, List.of(), SearchRequest.builder().build());

        assertThat(page).isEqualTo(TaskRoleSearchPage.EMPTY);
        verify(entityManager).createNativeQuery(anyString(), eq(RESULT_MAPPER));
        verify(entityManager, never()).createNativeQuery(anyString());
        verify(entityManager, never()).createNativeQuery(anyString(), eq(PAGE_RESULT_MAPPER));
        verify(query, never()).getSingleResult();
    }

    @Test
    void should_propagate_failure_of_index_ordered_task_role_page_without_counting() {
        when(query.getResultList()).thenThrow(new PersistenceException("page failed"));

        assertThatThrownBy(() -> taskResourceCustomRepository.searchTasksUsingTaskRoles(
            0, 25, roleCriteria, List.of(), SearchRequest.builder().build()))
            .isInstanceOf(PersistenceException.class)
            .hasMessage("page failed");
        verify(entityManager, never()).createNativeQuery(anyString());
    }

    @Test
    void should_propagate_failure_of_index_ordered_task_role_count() {
        when(query.getResultList()).thenReturn(List.of("task-1"));
        when(query.getSingleResult()).thenThrow(new PersistenceException("count failed"));

        assertThatThrownBy(() -> taskResourceCustomRepository.searchTasksUsingTaskRoles(
            0, 25, roleCriteria, List.of(), SearchRequest.builder().build()))
            .isInstanceOf(PersistenceException.class)
            .hasMessage("count failed");
    }

    @ParameterizedTest(name = "requested states {0} produce {1}")
    @MethodSource("taskRoleStates")
    void should_normalize_active_states_once_for_task_role_page_and_count(List<CFTTaskState> states,
                                                                          String expectedConstraint) {
        SearchRequest searchRequest = SearchRequest.builder().cftTaskStates(states).build();

        taskResourceCustomRepository.searchTasksIdsUsingTaskRoles(0, 25, roleCriteria, List.of(), searchRequest);
        taskResourceCustomRepository.searchTasksCountUsingTaskRoles(roleCriteria, List.of(), searchRequest);

        ArgumentCaptor<String> pageSql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> countSql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(pageSql.capture(), eq(RESULT_MAPPER));
        verify(entityManager).createNativeQuery(countSql.capture());
        assertThat(List.of(pageSql.getValue(), countSql.getValue())).allSatisfy(sql -> {
            assertThat(sql).containsOnlyOnce(expectedConstraint).doesNotContain("COMPLETED", "CANCELLED");
            if ("AND FALSE".equals(expectedConstraint)) {
                assertThat(sql).doesNotContain("t.state");
            } else {
                assertThat(sql).containsOnlyOnce("t.state").doesNotContain("AND FALSE");
            }
        });
    }

    @ParameterizedTest(name = "requested states {0} produce {1} in the combined page query")
    @MethodSource("taskRoleStates")
    void should_normalize_active_states_once_for_combined_task_role_page(List<CFTTaskState> states,
                                                                         String expectedConstraint) {
        SearchRequest searchRequest = SearchRequest.builder()
            .cftTaskStates(states)
            .sortingParameters(List.of(new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT)))
            .build();

        taskResourceCustomRepository.searchTasksUsingTaskRoles(0, 25, roleCriteria, List.of(), searchRequest);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(sql.capture(), eq(PAGE_RESULT_MAPPER));
        assertThat(sql.getValue()).containsOnlyOnce(expectedConstraint).doesNotContain("COMPLETED", "CANCELLED");
        if ("AND FALSE".equals(expectedConstraint)) {
            assertThat(sql.getValue()).doesNotContain("t.state");
        } else {
            assertThat(sql.getValue()).containsOnlyOnce("t.state").doesNotContain("AND FALSE");
        }
    }

    @Test
    void should_preserve_requested_legacy_states_without_intersecting_active_states() {
        SearchRequest searchRequest = SearchRequest.builder()
            .cftTaskStates(List.of(CFTTaskState.COMPLETED, CFTTaskState.CANCELLED))
            .build();

        taskResourceCustomRepository.searchTasksIdsUsingSearchIndex(
            0, 25, filterSignature, roleSignature, List.of(), searchRequest);
        taskResourceCustomRepository.searchTasksCountUsingSearchIndex(
            filterSignature, roleSignature, List.of(), searchRequest);

        ArgumentCaptor<String> pageSql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> countSql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(pageSql.capture(), eq(RESULT_MAPPER));
        verify(entityManager).createNativeQuery(countSql.capture());
        assertThat(List.of(pageSql.getValue(), countSql.getValue())).allSatisfy(sql ->
            assertThat(sql)
                .containsOnlyOnce("AND state IN ('COMPLETED', 'CANCELLED')")
                .doesNotContain("AND FALSE", "state IN ('ASSIGNED', 'UNASSIGNED')"));
    }

    @Test
    void should_build_bucketed_search_index_page_query_with_a_fenced_branch_per_bucket() {
        taskResourceCustomRepository.searchTasksIdsUsingBucketedSearchIndex(
            25, 25, filterSignature, roleSignature, List.of(), SearchRequest.builder().build());

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(sql.capture(), eq(RESULT_MAPPER));
        assertThat(sql.getValue())
            .containsIgnoringWhitespaces(
                "SELECT b.task_id FROM generate_series(0, 15) AS g(bucket) CROSS JOIN LATERAL ("
                + "SELECT f.task_id, f.major_priority, f.priority_date, f.minor_priority "
                + "FROM (SELECT t.task_id, t.major_priority, t.priority_date, t.minor_priority "
                + "FROM {h-schema}tasks t WHERE t.indexed " + BUCKETED_SIGNATURE_CONSTRAINTS
                + "AND t.state IN ('ASSIGNED', 'UNASSIGNED') " + BUCKET_CONDITION + " OFFSET 0) f "
                + "ORDER BY " + DEFAULT_ORDER + " LIMIT :bucketLimit) b "
                + "ORDER BY " + DEFAULT_ORDER + " OFFSET :firstResult LIMIT :maxResults")
            .containsOnlyOnce("OFFSET 0")
            .doesNotContain("{h-schema}filter_signatures(", "{h-schema}role_signatures(");
        verify(query).setParameter("filterSignature", filterSignature.toArray(new String[0]));
        verify(query).setParameter("roleSignature", roleSignature.toArray(new String[0]));
        verify(query).setParameter("firstResult", 25);
        verify(query).setParameter("maxResults", 25);
        verify(query).setParameter("bucketLimit", 50);
    }

    @Test
    void should_build_bucketed_search_index_count_query_as_a_sum_over_buckets() {
        when(query.getSingleResult()).thenReturn(new BigDecimal("42"));

        Long count = taskResourceCustomRepository.searchTasksCountUsingBucketedSearchIndex(
            filterSignature, roleSignature, List.of(), SearchRequest.builder().build());

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(sql.capture());
        assertThat(sql.getValue())
            .containsIgnoringWhitespaces(
                "SELECT sum(b.matched) FROM generate_series(0, 15) AS g(bucket) CROSS JOIN LATERAL ("
                + "SELECT count(*) AS matched FROM {h-schema}tasks t WHERE t.indexed "
                + BUCKETED_SIGNATURE_CONSTRAINTS + "AND t.state IN ('ASSIGNED', 'UNASSIGNED') "
                + BUCKET_CONDITION + ") b")
            .doesNotContain("ORDER BY", "LIMIT", "OFFSET");
        verify(query).setParameter("filterSignature", filterSignature.toArray(new String[0]));
        verify(query).setParameter("roleSignature", roleSignature.toArray(new String[0]));
        verify(query, never()).setParameter(eq("bucketLimit"), any());
        assertThat(count).isEqualTo(42L);
    }

    @Test
    void should_project_user_sort_columns_into_every_level_of_the_bucketed_page_query() {
        SearchRequest searchRequest = SearchRequest.builder()
            .sortingParameters(List.of(
                new SortingParameter(SortField.DUE_DATE_CAMEL_CASE, SortOrder.DESCENDANT),
                new SortingParameter(SortField.TASK_ID, SortOrder.ASCENDANT)))
            .build();

        taskResourceCustomRepository.searchTasksIdsUsingBucketedSearchIndex(
            0, 25, filterSignature, roleSignature, List.of(), searchRequest);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(sql.capture(), eq(RESULT_MAPPER));
        String order = "ORDER BY due_date_time DESC, task_id ASC, " + DEFAULT_ORDER;
        assertThat(sql.getValue())
            .containsIgnoringWhitespaces(
                "SELECT f.task_id, f.due_date_time, f.major_priority, f.priority_date, f.minor_priority "
                + "FROM (SELECT t.task_id, t.due_date_time, t.major_priority, t.priority_date, t.minor_priority "
                + "FROM {h-schema}tasks t")
            .containsIgnoringWhitespaces(order + " LIMIT :bucketLimit) b")
            .containsIgnoringWhitespaces(order + " OFFSET :firstResult LIMIT :maxResults");
        verify(query).setParameter("bucketLimit", 25);
    }

    @Test
    void should_apply_search_filters_and_exclusions_to_bucketed_page_and_count_queries() {
        SearchRequest searchRequest = searchRequestWithFilters(
            new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT));
        List<String> excludeCaseIds = List.of("excluded-1", "excluded-2");

        taskResourceCustomRepository.searchTasksIdsUsingBucketedSearchIndex(
            0, 25, filterSignature, roleSignature, excludeCaseIds, searchRequest);
        taskResourceCustomRepository.searchTasksCountUsingBucketedSearchIndex(
            filterSignature, roleSignature, excludeCaseIds, searchRequest);

        ArgumentCaptor<String> pageSql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> countSql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(pageSql.capture(), eq(RESULT_MAPPER));
        verify(entityManager).createNativeQuery(countSql.capture());
        assertSearchFiltersApplied(pageSql.getValue());
        assertSearchFiltersApplied(countSql.getValue());
        assertThat(pageSql.getValue()).containsIgnoringWhitespaces(
            "SELECT f.task_id, f.case_name, f.major_priority, f.priority_date, f.minor_priority "
            + "FROM (SELECT t.task_id, t.case_name, t.major_priority, t.priority_date, t.minor_priority");
        verify(query, times(2)).setParameter("assignee", List.of("user-1", "user-2"));
        verify(query, times(2)).setParameter("excludedCaseId", List.of("excluded-1", "excluded-2"));
        verify(query, times(2)).setParameter("workType", "decision-making-work");
    }

    @Test
    void should_constrain_bucketed_queries_to_unassigned_tasks_for_available_tasks_requests() {
        SearchRequest searchRequest = SearchRequest.builder()
            .requestContext(RequestContext.AVAILABLE_TASKS)
            .cftTaskStates(List.of(CFTTaskState.UNASSIGNED))
            .users(List.of("ignored-user"))
            .build();

        taskResourceCustomRepository.searchTasksIdsUsingBucketedSearchIndex(
            0, 25, filterSignature, roleSignature, List.of(), searchRequest);
        taskResourceCustomRepository.searchTasksCountUsingBucketedSearchIndex(
            filterSignature, roleSignature, List.of(), searchRequest);

        ArgumentCaptor<String> pageSql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> countSql = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(pageSql.capture(), eq(RESULT_MAPPER));
        verify(entityManager).createNativeQuery(countSql.capture());
        assertThat(List.of(pageSql.getValue(), countSql.getValue())).allSatisfy(sql ->
            assertThat(sql)
                .contains("AND t.assignee IS NULL ")
                .containsOnlyOnce("AND t.state IN ('UNASSIGNED') ")
                .doesNotContain(":assignee"));
        verify(query, never()).setParameter(eq("assignee"), any());
    }

    @Test
    void should_propagate_failure_of_bucketed_page_query() {
        when(query.getResultList()).thenThrow(new PersistenceException("bucketed page failed"));

        assertThatThrownBy(() -> taskResourceCustomRepository.searchTasksIdsUsingBucketedSearchIndex(
            0, 25, filterSignature, roleSignature, List.of(), SearchRequest.builder().build()))
            .isInstanceOf(PersistenceException.class)
            .hasMessage("bucketed page failed");
    }

    @Test
    void should_propagate_failure_of_bucketed_count_query() {
        when(query.getSingleResult()).thenThrow(new PersistenceException("bucketed count failed"));

        assertThatThrownBy(() -> taskResourceCustomRepository.searchTasksCountUsingBucketedSearchIndex(
            filterSignature, roleSignature, List.of(), SearchRequest.builder().build()))
            .isInstanceOf(PersistenceException.class)
            .hasMessage("bucketed count failed");
    }

    @Test
    void should_use_the_bucket_expression_and_functions_of_the_search_index_bucketed_migration() throws IOException {
        String migration;
        try (InputStream script = getClass().getResourceAsStream(BUCKETED_INDEX_MIGRATION)) {
            migration = new String(script.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(SEARCH_BUCKET_COUNT).isEqualTo(16);
        assertThat(migration)
            .contains("CREATE INDEX CONCURRENTLY IF NOT EXISTS search_index_bucketed")
            .contains(SEARCH_BUCKET_EXPRESSION.replace("t.task_id", "task_id"))
            .contains("filter_signatures_v2(task_id, state, jurisdiction, role_category, work_type, region, location)")
            .contains("role_signatures_v2(task_id, jurisdiction, region, location, case_id, security_classification)")
            .contains("WHERE state IN ('ASSIGNED', 'UNASSIGNED') AND indexed");
    }

    private static SearchRequest searchRequestWithFilters(SortingParameter sortingParameter) {
        return SearchRequest.builder()
            .users(List.of("user-1", "user-2"))
            .caseIds(List.of("case-1", "case-2"))
            .taskTypes(List.of("task-type"))
            .jurisdictions(List.of("IA"))
            .locations(List.of("765324"))
            .regions(List.of("1"))
            .workTypes(List.of("decision-making-work"))
            .sortingParameters(List.of(sortingParameter))
            .build();
    }

    private static void assertSearchFiltersApplied(String sql) {
        assertThat(sql)
            .contains("t.assignee IN (:assignee)")
            .contains("t.case_id IN (:caseId)")
            .contains("t.case_id NOT IN (:excludedCaseId)")
            .contains("t.task_type = :taskType")
            .contains("t.jurisdiction = :jurisdiction")
            .contains("t.location = :location")
            .contains("t.region = :region")
            .contains("t.work_type = :workType");
    }

    private void verifySearchFilterParameters() {
        verify(query).setParameter("assignee", List.of("user-1", "user-2"));
        verify(query).setParameter("caseId", List.of("case-1", "case-2"));
        verify(query).setParameter("excludedCaseId", List.of("excluded-1", "excluded-2"));
        verify(query).setParameter("taskType", "task-type");
        verify(query).setParameter("jurisdiction", "IA");
        verify(query).setParameter("location", "765324");
        verify(query).setParameter("region", "1");
        verify(query).setParameter("workType", "decision-making-work");
    }

    private static SearchRequest requestSortedByCaseName() {
        return SearchRequest.builder()
            .sortingParameters(List.of(new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT)))
            .build();
    }

    private static String candidateProjection(String sortProjection) {
        return CANDIDATE_PROJECTION + ", " + sortProjection + DEFAULT_SORT_PROJECTION;
    }

    private static String pageOrder(String userOrder) {
        return "ORDER BY " + userOrder + DEFAULT_ORDER + " OFFSET :firstResult LIMIT :maxResults";
    }

    private static Stream<Arguments> indexOrderedSorts() {
        return Stream.of(
            Arguments.of("no sorting parameters", null, ""),
            Arguments.of("empty sorting parameters", List.of(), ""),
            Arguments.of("leading case_id", List.of(
                new SortingParameter(SortField.CASE_ID, SortOrder.DESCENDANT)), "case_id DESC, "),
            Arguments.of("leading snake_case case_id", List.of(
                new SortingParameter(SortField.CASE_ID_SNAKE_CASE, SortOrder.ASCENDANT)), "case_id ASC, "),
            Arguments.of("leading task_id", List.of(
                new SortingParameter(SortField.TASK_ID, SortOrder.ASCENDANT)), "task_id ASC, "),
            Arguments.of("leading case_id before case_name", List.of(
                new SortingParameter(SortField.CASE_ID, SortOrder.ASCENDANT),
                new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT)),
                "case_id ASC, case_name ASC, ")
        );
    }

    private static Stream<Arguments> everyCandidateSorts() {
        return Stream.of(
            Arguments.of("leading case_name", List.of(
                new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT)),
                "t.case_name, ", "case_name ASC, "),
            Arguments.of("leading location_name", List.of(
                new SortingParameter(SortField.LOCATION_NAME_CAMEL_CASE, SortOrder.DESCENDANT)),
                "t.location_name, ", "location_name DESC, "),
            Arguments.of("leading due_date", List.of(
                new SortingParameter(SortField.DUE_DATE_SNAKE_CASE, SortOrder.ASCENDANT)),
                "t.due_date_time, ", "due_date_time ASC, "),
            Arguments.of("case_name before case_id", List.of(
                new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT),
                new SortingParameter(SortField.CASE_ID, SortOrder.DESCENDANT)),
                "t.case_name, ", "case_name ASC, case_id DESC, ")
        );
    }

    private static Stream<Arguments> taskRoleStates() {
        return Stream.of(
            Arguments.of(null, "AND t.state IN ('ASSIGNED', 'UNASSIGNED')"),
            Arguments.of(List.of(), "AND t.state IN ('ASSIGNED', 'UNASSIGNED')"),
            Arguments.of(List.of(CFTTaskState.ASSIGNED), "AND t.state IN ('ASSIGNED')"),
            Arguments.of(List.of(CFTTaskState.UNASSIGNED), "AND t.state IN ('UNASSIGNED')"),
            Arguments.of(List.of(CFTTaskState.ASSIGNED, CFTTaskState.UNASSIGNED),
                "AND t.state IN ('ASSIGNED', 'UNASSIGNED')"),
            Arguments.of(List.of(CFTTaskState.UNASSIGNED, CFTTaskState.UNASSIGNED),
                "AND t.state IN ('UNASSIGNED')"),
            Arguments.of(List.of(CFTTaskState.COMPLETED, CFTTaskState.CANCELLED), "AND FALSE"),
            Arguments.of(List.of(CFTTaskState.ASSIGNED, CFTTaskState.COMPLETED), "AND t.state IN ('ASSIGNED')"),
            Arguments.of(List.of(CFTTaskState.COMPLETED, CFTTaskState.UNASSIGNED), "AND t.state IN ('UNASSIGNED')"),
            Arguments.of(List.of(CFTTaskState.ASSIGNED, CFTTaskState.COMPLETED, CFTTaskState.UNASSIGNED,
                CFTTaskState.ASSIGNED), "AND t.state IN ('ASSIGNED', 'UNASSIGNED')")
        );
    }
}
