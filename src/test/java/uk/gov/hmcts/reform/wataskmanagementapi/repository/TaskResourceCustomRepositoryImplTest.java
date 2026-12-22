package uk.gov.hmcts.reform.wataskmanagementapi.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.Query;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Set;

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

@ExtendWith(MockitoExtension.class)
class TaskResourceCustomRepositoryImplTest {

    private static final String DEFAULT_SORT_COLUMNS = "major_priority, priority_date, minor_priority, task_id";
    private static final String DEFAULT_ORDER =
        "ORDER BY major_priority ASC, priority_date ASC, minor_priority ASC, task_id ASC ";

    @Mock
    EntityManager entityManager;

    @Mock
    Query query;

    Set<String> filterSignature = Set.of("*:IA:*:*:1:765324");
    Set<String> roleSignature = Set.of("IA:*:*:tribunal-caseofficer:*:r:U:*");


    TaskResourceCustomRepositoryImpl taskResourceCustomRepository;


    @BeforeEach
    void setUp() {
        taskResourceCustomRepository = new TaskResourceCustomRepositoryImpl();
        taskResourceCustomRepository.setEntityManager(entityManager);
        lenient().when(entityManager.createNativeQuery(anyString(), eq(RESULT_MAPPER))).thenReturn(query);
        lenient().when(entityManager.createNativeQuery(anyString(), eq(PAGE_RESULT_MAPPER))).thenReturn(query);
        lenient().when(entityManager.createNativeQuery(anyString())).thenReturn(query);
        lenient().when(query.getResultList()).thenReturn(List.of());
        lenient().when(query.getSingleResult()).thenReturn(BigInteger.ONE);
    }

    @Test
    void when_search_request_is_empty_then_build_search_query_with_signatures() {
        taskResourceCustomRepository.searchTasksIds(1, 25, filterSignature, roleSignature,
            null, SearchRequest.builder().build());

        String queryStr = "SELECT t.task_id FROM {h-schema}tasks t WHERE indexed "
                       + "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, "
                          + "t.work_type, t.region, t.location) && CAST(:filterSignature AS text[]) "
                       + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
                          + "t.security_classification) && CAST(:roleSignature AS text[]) "
                       + "AND state IN ('ASSIGNED', 'UNASSIGNED') "
                       + "ORDER BY major_priority ASC, priority_date ASC, minor_priority ASC, task_id ASC "
                       + "OFFSET :firstResult LIMIT :maxResults";
        verify(entityManager).createNativeQuery(queryStr, RESULT_MAPPER);
        InOrder inOrder = inOrder(query);
        inOrder.verify(query).setParameter("filterSignature", new String[]{"*:IA:*:*:1:765324"});
        inOrder.verify(query).setParameter("roleSignature", new String[]{"IA:*:*:tribunal-caseofficer:*:r:U:*"});
        inOrder.verify(query).setParameter("firstResult", 1);
        inOrder.verify(query).setParameter("maxResults", 25);
    }

    @Test
    void when_search_request_with_order_then_build_search_query_with_signatures() {
        taskResourceCustomRepository.searchTasksIds(1, 25, filterSignature, roleSignature,
            null, SearchRequest.builder()
                    .sortingParameters(List.of(new SortingParameter(SortField.CASE_ID, SortOrder.ASCENDANT),
                        new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT)))
                .build());

        String queryStr = "SELECT t.task_id FROM {h-schema}tasks t WHERE indexed "
                       + "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, "
                          + "t.work_type, t.region, t.location) && CAST(:filterSignature AS text[]) "
                       + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
                          + "t.security_classification) && CAST(:roleSignature AS text[]) "
                       + "AND state IN ('ASSIGNED', 'UNASSIGNED') "
                       + "ORDER BY case_id ASC, case_name ASC, "
                          + "major_priority ASC, priority_date ASC, minor_priority ASC, task_id ASC "
                       + "OFFSET :firstResult LIMIT :maxResults";
        verify(entityManager).createNativeQuery(queryStr, RESULT_MAPPER);
        InOrder inOrder = inOrder(query);
        inOrder.verify(query).setParameter("filterSignature", new String[]{"*:IA:*:*:1:765324"});
        inOrder.verify(query).setParameter("roleSignature", new String[]{"IA:*:*:tribunal-caseofficer:*:r:U:*"});
        inOrder.verify(query).setParameter("firstResult", 1);
        inOrder.verify(query).setParameter("maxResults", 25);
    }

    @Test
    void when_search_request_is_empty_then_build_count_query_with_signatures() {
        taskResourceCustomRepository.searchTasksCount(filterSignature, roleSignature,null,
            SearchRequest.builder().build());

        String queryStr = "SELECT count(*) FROM {h-schema}tasks t WHERE indexed "
                       + "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, "
                          + "t.work_type, t.region, t.location) && CAST(:filterSignature AS text[]) "
                       + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
                          + "t.security_classification) && CAST(:roleSignature AS text[]) "
                       + "AND state IN ('ASSIGNED', 'UNASSIGNED') ";
        verify(entityManager).createNativeQuery(queryStr);
        InOrder inOrder = inOrder(query);
        inOrder.verify(query).setParameter("filterSignature", new String[]{"*:IA:*:*:1:765324"});
        inOrder.verify(query).setParameter("roleSignature", new String[]{"IA:*:*:tribunal-caseofficer:*:r:U:*"});
    }

    @Test
    void when_search_request_for_available_task_then_build_search_query_with_signatures() {
        taskResourceCustomRepository.searchTasksIds(1, 25, filterSignature, roleSignature,
            null, SearchRequest.builder()
                .requestContext(RequestContext.AVAILABLE_TASKS)
                .users(List.of("user"))
                .build());

        String queryStr = "SELECT t.task_id FROM {h-schema}tasks t WHERE indexed "
                       + "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, "
                          + "t.work_type, t.region, t.location) && CAST(:filterSignature AS text[]) "
                       + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
                          + "t.security_classification) && CAST(:roleSignature AS text[]) "
                       + "AND assignee IS NULL "
                       + "AND state IN ('ASSIGNED', 'UNASSIGNED') "
                       + "ORDER BY major_priority ASC, priority_date ASC, minor_priority ASC, task_id ASC "
                       + "OFFSET :firstResult LIMIT :maxResults";
        verify(entityManager).createNativeQuery(queryStr, RESULT_MAPPER);
        InOrder inOrder = inOrder(query);
        inOrder.verify(query).setParameter("filterSignature", new String[]{"*:IA:*:*:1:765324"});
        inOrder.verify(query).setParameter("roleSignature", new String[]{"IA:*:*:tribunal-caseofficer:*:r:U:*"});
        inOrder.verify(query).setParameter("firstResult", 1);
        inOrder.verify(query).setParameter("maxResults", 25);
    }

    @Test
    void when_search_request_for_available_task_then_build_count_query_with_signatures() {
        taskResourceCustomRepository.searchTasksCount(filterSignature, roleSignature,null,
            SearchRequest.builder()
            .requestContext(RequestContext.AVAILABLE_TASKS)
            .users(List.of("user"))
            .build());

        String queryStr = "SELECT count(*) FROM {h-schema}tasks t WHERE indexed "
                       + "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, "
                          + "t.work_type, t.region, t.location) && CAST(:filterSignature AS text[]) "
                       + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
                          + "t.security_classification) && CAST(:roleSignature AS text[]) "
                       + "AND assignee IS NULL "
                       + "AND state IN ('ASSIGNED', 'UNASSIGNED') ";
        verify(entityManager).createNativeQuery(queryStr);
        InOrder inOrder = inOrder(query);
        inOrder.verify(query).setParameter("filterSignature", new String[]{"*:IA:*:*:1:765324"});
        inOrder.verify(query).setParameter("roleSignature", new String[]{"IA:*:*:tribunal-caseofficer:*:r:U:*"});
    }

    @Test
    void when_search_with_single_search_filter_then_build_search_query_with_signatures() {
        taskResourceCustomRepository.searchTasksIds(1, 25, filterSignature, roleSignature,
            null, SearchRequest.builder()
                .users(List.of("user"))
                    .cftTaskStates(List.of(CFTTaskState.COMPLETED))
                    .caseIds(List.of("caseId"))
                    .taskTypes(List.of("TaskType"))
                .build());

        String queryStr = "SELECT t.task_id FROM {h-schema}tasks t WHERE indexed "
                       + "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, "
                          + "t.work_type, t.region, t.location) && CAST(:filterSignature AS text[]) "
                       + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
                          + "t.security_classification) && CAST(:roleSignature AS text[]) "
                       + "AND assignee = :assignee "
                       + "AND state IN ('COMPLETED') "
                       + "AND case_id = :caseId "
                       + "AND task_type = :taskType "
                       + "ORDER BY major_priority ASC, priority_date ASC, minor_priority ASC, task_id ASC "
                       + "OFFSET :firstResult LIMIT :maxResults";
        verify(entityManager).createNativeQuery(queryStr, RESULT_MAPPER);
        InOrder inOrder = inOrder(query);
        inOrder.verify(query).setParameter("filterSignature", new String[]{"*:IA:*:*:1:765324"});
        inOrder.verify(query).setParameter("roleSignature", new String[]{"IA:*:*:tribunal-caseofficer:*:r:U:*"});
        inOrder.verify(query).setParameter("assignee", "user");
        inOrder.verify(query).setParameter("caseId", "caseId");
        inOrder.verify(query).setParameter("taskType", "TaskType");
        inOrder.verify(query).setParameter("firstResult", 1);
        inOrder.verify(query).setParameter("maxResults", 25);

    }

    @Test
    void when_search_with_single_search_filter_then_build_count_query_with_signatures() {
        taskResourceCustomRepository.searchTasksCount(filterSignature, roleSignature,null,
            SearchRequest.builder()
            .users(List.of("user"))
            .cftTaskStates(List.of(CFTTaskState.COMPLETED))
            .caseIds(List.of("caseId"))
            .taskTypes(List.of("TaskType"))
            .build());

        String queryStr = "SELECT count(*) FROM {h-schema}tasks t WHERE indexed "
                       + "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, "
                          + "t.work_type, t.region, t.location) && CAST(:filterSignature AS text[]) "
                       + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
                          + "t.security_classification) && CAST(:roleSignature AS text[]) "
                       + "AND assignee = :assignee "
                       + "AND state IN ('COMPLETED') "
                       + "AND case_id = :caseId "
                       + "AND task_type = :taskType ";
        verify(entityManager).createNativeQuery(queryStr);
        InOrder inOrder = inOrder(query);
        inOrder.verify(query).setParameter("filterSignature", new String[]{"*:IA:*:*:1:765324"});
        inOrder.verify(query).setParameter("roleSignature", new String[]{"IA:*:*:tribunal-caseofficer:*:r:U:*"});
        inOrder.verify(query).setParameter("assignee", "user");
        inOrder.verify(query).setParameter("caseId", "caseId");
        inOrder.verify(query).setParameter("taskType", "TaskType");
    }

    @Test
    void when_search_with_multiple_search_filter_then_build_search_query_with_signatures() {
        taskResourceCustomRepository.searchTasksIds(1, 25, filterSignature, roleSignature,
            null, SearchRequest.builder()
                .users(List.of("user", "user2"))
                .cftTaskStates(List.of(CFTTaskState.COMPLETED, CFTTaskState.CONFIGURED))
                .caseIds(List.of("caseId", "caseId2"))
                .taskTypes(List.of("TaskType", "TaskType2"))
                .build());

        String queryStr = "SELECT t.task_id FROM {h-schema}tasks t WHERE indexed "
                       + "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, "
                          + "t.work_type, t.region, t.location) && CAST(:filterSignature AS text[]) "
                       + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
                          + "t.security_classification) && CAST(:roleSignature AS text[]) "
                       + "AND assignee IN (:assignee) "
                       + "AND state IN ('COMPLETED', 'CONFIGURED') "
                       + "AND case_id IN (:caseId) "
                       + "AND task_type IN (:taskType) "
                       + "ORDER BY major_priority ASC, priority_date ASC, minor_priority ASC, task_id ASC "
                       + "OFFSET :firstResult LIMIT :maxResults";
        verify(entityManager).createNativeQuery(queryStr, RESULT_MAPPER);
        InOrder inOrder = inOrder(query);
        inOrder.verify(query).setParameter("filterSignature", new String[]{"*:IA:*:*:1:765324"});
        inOrder.verify(query).setParameter("roleSignature", new String[]{"IA:*:*:tribunal-caseofficer:*:r:U:*"});
        inOrder.verify(query).setParameter("assignee", List.of("user", "user2"));
        inOrder.verify(query).setParameter("caseId", List.of("caseId", "caseId2"));
        inOrder.verify(query).setParameter("taskType", List.of("TaskType", "TaskType2"));
        inOrder.verify(query).setParameter("firstResult", 1);
        inOrder.verify(query).setParameter("maxResults", 25);

    }

    @Test
    void when_search_with_multiple_search_filter_then_build_count_query_with_signatures() {
        taskResourceCustomRepository.searchTasksCount(filterSignature, roleSignature,null,
            SearchRequest.builder()
            .users(List.of("user", "user2"))
            .cftTaskStates(List.of(CFTTaskState.COMPLETED, CFTTaskState.CONFIGURED))
            .caseIds(List.of("caseId", "caseId2"))
            .taskTypes(List.of("TaskType", "TaskType2"))
            .build());

        String queryStr = "SELECT count(*) FROM {h-schema}tasks t WHERE indexed "
                       + "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, "
                          + "t.work_type, t.region, t.location) && CAST(:filterSignature AS text[]) "
                       + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
                          + "t.security_classification) && CAST(:roleSignature AS text[]) "
                       + "AND assignee IN (:assignee) "
                       + "AND state IN ('COMPLETED', 'CONFIGURED') "
                       + "AND case_id IN (:caseId) "
                       + "AND task_type IN (:taskType) ";
        verify(entityManager).createNativeQuery(queryStr);
        InOrder inOrder = inOrder(query);
        inOrder.verify(query).setParameter("filterSignature", new String[]{"*:IA:*:*:1:765324"});
        inOrder.verify(query).setParameter("roleSignature", new String[]{"IA:*:*:tribunal-caseofficer:*:r:U:*"});
        inOrder.verify(query).setParameter("assignee", List.of("user", "user2"));
        inOrder.verify(query).setParameter("caseId", List.of("caseId", "caseId2"));
        inOrder.verify(query).setParameter("taskType", List.of("TaskType", "TaskType2"));
    }

    @Test
    void when_search_with_multiple_search_filter_and_excluded_case_then_build_search_query_with_signatures() {
        taskResourceCustomRepository.searchTasksIds(1, 25, filterSignature, roleSignature,
            List.of("caseId"), SearchRequest.builder()
                .users(List.of("user", "user2"))
                .cftTaskStates(List.of(CFTTaskState.COMPLETED, CFTTaskState.CONFIGURED))
                .caseIds(List.of("caseId", "caseId2"))
                .taskTypes(List.of("TaskType", "TaskType2"))
                .build());

        String queryStr = "SELECT t.task_id FROM {h-schema}tasks t WHERE indexed "
                       + "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, "
                          + "t.work_type, t.region, t.location) && CAST(:filterSignature AS text[]) "
                       + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
                          + "t.security_classification) && CAST(:roleSignature AS text[]) "
                       + "AND assignee IN (:assignee) "
                       + "AND state IN ('COMPLETED', 'CONFIGURED') "
                       + "AND case_id IN (:caseId) "
                       + "AND case_id <> :excludedCaseId "
                       + "AND task_type IN (:taskType) "
                       + "ORDER BY major_priority ASC, priority_date ASC, minor_priority ASC, task_id ASC "
                       + "OFFSET :firstResult LIMIT :maxResults";
        verify(entityManager).createNativeQuery(queryStr, RESULT_MAPPER);
        InOrder inOrder = inOrder(query);
        inOrder.verify(query).setParameter("filterSignature", new String[]{"*:IA:*:*:1:765324"});
        inOrder.verify(query).setParameter("roleSignature", new String[]{"IA:*:*:tribunal-caseofficer:*:r:U:*"});
        inOrder.verify(query).setParameter("assignee", List.of("user", "user2"));
        inOrder.verify(query).setParameter("caseId", List.of("caseId", "caseId2"));
        inOrder.verify(query).setParameter("taskType", List.of("TaskType", "TaskType2"));
        inOrder.verify(query).setParameter("excludedCaseId", "caseId");
        inOrder.verify(query).setParameter("firstResult", 1);
        inOrder.verify(query).setParameter("maxResults", 25);

    }

    @Test
    void when_search_with_multiple_search_filter_and_excluded_case_then_build_count_query_with_signatures() {
        taskResourceCustomRepository.searchTasksCount(filterSignature, roleSignature,List.of("caseId"),
            SearchRequest.builder()
            .users(List.of("user", "user2"))
            .cftTaskStates(List.of(CFTTaskState.COMPLETED, CFTTaskState.CONFIGURED))
            .caseIds(List.of("caseId", "caseId2"))
            .taskTypes(List.of("TaskType", "TaskType2"))
            .build());

        String queryStr = "SELECT count(*) FROM {h-schema}tasks t WHERE indexed "
                       + "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, "
                          + "t.work_type, t.region, t.location) && CAST(:filterSignature AS text[]) "
                       + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
                          + "t.security_classification) && CAST(:roleSignature AS text[]) "
                       + "AND assignee IN (:assignee) "
                       + "AND state IN ('COMPLETED', 'CONFIGURED') "
                       + "AND case_id IN (:caseId) "
                       + "AND case_id <> :excludedCaseId "
                       + "AND task_type IN (:taskType) ";
        verify(entityManager).createNativeQuery(queryStr);
        InOrder inOrder = inOrder(query);
        inOrder.verify(query).setParameter("filterSignature", new String[]{"*:IA:*:*:1:765324"});
        inOrder.verify(query).setParameter("roleSignature", new String[]{"IA:*:*:tribunal-caseofficer:*:r:U:*"});
        inOrder.verify(query).setParameter("assignee", List.of("user", "user2"));
        inOrder.verify(query).setParameter("caseId", List.of("caseId", "caseId2"));
        inOrder.verify(query).setParameter("taskType", List.of("TaskType", "TaskType2"));
        inOrder.verify(query).setParameter("excludedCaseId", "caseId");
    }

    @Test
    void when_search_with_multiple_search_filter_and_multiple_excluded_case_then_build_search_query_with_signatures() {
        taskResourceCustomRepository.searchTasksIds(1, 25, filterSignature, roleSignature,
            List.of("caseId", "caseId2"), SearchRequest.builder()
                .users(List.of("user", "user2"))
                .cftTaskStates(List.of(CFTTaskState.COMPLETED, CFTTaskState.CONFIGURED))
                .caseIds(List.of("caseId", "caseId2"))
                .taskTypes(List.of("TaskType", "TaskType2"))
                .build());

        String queryStr = "SELECT t.task_id FROM {h-schema}tasks t WHERE indexed "
                       + "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, "
                          + "t.work_type, t.region, t.location) && CAST(:filterSignature AS text[]) "
                       + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, "
                          + "t.location, t.case_id, t.security_classification) && CAST(:roleSignature AS text[]) "
                       + "AND assignee IN (:assignee) "
                       + "AND state IN ('COMPLETED', 'CONFIGURED') "
                       + "AND case_id IN (:caseId) "
                       + "AND case_id NOT IN (:excludedCaseId) "
                       + "AND task_type IN (:taskType) "
                       + "ORDER BY major_priority ASC, priority_date ASC, minor_priority ASC, task_id ASC "
                       + "OFFSET :firstResult LIMIT :maxResults";
        verify(entityManager).createNativeQuery(queryStr, RESULT_MAPPER);
        InOrder inOrder = inOrder(query);
        inOrder.verify(query).setParameter("filterSignature", new String[]{"*:IA:*:*:1:765324"});
        inOrder.verify(query).setParameter("roleSignature", new String[]{"IA:*:*:tribunal-caseofficer:*:r:U:*"});
        inOrder.verify(query).setParameter("assignee", List.of("user", "user2"));
        inOrder.verify(query).setParameter("caseId", List.of("caseId", "caseId2"));
        inOrder.verify(query).setParameter("taskType", List.of("TaskType", "TaskType2"));
        inOrder.verify(query).setParameter("excludedCaseId", List.of("caseId", "caseId2"));
        inOrder.verify(query).setParameter("firstResult", 1);
        inOrder.verify(query).setParameter("maxResults", 25);

    }

    @Test
    void when_search_with_multiple_search_filter_and_multiple_excluded_case_then_build_count_query_with_signatures() {
        taskResourceCustomRepository.searchTasksCount(filterSignature, roleSignature, List.of("caseId", "caseId2"),
            SearchRequest.builder()
            .users(List.of("user", "user2"))
            .cftTaskStates(List.of(CFTTaskState.COMPLETED, CFTTaskState.CONFIGURED))
            .caseIds(List.of("caseId", "caseId2"))
            .taskTypes(List.of("TaskType", "TaskType2"))
            .build());

        String queryStr = "SELECT count(*) FROM {h-schema}tasks t WHERE indexed "
                       + "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, "
                          + "t.work_type, t.region, t.location) && CAST(:filterSignature AS text[]) "
                       + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, t.location, "
                          + "t.case_id, t.security_classification) && CAST(:roleSignature AS text[]) "
                       + "AND assignee IN (:assignee) "
                       + "AND state IN ('COMPLETED', 'CONFIGURED') "
                       + "AND case_id IN (:caseId) "
                       + "AND case_id NOT IN (:excludedCaseId) "
                       + "AND task_type IN (:taskType) ";
        verify(entityManager).createNativeQuery(queryStr);
        InOrder inOrder = inOrder(query);
        inOrder.verify(query).setParameter("filterSignature", new String[]{"*:IA:*:*:1:765324"});
        inOrder.verify(query).setParameter("roleSignature", new String[]{"IA:*:*:tribunal-caseofficer:*:r:U:*"});
        inOrder.verify(query).setParameter("assignee", List.of("user", "user2"));
        inOrder.verify(query).setParameter("caseId", List.of("caseId", "caseId2"));
        inOrder.verify(query).setParameter("taskType", List.of("TaskType", "TaskType2"));
        inOrder.verify(query).setParameter("excludedCaseId", List.of("caseId", "caseId2"));
    }

    @Test
    void when_search_request_is_empty_then_build_one_bucketed_statement_with_a_fenced_probe_per_bucket() {
        taskResourceCustomRepository.searchTasksUsingBucketedIndex(1, 25, filterSignature, roleSignature,
            null, SearchRequest.builder().build());

        String queryStr = "WITH bucket_pages AS ("
                       + "SELECT g.bucket, p.* FROM generate_series(0, 15) AS g(bucket) "
                       + "CROSS JOIN LATERAL ("
                       + "SELECT f.*, count(*) OVER () AS matched "
                       + "FROM (SELECT major_priority, priority_date, minor_priority, task_id "
                       + "FROM {h-schema}tasks t WHERE indexed AND state IN ('ASSIGNED', 'UNASSIGNED') "
                       + "AND {h-schema}filter_signatures_v2(t.task_id, t.state, t.jurisdiction, t.role_category, "
                          + "t.work_type, t.region, t.location) && CAST(:filterSignature AS text[]) "
                       + "AND {h-schema}role_signatures_v2(t.task_id, t.jurisdiction, t.region, t.location, "
                          + "t.case_id, t.security_classification) && CAST(:roleSignature AS text[]) "
                       + "AND state IN ('ASSIGNED', 'UNASSIGNED') "
                       + "AND (get_byte(decode(md5(t.task_id), 'hex'), 0) & 15) = g.bucket "
                       + "OFFSET 0) f "
                       + "ORDER BY major_priority ASC, priority_date ASC, minor_priority ASC, task_id ASC "
                       + "LIMIT CAST(:firstResult AS bigint) + :maxResults) p) "
                       + "SELECT b.task_id, (SELECT CAST(sum(c.matched) AS bigint) "
                       + "FROM (SELECT DISTINCT bucket, matched FROM bucket_pages) c) AS total_count "
                       + "FROM bucket_pages b "
                       + "ORDER BY major_priority ASC, priority_date ASC, minor_priority ASC, task_id ASC "
                       + "OFFSET :firstResult LIMIT :maxResults";
        verify(entityManager).createNativeQuery(queryStr, PAGE_RESULT_MAPPER);
        InOrder inOrder = inOrder(query);
        inOrder.verify(query).setParameter("filterSignature", new String[]{"*:IA:*:*:1:765324"});
        inOrder.verify(query).setParameter("roleSignature", new String[]{"IA:*:*:tribunal-caseofficer:*:r:U:*"});
        inOrder.verify(query).setParameter("firstResult", 1);
        inOrder.verify(query).setParameter("maxResults", 25);
    }

    @Test
    void should_answer_the_bucketed_page_and_its_total_with_one_statement() {
        taskResourceCustomRepository.searchTasksUsingBucketedIndex(0, 25, filterSignature, roleSignature,
            List.of(), SearchRequest.builder().build());

        verify(entityManager, times(1)).createNativeQuery(anyString(), eq(PAGE_RESULT_MAPPER));
        verify(entityManager, never()).createNativeQuery(anyString(), eq(RESULT_MAPPER));
        verify(entityManager, never()).createNativeQuery(anyString());
        verify(query, times(1)).getResultList();
        verify(query, never()).getSingleResult();
    }

    @Test
    void when_search_request_with_order_then_select_and_order_by_the_sort_columns_in_every_bucket_and_the_merge() {
        taskResourceCustomRepository.searchTasksUsingBucketedIndex(1, 25, filterSignature, roleSignature,
            null, SearchRequest.builder()
                .sortingParameters(List.of(new SortingParameter(SortField.CASE_ID, SortOrder.DESCENDANT),
                    new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT)))
                .build());

        String order = "ORDER BY case_id DESC, case_name ASC, "
                       + "major_priority ASC, priority_date ASC, minor_priority ASC, task_id ASC ";
        verify(entityManager).createNativeQuery(
            everyBucketQuery("case_id, case_name, " + DEFAULT_SORT_COLUMNS,
                "AND state IN ('ASSIGNED', 'UNASSIGNED') ", order),
            PAGE_RESULT_MAPPER);
    }

    @Test
    void when_search_request_for_available_tasks_then_probe_every_bucket_for_unassigned_tasks() {
        SearchRequest searchRequest = SearchRequest.builder()
            .requestContext(RequestContext.AVAILABLE_TASKS)
            .cftTaskStates(List.of(CFTTaskState.UNASSIGNED))
            .users(List.of("user"))
            .build();

        taskResourceCustomRepository.searchTasksUsingBucketedIndex(1, 25, filterSignature, roleSignature,
            null, searchRequest);

        // The users of an available tasks request do not narrow the search, so every bucket is probed.
        verify(entityManager).createNativeQuery(
            everyBucketQuery(DEFAULT_SORT_COLUMNS, "AND assignee IS NULL AND state IN ('UNASSIGNED') ",
                DEFAULT_ORDER),
            PAGE_RESULT_MAPPER);
        verify(query, never()).setParameter(eq("assignee"), any());
    }

    @Test
    void when_search_request_for_all_work_then_probe_every_bucket() {
        SearchRequest searchRequest = SearchRequest.builder()
            .requestContext(RequestContext.ALL_WORK)
            .cftTaskStates(List.of(CFTTaskState.ASSIGNED, CFTTaskState.UNASSIGNED))
            .taskTypes(List.of("TaskType"))
            .build();

        taskResourceCustomRepository.searchTasksUsingBucketedIndex(1, 25, filterSignature, roleSignature,
            List.of("excludedCaseId"), searchRequest);

        verify(entityManager).createNativeQuery(
            everyBucketQuery(DEFAULT_SORT_COLUMNS,
                "AND state IN ('ASSIGNED', 'UNASSIGNED') "
                + "AND case_id <> :excludedCaseId "
                + "AND task_type = :taskType ",
                DEFAULT_ORDER),
            PAGE_RESULT_MAPPER);
        verify(query).setParameter("excludedCaseId", "excludedCaseId");
        verify(query).setParameter("taskType", "TaskType");
    }

    @Test
    void when_all_work_search_names_an_assignee_then_probe_all_buckets_at_once() {
        SearchRequest searchRequest = SearchRequest.builder()
            .requestContext(RequestContext.ALL_WORK)
            .users(List.of("user"))
            .build();

        taskResourceCustomRepository.searchTasksUsingBucketedIndex(1, 25, filterSignature, roleSignature,
            null, searchRequest);

        verify(entityManager).createNativeQuery(
            allBucketsAtOnceQuery(DEFAULT_SORT_COLUMNS,
                "AND assignee = :assignee AND state IN ('ASSIGNED', 'UNASSIGNED') ", DEFAULT_ORDER),
            PAGE_RESULT_MAPPER);
        verify(query).setParameter("assignee", "user");
    }

    @Test
    void when_search_names_cases_then_probe_all_buckets_at_once_even_for_available_tasks() {
        SearchRequest searchRequest = SearchRequest.builder()
            .requestContext(RequestContext.AVAILABLE_TASKS)
            .caseIds(List.of("caseId", "caseId2"))
            .build();

        taskResourceCustomRepository.searchTasksUsingBucketedIndex(1, 25, filterSignature, roleSignature,
            null, searchRequest);

        verify(entityManager).createNativeQuery(
            allBucketsAtOnceQuery(DEFAULT_SORT_COLUMNS,
                "AND assignee IS NULL AND state IN ('ASSIGNED', 'UNASSIGNED') AND case_id IN (:caseId) ",
                DEFAULT_ORDER),
            PAGE_RESULT_MAPPER);
        verify(query).setParameter("caseId", List.of("caseId", "caseId2"));
    }

    @Test
    void when_search_with_search_filters_and_excluded_cases_then_build_bucketed_query_with_the_same_constraints() {
        SearchRequest searchRequest = SearchRequest.builder()
            .users(List.of("user", "user2"))
            .cftTaskStates(List.of(CFTTaskState.ASSIGNED))
            .caseIds(List.of("caseId"))
            .taskTypes(List.of("TaskType", "TaskType2"))
            .build();

        taskResourceCustomRepository.searchTasksUsingBucketedIndex(1, 25, filterSignature, roleSignature,
            List.of("excludedCaseId", "excludedCaseId2"), searchRequest);

        String constraints = "AND assignee IN (:assignee) "
                             + "AND state IN ('ASSIGNED') "
                             + "AND case_id = :caseId "
                             + "AND case_id NOT IN (:excludedCaseId) "
                             + "AND task_type IN (:taskType) ";
        verify(entityManager).createNativeQuery(
            allBucketsAtOnceQuery(DEFAULT_SORT_COLUMNS, constraints, DEFAULT_ORDER), PAGE_RESULT_MAPPER);
        verify(query).setParameter("assignee", List.of("user", "user2"));
        verify(query).setParameter("caseId", "caseId");
        verify(query).setParameter("taskType", List.of("TaskType", "TaskType2"));
        verify(query).setParameter("excludedCaseId", List.of("excludedCaseId", "excludedCaseId2"));
    }

    @Test
    void when_search_names_a_closed_state_then_keep_the_predicate_of_the_index_ahead_of_the_requested_states() {
        SearchRequest searchRequest = SearchRequest.builder()
            .cftTaskStates(List.of(CFTTaskState.ASSIGNED, CFTTaskState.COMPLETED))
            .build();

        taskResourceCustomRepository.searchTasksUsingBucketedIndex(1, 25, filterSignature, roleSignature,
            null, searchRequest);

        ArgumentCaptor<String> statement = ArgumentCaptor.forClass(String.class);
        verify(entityManager).createNativeQuery(statement.capture(), eq(PAGE_RESULT_MAPPER));
        assertThat(statement.getValue())
            .isEqualTo(everyBucketQuery(DEFAULT_SORT_COLUMNS, "AND state IN ('ASSIGNED', 'COMPLETED') ",
                DEFAULT_ORDER))
            .contains("FROM {h-schema}tasks t WHERE indexed AND state IN ('ASSIGNED', 'UNASSIGNED') AND ");
    }

    @Test
    void when_search_only_excludes_cases_then_still_probe_every_bucket() {
        taskResourceCustomRepository.searchTasksUsingBucketedIndex(1, 25, filterSignature, roleSignature,
            List.of("excludedCaseId", "excludedCaseId2"), SearchRequest.builder().build());

        verify(entityManager).createNativeQuery(
            everyBucketQuery(DEFAULT_SORT_COLUMNS,
                "AND state IN ('ASSIGNED', 'UNASSIGNED') AND case_id NOT IN (:excludedCaseId) ", DEFAULT_ORDER),
            PAGE_RESULT_MAPPER);
    }

    @Test
    void should_return_the_task_ids_in_order_and_the_total_every_row_of_the_bucketed_search_carries() {
        when(query.getResultList()).thenReturn(List.of(
            new Object[]{"task-1", 42L},
            new Object[]{"task-2", 42L}));

        TaskSearchPage page = taskResourceCustomRepository.searchTasksUsingBucketedIndex(
            0, 25, filterSignature, roleSignature, List.of(), SearchRequest.builder().build());

        assertThat(page).isEqualTo(new TaskSearchPage(List.of("task-1", "task-2"), 42L));
    }

    @Test
    void should_read_the_total_of_the_bucketed_search_whatever_numeric_type_the_driver_returns() {
        when(query.getResultList()).thenReturn(List.<Object[]>of(new Object[]{"task-1", new BigDecimal("7")}));

        TaskSearchPage page = taskResourceCustomRepository.searchTasksUsingBucketedIndex(
            0, 25, filterSignature, roleSignature, List.of(), SearchRequest.builder().build());

        assertThat(page).isEqualTo(new TaskSearchPage(List.of("task-1"), 7L));
    }

    @Test
    void should_return_an_empty_page_with_no_total_when_the_bucketed_search_returns_no_row() {
        when(query.getResultList()).thenReturn(List.of());

        TaskSearchPage page = taskResourceCustomRepository.searchTasksUsingBucketedIndex(
            50, 25, filterSignature, roleSignature, List.of(), SearchRequest.builder().build());

        assertThat(page).isEqualTo(new TaskSearchPage(List.of(), 0L));
    }

    @Test
    void should_propagate_the_failure_of_the_bucketed_search_query() {
        when(query.getResultList()).thenThrow(new PersistenceException("bucketed search failed"));
        SearchRequest searchRequest = SearchRequest.builder().build();

        assertThatThrownBy(() -> taskResourceCustomRepository.searchTasksUsingBucketedIndex(
            0, 25, filterSignature, roleSignature, List.of(), searchRequest))
            .isInstanceOf(PersistenceException.class)
            .hasMessage("bucketed search failed");
    }

    private static String everyBucketQuery(String sortColumns, String constraints, String order) {
        return bucketedSearchQuery("generate_series(0, 15) AS g(bucket) ", sortColumns,
            constraints + "AND (get_byte(decode(md5(t.task_id), 'hex'), 0) & 15) = g.bucket ", order);
    }

    private static String allBucketsAtOnceQuery(String sortColumns, String constraints, String order) {
        return bucketedSearchQuery("generate_series(0, 0) AS g(bucket) ", sortColumns, constraints, order);
    }

    private static String bucketedSearchQuery(String buckets, String sortColumns, String constraints, String order) {
        return "WITH bucket_pages AS (SELECT g.bucket, p.* FROM " + buckets
               + "CROSS JOIN LATERAL (SELECT f.*, count(*) OVER () AS matched "
               + "FROM (SELECT " + sortColumns + " "
               + "FROM {h-schema}tasks t WHERE indexed AND state IN ('ASSIGNED', 'UNASSIGNED') "
               + "AND {h-schema}filter_signatures_v2(t.task_id, t.state, t.jurisdiction, t.role_category, "
               + "t.work_type, t.region, t.location) && CAST(:filterSignature AS text[]) "
               + "AND {h-schema}role_signatures_v2(t.task_id, t.jurisdiction, t.region, t.location, "
               + "t.case_id, t.security_classification) && CAST(:roleSignature AS text[]) "
               + constraints
               + "OFFSET 0) f " + order + "LIMIT CAST(:firstResult AS bigint) + :maxResults) p) "
               + "SELECT b.task_id, (SELECT CAST(sum(c.matched) AS bigint) "
               + "FROM (SELECT DISTINCT bucket, matched FROM bucket_pages) c) AS total_count "
               + "FROM bucket_pages b " + order + "OFFSET :firstResult LIMIT :maxResults";
    }
}
