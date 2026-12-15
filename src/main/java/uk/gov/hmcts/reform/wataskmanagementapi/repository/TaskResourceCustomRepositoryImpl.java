package uk.gov.hmcts.reform.wataskmanagementapi.repository;

import jakarta.persistence.ColumnResult;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import jakarta.persistence.SqlResultSetMapping;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.util.CollectionUtils;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.enums.RoleCategory;
import uk.gov.hmcts.reform.wataskmanagementapi.cft.enums.CFTTaskState;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SearchRequest;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SortField;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SortingParameter;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.TaskSearchRoleCriteria;
import uk.gov.hmcts.reform.wataskmanagementapi.services.TaskSearchSortProvider;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static uk.gov.hmcts.reform.wataskmanagementapi.cft.enums.CFTTaskState.ASSIGNED;
import static uk.gov.hmcts.reform.wataskmanagementapi.cft.enums.CFTTaskState.UNASSIGNED;
import static uk.gov.hmcts.reform.wataskmanagementapi.cft.query.RoleAssignmentFilter.ONE;

@Slf4j
public class TaskResourceCustomRepositoryImpl implements TaskResourceCustomRepository {

    private static final String SELECT_CLAUSE = "SELECT t.task_id ";
    private static final String SELECT_PAGE_WITH_TOTAL_CLAUSE = "SELECT t.task_id, count(*) OVER () AS total_records ";

    private static final String DB_COL_ASSIGNEE = "assignee";

    private static final String DB_COL_JURISDICTION = "jurisdiction";

    private static final String DB_COL_REGION = "region";

    private static final String DB_COL_LOCATION = "location";
    private static final String COUNT_CLAUSE = "SELECT count(*) ";
    private static final String PAGINATION_CLAUSE = "OFFSET :firstResult LIMIT :maxResults";
    protected static final String RESULT_MAPPER = "TaskSearchResult";
    protected static final String PAGE_RESULT_MAPPER = "TaskSearchPageResult";
    private static final List<CFTTaskState> ACTIVE_TASK_STATES = List.of(ASSIGNED, UNASSIGNED);
    /**
     * Leading sort fields whose order an index already provides (the default order through
     * search_active_tasks_sort_idx / search_available_tasks_sort_idx, case_id through idx_tasks_case_id and
     * task_id through the primary key), so the page can walk that index and stop at its last row.
     */
    private static final Set<SortField> INDEX_ORDERED_LEADING_FIELDS =
        Set.of(SortField.CASE_ID, SortField.CASE_ID_SNAKE_CASE, SortField.TASK_ID);
    /**
     * Columns the permission predicate reads from a candidate task. All of them are covered by
     * search_active_tasks_count_idx and search_available_tasks_count_idx, so the count reads no task heap.
     */
    private static final List<String> CANDIDATE_COLUMNS = List.of(
        "task_id", "jurisdiction", "region", "location", "case_id", "security_classification");
    private static final List<String> DEFAULT_SORT_COLUMNS =
        List.of("major_priority", "priority_date", "minor_priority");
    /**
     * Page shape for an order an index provides: walk the tasks in that order, probe permissions as rows
     * arrive and stop at the last row of the page.
     */
    private static final String TASK_ROLE_QUERY = """
        %s
        FROM {h-schema}tasks t
        WHERE t.indexed
          AND %s
          %s
          AND (%s)
        """;
    /**
     * Shape for every pass that visits all candidate tasks (the count, and a page whose sort no index
     * provides). The candidates are collected first, in task_id order, so the correlated permission probes
     * walk the task_roles task-id lookup indexes in key order instead of at random, which on a cold cache
     * turns one random read per candidate into an ordered sweep. OFFSET 0 stops PostgreSQL from pushing the
     * permission predicate back into the subquery, which would undo the order.
     */
    private static final String SORTED_TASK_ROLE_QUERY = """
        %s
        FROM (SELECT %s
              FROM {h-schema}tasks t
              WHERE t.indexed
                AND %s
                %s
              ORDER BY t.task_id OFFSET 0) t
        WHERE %s
        """;

    @PersistenceContext
    private EntityManager entityManager;

    private final boolean searchActiveTaskRolesOnly;

    /**
     * Creates the repository fragment.
     *
     * @param searchActiveTaskRolesOnly when true the task-role search probes only {@code task_roles} rows
     *                                  flagged {@code search_active}, which needs that column, its backfill
     *                                  and the partial {@code ... AND search_active} lookup indexes
     */
    public TaskResourceCustomRepositoryImpl(
        @Value("${config.search.searchActiveTaskRolesOnly:false}") boolean searchActiveTaskRolesOnly) {
        this.searchActiveTaskRolesOnly = searchActiveTaskRolesOnly;
    }

    @SqlResultSetMapping(name = RESULT_MAPPER,
        columns = {
            @ColumnResult(name = "task_id", type = String.class)
        }
    )
    @SqlResultSetMapping(name = PAGE_RESULT_MAPPER,
        columns = {
            @ColumnResult(name = "task_id", type = String.class),
            @ColumnResult(name = "total_records", type = Long.class)
        }
    )
    @Entity
    class TaskSearchResult {
        @Id
        int id;
    }

    void setEntityManager(EntityManager em) {
        this.entityManager = em;
    }

    private static final String BASE_QUERY =
        "%sFROM {h-schema}tasks t "
        + "WHERE indexed "
        + "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, t.work_type, "
        + "t.region, t.location) && CAST(:filterSignature AS text[]) "
        + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
        + "t.security_classification) && CAST(:roleSignature AS text[]) "
        + "%s%s%s";

    /**
     * Number of task_id hash buckets in search_index_bucketed (V1.0.46). The bucket expression must repeat
     * the index expression exactly (mask = buckets - 1), or PostgreSQL applies it as a heap filter instead
     * of an index condition and the per-bucket bitmap bound is lost.
     */
    static final int SEARCH_BUCKET_COUNT = 16;
    static final String SEARCH_BUCKET_EXPRESSION =
        "(get_byte(decode(md5(t.task_id), 'hex'), 0) & " + (SEARCH_BUCKET_COUNT - 1) + ")";
    private static final String BUCKETED_SIGNATURE_CONSTRAINTS =
        "AND {h-schema}filter_signatures_v2(t.task_id, t.state, t.jurisdiction, t.role_category, t.work_type, "
        + "t.region, t.location) && CAST(:filterSignature AS text[]) "
        + "AND {h-schema}role_signatures_v2(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
        + "t.security_classification) && CAST(:roleSignature AS text[]) ";
    /**
     * Count over search_index_bucketed: one GIN probe per bucket, summed. A bucket's bitmap covers at most
     * 1/16 of the open tasks' heap pages, so it stays exact (no lossy per-tuple recheck) within work_mem.
     */
    private static final String BUCKETED_COUNT_QUERY = """
        SELECT sum(b.matched)
        FROM generate_series(0, %d) AS g(bucket)
        CROSS JOIN LATERAL (
            SELECT count(*) AS matched
            FROM {h-schema}tasks t
            WHERE t.indexed
              %s
              %s
              AND %s = g.bucket) b
        """;
    /**
     * Page over search_index_bucketed: every bucket returns its own top (offset + size) rows from a fenced
     * subquery (OFFSET 0 stops the planner from swapping the GIN bitmap for an ordered index walk with the
     * signature functions as a per-row filter), then the outer query merges the buckets and applies the
     * real offset. The order always ends in task_id, so the merge is deterministic.
     */
    private static final String BUCKETED_PAGE_QUERY = """
        SELECT b.task_id
        FROM generate_series(0, %d) AS g(bucket)
        CROSS JOIN LATERAL (
            SELECT %s
            FROM (SELECT %s
                  FROM {h-schema}tasks t
                  WHERE t.indexed
                    %s
                    %s
                    AND %s = g.bucket
                  OFFSET 0) f
            %s
            LIMIT :bucketLimit) b
        %s
        OFFSET :firstResult LIMIT :maxResults
        """;

    @Override
    @SuppressWarnings("unchecked")
    public TaskRoleSearchPage searchTasksUsingTaskRoles(int firstResult,
                                                        int maxResults,
                                                        Collection<TaskSearchRoleCriteria> roleCriteria,
                                                        List<String> excludeCaseIds,
                                                        SearchRequest searchRequest) {
        if (!visitsEveryCandidate(searchRequest)) {
            // The page stops early on a sort index; the count reads only the covering count index.
            List<String> taskIds = searchTasksIdsUsingTaskRoles(
                firstResult, maxResults, roleCriteria, excludeCaseIds, searchRequest);
            if (CollectionUtils.isEmpty(taskIds)) {
                return TaskRoleSearchPage.EMPTY;
            }
            return new TaskRoleSearchPage(
                taskIds, searchTasksCountUsingTaskRoles(roleCriteria, excludeCaseIds, searchRequest));
        }

        // The sort visits every candidate anyway, so the page and its exact total come from one pass.
        TaskRoleSearchPredicate rolePredicate = TaskRoleSearchPredicate.from(
            roleCriteria, searchActiveTaskRolesOnly);
        String queryString = sortedTaskRoleQuery(SELECT_PAGE_WITH_TOTAL_CLAUSE, pageCandidateColumns(searchRequest),
            rolePredicate, excludeCaseIds, searchRequest)
            + TaskSearchSortProvider.getSortOrderQuery(searchRequest) + PAGINATION_CLAUSE;

        Query query = entityManager.createNativeQuery(queryString, PAGE_RESULT_MAPPER);
        rolePredicate.setParameters(query);
        addSearchRequestParameters(query, excludeCaseIds, searchRequest);
        query.setParameter("firstResult", firstResult);
        query.setParameter("maxResults", maxResults);
        List<Object[]> rows = query.getResultList();
        if (CollectionUtils.isEmpty(rows)) {
            return TaskRoleSearchPage.EMPTY;
        }
        return new TaskRoleSearchPage(
            rows.stream().map(row -> (String) row[0]).toList(), ((Number) rows.get(0)[1]).longValue());
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<String> searchTasksIdsUsingTaskRoles(int firstResult,
                                                     int maxResults,
                                                     Collection<TaskSearchRoleCriteria> roleCriteria,
                                                     List<String> excludeCaseIds,
                                                     SearchRequest searchRequest) {
        TaskRoleSearchPredicate rolePredicate = TaskRoleSearchPredicate.from(
            roleCriteria, searchActiveTaskRolesOnly);
        String taskQuery = visitsEveryCandidate(searchRequest)
            ? sortedTaskRoleQuery(SELECT_CLAUSE, pageCandidateColumns(searchRequest), rolePredicate, excludeCaseIds,
                                  searchRequest)
            : taskRoleQuery(SELECT_CLAUSE, rolePredicate, excludeCaseIds, searchRequest);
        String queryString = taskQuery + TaskSearchSortProvider.getSortOrderQuery(searchRequest) + PAGINATION_CLAUSE;

        Query query = entityManager.createNativeQuery(queryString, RESULT_MAPPER);
        rolePredicate.setParameters(query);
        addSearchRequestParameters(query, excludeCaseIds, searchRequest);
        query.setParameter("firstResult", firstResult);
        query.setParameter("maxResults", maxResults);
        return query.getResultList();
    }

    @Override
    public Long searchTasksCountUsingTaskRoles(Collection<TaskSearchRoleCriteria> roleCriteria,
                                               List<String> excludeCaseIds,
                                               SearchRequest searchRequest) {
        TaskRoleSearchPredicate rolePredicate = TaskRoleSearchPredicate.from(
            roleCriteria, searchActiveTaskRolesOnly);
        String queryString = sortedTaskRoleQuery(COUNT_CLAUSE, CANDIDATE_COLUMNS, rolePredicate, excludeCaseIds,
                                                 searchRequest);

        Query query = entityManager.createNativeQuery(queryString);
        rolePredicate.setParameters(query);
        addSearchRequestParameters(query, excludeCaseIds, searchRequest);
        return ((Number) query.getSingleResult()).longValue();
    }

    private String taskRoleQuery(String selectClause,
                                 TaskRoleSearchPredicate rolePredicate,
                                 List<String> excludeCaseIds,
                                 SearchRequest searchRequest) {
        return TASK_ROLE_QUERY.formatted(
            selectClause,
            rolePredicate.taskClassificationSql(),
            extraConstraints(excludeCaseIds, searchRequest, "t.", taskRoleStateConstraint(searchRequest)),
            rolePredicate.sql());
    }

    /**
     * True when the requested order has no index support, so the page has to sort every matching task.
     */
    private static boolean visitsEveryCandidate(SearchRequest searchRequest) {
        List<SortingParameter> sortingParameters = searchRequest.getSortingParameters();
        return !CollectionUtils.isEmpty(sortingParameters)
            && !INDEX_ORDERED_LEADING_FIELDS.contains(sortingParameters.get(0).getSortBy());
    }

    private String sortedTaskRoleQuery(String selectClause,
                                       Collection<String> candidateColumns,
                                       TaskRoleSearchPredicate rolePredicate,
                                       List<String> excludeCaseIds,
                                       SearchRequest searchRequest) {
        return SORTED_TASK_ROLE_QUERY.formatted(
            selectClause,
            candidateColumns.stream().map(column -> "t." + column).collect(Collectors.joining(", ")),
            rolePredicate.taskClassificationSql(),
            extraConstraints(excludeCaseIds, searchRequest, "t.", taskRoleStateConstraint(searchRequest)),
            rolePredicate.sql());
    }

    private static Collection<String> pageCandidateColumns(SearchRequest searchRequest) {
        Set<String> columns = new LinkedHashSet<>(CANDIDATE_COLUMNS);
        List<SortingParameter> sortingParameters = searchRequest.getSortingParameters();
        if (!CollectionUtils.isEmpty(sortingParameters)) {
            sortingParameters.forEach(sort -> columns.add(sort.getSortBy().getDbColumnName()));
        }
        columns.addAll(DEFAULT_SORT_COLUMNS);
        return columns;
    }

    private String taskRoleStateConstraint(SearchRequest searchRequest) {
        List<CFTTaskState> requestedStates = searchRequest.getCftTaskStates();
        List<CFTTaskState> activeStates = CollectionUtils.isEmpty(requestedStates) ? ACTIVE_TASK_STATES
            : requestedStates.stream().filter(ACTIVE_TASK_STATES::contains).distinct().toList();
        // Keep one state predicate: overlapping active/requested filters can distort PostgreSQL's estimates.
        return activeStates.isEmpty() ? "AND FALSE " : stateConstraint(activeStates, "t.");
    }

    private String stateConstraint(List<CFTTaskState> requestedStates, String tableAlias) {
        List<CFTTaskState> states = CollectionUtils.isEmpty(requestedStates) ? ACTIVE_TASK_STATES : requestedStates;
        String values = states.stream().map(state -> "'" + state.getValue() + "'").collect(Collectors.joining(", "));
        return "AND " + tableAlias + "state IN (" + values + ") ";
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<String> searchTasksIdsUsingSearchIndex(int firstResult,
                                                       int maxResults,
                                                       Set<String> filterSignature,
                                                       Set<String> roleSignature,
                                                       List<String> excludeCaseIds,
                                                       SearchRequest searchRequest) {

        String queryString = String.format(BASE_QUERY,
                                           SELECT_CLAUSE,
                                           extraConstraints(excludeCaseIds, searchRequest),
                                           TaskSearchSortProvider.getSortOrderQuery(searchRequest),
                                           PAGINATION_CLAUSE
        );

        Query query = entityManager.createNativeQuery(queryString, RESULT_MAPPER);
        addParameters(query, firstResult, maxResults, filterSignature, roleSignature, excludeCaseIds, searchRequest);

        List<String> taskIds = query.getResultList();
        log.info("Number of tasks returned {}", CollectionUtils.isEmpty(taskIds) ? 0 : taskIds.size());

        return taskIds;
    }

    @Override
    public Long searchTasksCountUsingSearchIndex(Set<String> filterSignature,
                                                 Set<String> roleSignature,
                                                 List<String> excludeCaseIds,
                                                 SearchRequest searchRequest) {

        String queryString = String.format(BASE_QUERY,
                                           COUNT_CLAUSE,
                                           extraConstraints(excludeCaseIds, searchRequest),
                                           "", "");

        Query query = entityManager.createNativeQuery(queryString);
        addParameters(query, filterSignature, roleSignature, excludeCaseIds, searchRequest);

        Long taskCount = ((Number) query.getSingleResult()).longValue();
        log.info("Total number of tasks {}", taskCount);

        return taskCount;
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<String> searchTasksIdsUsingBucketedSearchIndex(int firstResult,
                                                               int maxResults,
                                                               Set<String> filterSignature,
                                                               Set<String> roleSignature,
                                                               List<String> excludeCaseIds,
                                                               SearchRequest searchRequest) {
        String sortOrder = TaskSearchSortProvider.getSortOrderQuery(searchRequest);
        Collection<String> pageColumns = bucketedPageColumns(searchRequest);
        String queryString = BUCKETED_PAGE_QUERY.formatted(
            SEARCH_BUCKET_COUNT - 1,
            prefixedColumns(pageColumns, "f."),
            prefixedColumns(pageColumns, "t."),
            BUCKETED_SIGNATURE_CONSTRAINTS,
            bucketedExtraConstraints(excludeCaseIds, searchRequest),
            SEARCH_BUCKET_EXPRESSION,
            sortOrder,
            sortOrder);

        Query query = entityManager.createNativeQuery(queryString, RESULT_MAPPER);
        addParameters(query, firstResult, maxResults, filterSignature, roleSignature, excludeCaseIds, searchRequest);
        query.setParameter("bucketLimit", firstResult + maxResults);

        List<String> taskIds = query.getResultList();
        log.info("Number of tasks returned by bucketed search_index {}",
                 CollectionUtils.isEmpty(taskIds) ? 0 : taskIds.size());
        return taskIds;
    }

    @Override
    public Long searchTasksCountUsingBucketedSearchIndex(Set<String> filterSignature,
                                                         Set<String> roleSignature,
                                                         List<String> excludeCaseIds,
                                                         SearchRequest searchRequest) {
        String queryString = BUCKETED_COUNT_QUERY.formatted(
            SEARCH_BUCKET_COUNT - 1,
            BUCKETED_SIGNATURE_CONSTRAINTS,
            bucketedExtraConstraints(excludeCaseIds, searchRequest),
            SEARCH_BUCKET_EXPRESSION);

        Query query = entityManager.createNativeQuery(queryString);
        addParameters(query, filterSignature, roleSignature, excludeCaseIds, searchRequest);

        Long taskCount = ((Number) query.getSingleResult()).longValue();
        log.info("Total number of tasks by bucketed search_index {}", taskCount);
        return taskCount;
    }

    private String bucketedExtraConstraints(List<String> excludeCaseIds, SearchRequest searchRequest) {
        return extraConstraints(excludeCaseIds, searchRequest, "t.",
                                stateConstraint(searchRequest.getCftTaskStates(), "t."));
    }

    /**
     * task_id plus every column the order needs, so each bucket's rows can be sorted and merged.
     */
    private static Collection<String> bucketedPageColumns(SearchRequest searchRequest) {
        Set<String> columns = new LinkedHashSet<>();
        columns.add("task_id");
        List<SortingParameter> sortingParameters = searchRequest.getSortingParameters();
        if (!CollectionUtils.isEmpty(sortingParameters)) {
            sortingParameters.forEach(sort -> columns.add(sort.getSortBy().getDbColumnName()));
        }
        columns.addAll(DEFAULT_SORT_COLUMNS);
        return columns;
    }

    private static String prefixedColumns(Collection<String> columns, String tableAlias) {
        return columns.stream().map(column -> tableAlias + column).collect(Collectors.joining(", "));
    }

    private String extraConstraints(List<String> excludeCaseIds, SearchRequest searchRequest) {
        return extraConstraints(excludeCaseIds, searchRequest, "",
                                stateConstraint(searchRequest.getCftTaskStates(), ""));
    }

    private String extraConstraints(List<String> excludeCaseIds,
                                    SearchRequest searchRequest,
                                    String tableAlias,
                                    String stateConstraint) {
        StringBuilder extraConstraints = new StringBuilder("");
        if (searchRequest.isAvailableTasksOnly()) {
            extraConstraints.append("AND ").append(tableAlias).append(DB_COL_ASSIGNEE).append(" IS NULL ");
        } else {
            extraConstraints.append(buildListConstraint(searchRequest.getUsers(),
                                                        tableAlias + DB_COL_ASSIGNEE, DB_COL_ASSIGNEE, true));
        }
        extraConstraints.append(stateConstraint);
        extraConstraints.append(buildListConstraint(searchRequest.getCaseIds(), tableAlias + "case_id", "caseId", true))
            .append(buildListConstraint(excludeCaseIds, tableAlias + "case_id", "excludedCaseId", false))
            .append(buildListConstraint(searchRequest.getTaskTypes(), tableAlias + "task_type", "taskType", true))
            .append(buildListConstraint(searchRequest.getJurisdictions(),
                                        tableAlias + DB_COL_JURISDICTION, DB_COL_JURISDICTION, true))
            .append(buildListConstraint(searchRequest.getLocations(),
                                        tableAlias + DB_COL_LOCATION, DB_COL_LOCATION, true))
            .append(buildListConstraint(searchRequest.getRegions(), tableAlias + DB_COL_REGION, DB_COL_REGION, true))
            .append(buildListConstraint(searchRequest.getWorkTypes(), tableAlias + "work_type", "workType", true))
            .append(buildListConstraint(searchRequest.getRoleCategories(),
                                        tableAlias + "role_category", "roleCategory", true));
        return extraConstraints.toString();
    }

    private String buildListConstraint(List<?> values, String column, String paramName, boolean include) {
        if (!CollectionUtils.isEmpty(values)) {
            if (values.size() == ONE) {
                return "AND " + column + (include ? " = " : " <> ") + ":" + paramName + " ";
            } else {
                return "AND " + column + (include ? " " : " NOT ") + "IN (:" + paramName + ") ";
            }
        }
        return "";
    }

    private void addParameters(Query query,
                               int firstResult,
                               int maxResults,
                               Set<String> filterSignature,
                               Set<String> roleSignature,
                               List<String> excludeCaseIds,
                               SearchRequest searchRequest) {

        addParameters(query, filterSignature, roleSignature, excludeCaseIds, searchRequest);
        query.setParameter("firstResult", firstResult);
        query.setParameter("maxResults", maxResults);
    }

    private void addParameters(Query query,
                               Set<String> filterSignature,
                               Set<String> roleSignature,
                               List<String> excludeCaseIds,
                               SearchRequest searchRequest) {

        query.setParameter("filterSignature", filterSignature.toArray(new String[0]));
        query.setParameter("roleSignature", roleSignature.toArray(new String[0]));
        addSearchRequestParameters(query, excludeCaseIds, searchRequest);
    }

    private void addSearchRequestParameters(Query query,
                                            List<String> excludeCaseIds,
                                            SearchRequest searchRequest) {

        List<String> users = searchRequest.getUsers();
        if (!searchRequest.isAvailableTasksOnly() && !CollectionUtils.isEmpty(users)) {
            setParameter(query, DB_COL_ASSIGNEE, users);
        }
        List<String> caseIds = searchRequest.getCaseIds();
        if (!CollectionUtils.isEmpty(searchRequest.getCaseIds())) {
            setParameter(query, "caseId", caseIds);
        }
        List<String> taskTypes = searchRequest.getTaskTypes();
        if (!CollectionUtils.isEmpty(searchRequest.getTaskTypes())) {
            setParameter(query, "taskType", taskTypes);
        }
        List<String> jurisdictions = searchRequest.getJurisdictions();
        if (!CollectionUtils.isEmpty(jurisdictions)) {
            setParameter(query, DB_COL_JURISDICTION, jurisdictions);
        }
        List<String> locations = searchRequest.getLocations();
        if (!CollectionUtils.isEmpty(locations)) {
            setParameter(query, DB_COL_LOCATION, locations);
        }
        List<String> regions = searchRequest.getRegions();
        if (!CollectionUtils.isEmpty(regions)) {
            setParameter(query, DB_COL_REGION, regions);
        }
        List<String> workTypes = searchRequest.getWorkTypes();
        if (!CollectionUtils.isEmpty(workTypes)) {
            setParameter(query, "workType", workTypes);
        }
        List<RoleCategory> roleCategories = searchRequest.getRoleCategories();
        if (!CollectionUtils.isEmpty(roleCategories)) {
            setParameter(query, "roleCategory", roleCategories.stream().map(RoleCategory::name).toList());
        }
        if (!CollectionUtils.isEmpty(excludeCaseIds)) {
            setParameter(query, "excludedCaseId", excludeCaseIds);
        }
    }

    private void setParameter(Query query, String name, List<String> values) {
        query.setParameter(name, values.size() == ONE ? values.get(0) : values);
    }

}
