package uk.gov.hmcts.reform.wataskmanagementapi.repository;

import jakarta.persistence.ColumnResult;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import jakarta.persistence.SqlResultSetMapping;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.CollectionUtils;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SearchRequest;
import uk.gov.hmcts.reform.wataskmanagementapi.services.TaskSearchSortProvider;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
public class TaskResourceCustomRepositoryImpl implements TaskResourceCustomRepository {
    private static final String BASE_QUERY =
        "%sFROM {h-schema}tasks t "
        + "WHERE indexed "
        + "AND {h-schema}filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category, t.work_type, t.region, "
        + "t.location) && CAST(:filterSignature AS text[]) "
        + "AND {h-schema}role_signatures(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
        + "t.security_classification) && CAST(:roleSignature AS text[]) "
        + "%s%s%s";

    private static final String SELECT_CLAUSE = "SELECT t.task_id ";

    private static final String DB_COL_ASSIGNEE = "assignee";
    private static final String COUNT_CLAUSE = "SELECT count(*) ";
    private static final String PAGINATION_CLAUSE = "OFFSET :firstResult LIMIT :maxResults";

    protected static final String RESULT_MAPPER = "TaskSearchResult";
    private static final int ONE = 1;

    protected static final String PAGE_RESULT_MAPPER = "TaskSearchPageResult";

    /**
     * search_index_bucketed (V1.0.45) spreads the open tasks over 4 task_id hash buckets. The series names the
     * buckets and the expression places a task in one of them. The expression must repeat the index expression
     * exactly, or PostgreSQL applies it as a heap filter instead of an index condition and the per-bucket
     * bitmap bound is lost.
     *
     * <p>The number of buckets trades speed for room. Every bucket is one more probe of the index, and four
     * probes cost about what the legacy page and count statements cost together. A bitmap stays exact up to
     * about 131,000 heap pages at the primary's work_mem of 8MB, so four buckets cover a search that sees up
     * to about 524,000 open tasks. Past that the search needs more buckets, which is a new index expression,
     * or more work_mem.
     */
    private static final String EVERY_BUCKET = "generate_series(0, 3) AS g(bucket) ";
    static final String SEARCH_BUCKET_EXPRESSION = "(get_byte(decode(md5(t.task_id), 'hex'), 0) & 3)";
    private static final String IN_BUCKET = "AND " + SEARCH_BUCKET_EXPRESSION + " = g.bucket ";

    /**
     * A search that names assignees or cases is narrowed inside the index by its assignee and case_id keys, so
     * its bitmap holds the tasks of those assignees or cases only, as it does in the legacy search. It is
     * probed once, for all buckets together: a probe per bucket would pay the start-up cost of every
     * signature four times to find the same few tasks.
     */
    private static final String ALL_BUCKETS_AT_ONCE = "generate_series(0, 0) AS g(bucket) ";

    /**
     * The tasks that match the search: the probes of BASE_QUERY, through the v2 signature functions
     * search_index_bucketed is built on, followed by the search constraints and the bucket to look in.
     *
     * <p>The first two conditions are the predicate of search_index_bucketed and are always there. The states
     * of the request follow in the search constraints, and a list with a closed state in it does not imply
     * the predicate by itself: PostgreSQL would then read the whole table once per bucket.
     */
    private static final String BUCKET_MATCHES =
        "FROM {h-schema}tasks t "
        + "WHERE indexed AND state IN ('ASSIGNED', 'UNASSIGNED') "
        + "AND {h-schema}filter_signatures_v2(t.task_id, t.state, t.jurisdiction, t.role_category, t.work_type, "
        + "t.region, t.location) && CAST(:filterSignature AS text[]) "
        + "AND {h-schema}role_signatures_v2(t.task_id, t.jurisdiction, t.region, t.location, t.case_id, "
        + "t.security_classification) && CAST(:roleSignature AS text[]) "
        + "%s%s";

    /**
     * The page and the total in one statement, so the index is probed once per bucket instead of once for the
     * page and again for the count.
     *
     * <p>Every bucket returns its own first (offset + size) rows, each carrying the number of tasks the bucket
     * matched. A bitmap covers at most a quarter of the open tasks' heap pages, which keeps it exact within
     * work_mem (EVERY_BUCKET gives the limit), so no tuple has to be rechecked. The outer query merges the
     * buckets, applies the real offset
     * and adds up the bucket totals. The order always ends in task_id, so the merge is deterministic. The
     * bucket limit is added up as a bigint, because the offset and the size are ints and their sum may not be.
     *
     * <p>OFFSET 0 fences the probe: without it the planner may swap the index bitmap for an ordered walk of
     * another index that runs the signature functions as a per-row filter. bucket_pages is read twice, which
     * makes PostgreSQL compute it once and keep the rows.
     */
    private static final String BUCKETED_SEARCH_QUERY =
        "WITH bucket_pages AS ("
        + "SELECT g.bucket, p.* "
        + "FROM %s"
        + "CROSS JOIN LATERAL ("
        + "SELECT f.*, count(*) OVER () AS matched "
        + "FROM (SELECT %s " + BUCKET_MATCHES + "OFFSET 0) f "
        + "%sLIMIT CAST(:firstResult AS bigint) + :maxResults) p) "
        + "SELECT b.task_id, "
        + "(SELECT CAST(sum(c.matched) AS bigint) "
        + "FROM (SELECT DISTINCT bucket, matched FROM bucket_pages) c) AS total_count "
        + "FROM bucket_pages b "
        + "%s" + PAGINATION_CLAUSE;

    @PersistenceContext
    private EntityManager entityManager;

    @SqlResultSetMapping(name = RESULT_MAPPER,
        columns = {
            @ColumnResult(name = "task_id", type = String.class)
        }
    )
    @SqlResultSetMapping(name = PAGE_RESULT_MAPPER,
        columns = {
            @ColumnResult(name = "task_id", type = String.class),
            @ColumnResult(name = "total_count", type = Long.class)
        }
    )
    @Entity
    class TaskSearchResult {
        @Id
        int id;
    }

    @Override
    public List<String> searchTasksIds(int firstResult,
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

        return fetchTaskIds(queryString, firstResult, maxResults, filterSignature, roleSignature, excludeCaseIds,
            searchRequest);
    }

    @Override
    public Long searchTasksCount(Set<String> filterSignature,
                                 Set<String> roleSignature,
                                 List<String> excludeCaseIds,
                                 SearchRequest searchRequest) {

        String queryString = String.format(BASE_QUERY,
            COUNT_CLAUSE,
            extraConstraints(excludeCaseIds, searchRequest),
            "", "");

        return fetchTaskCount(queryString, filterSignature, roleSignature, excludeCaseIds, searchRequest);
    }

    // java:S2077: only constants and enum values are formatted into the query. Every other value of the request is
    // a bound parameter.
    @Override
    @SuppressWarnings({"unchecked", "java:S2077"})
    public TaskSearchPage searchTasksUsingBucketedIndex(int firstResult,
                                                        int maxResults,
                                                        Set<String> filterSignature,
                                                        Set<String> roleSignature,
                                                        List<String> excludeCaseIds,
                                                        SearchRequest searchRequest) {

        boolean narrowedByIndex = namesAssigneesOrCases(searchRequest);
        String sortOrder = TaskSearchSortProvider.getSortOrderQuery(searchRequest);
        String queryString = String.format(BUCKETED_SEARCH_QUERY,
            narrowedByIndex ? ALL_BUCKETS_AT_ONCE : EVERY_BUCKET,
            String.join(", ", TaskSearchSortProvider.getSortColumns(searchRequest)),
            extraConstraints(excludeCaseIds, searchRequest),
            narrowedByIndex ? "" : IN_BUCKET,
            sortOrder,
            sortOrder
        );

        log.info("Task search query [{}]", queryString);
        Query query = entityManager.createNativeQuery(queryString, PAGE_RESULT_MAPPER);
        addParameters(query, firstResult, maxResults, filterSignature, roleSignature, excludeCaseIds, searchRequest);

        List<Object[]> rows = query.getResultList();
        List<String> taskIds = rows.stream().map(row -> (String) row[0]).toList();
        // Every row carries the total. A page past the last task has no row to carry it, and reports none.
        long totalCount = rows.isEmpty() ? 0 : ((Number) rows.get(0)[1]).longValue();
        log.info("Number of tasks returned {}, total number of tasks {}", taskIds.size(), totalCount);

        return new TaskSearchPage(taskIds, totalCount);
    }

    void setEntityManager(EntityManager em) {
        this.entityManager = em;
    }

    @SuppressWarnings("unchecked")
    private List<String> fetchTaskIds(String queryString,
                                      int firstResult,
                                      int maxResults,
                                      Set<String> filterSignature,
                                      Set<String> roleSignature,
                                      List<String> excludeCaseIds,
                                      SearchRequest searchRequest) {

        log.info("Task search query [{}]", queryString);
        Query query = entityManager.createNativeQuery(queryString, RESULT_MAPPER);
        addParameters(query, firstResult, maxResults, filterSignature, roleSignature, excludeCaseIds, searchRequest);

        List<String> taskIds = query.getResultList();
        log.info("Number of tasks returned {}", CollectionUtils.isEmpty(taskIds) ? 0 : taskIds.size());

        return taskIds;
    }

    private Long fetchTaskCount(String queryString,
                                Set<String> filterSignature,
                                Set<String> roleSignature,
                                List<String> excludeCaseIds,
                                SearchRequest searchRequest) {

        log.info("Task count query [{}]", queryString);
        Query query = entityManager.createNativeQuery(queryString);
        addParameters(query, filterSignature, roleSignature, excludeCaseIds, searchRequest);

        Long taskCount = ((Number) query.getSingleResult()).longValue();
        log.info("Total number of tasks {}", taskCount);

        return taskCount;
    }

    /**
     * True when the search is limited to given assignees or cases. Available tasks are unassigned, so the users
     * of such a request are not a constraint (see extraConstraints).
     */
    private boolean namesAssigneesOrCases(SearchRequest searchRequest) {
        boolean namesAssignees = !searchRequest.isAvailableTasksOnly()
                                 && !CollectionUtils.isEmpty(searchRequest.getUsers());
        return namesAssignees || !CollectionUtils.isEmpty(searchRequest.getCaseIds());
    }

    private String extraConstraints(List<String> excludeCaseIds, SearchRequest searchRequest) {
        StringBuilder extraConstraints = new StringBuilder("");
        if (searchRequest.isAvailableTasksOnly()) {
            extraConstraints.append("AND assignee IS NULL ");
        } else {
            extraConstraints.append(buildListConstraint(searchRequest.getUsers(),
                                                        DB_COL_ASSIGNEE, DB_COL_ASSIGNEE, true));
        }
        if (CollectionUtils.isEmpty(searchRequest.getCftTaskStates())) {
            extraConstraints.append("AND state IN ('ASSIGNED', 'UNASSIGNED') ");
        } else {
            String states = searchRequest.getCftTaskStates()
                .stream()
                .map(s -> "'" + s.getValue() + "'")
                .collect(Collectors.joining(", "));
            extraConstraints.append("AND state IN (").append(states).append(") ");
        }
        extraConstraints.append(buildListConstraint(searchRequest.getCaseIds(), "case_id", "caseId", true))
            .append(buildListConstraint(excludeCaseIds, "case_id", "excludedCaseId", false))
            .append(buildListConstraint(searchRequest.getTaskTypes(), "task_type", "taskType", true));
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
        if (!CollectionUtils.isEmpty(excludeCaseIds)) {
            setParameter(query, "excludedCaseId", excludeCaseIds);
        }
    }

    private void setParameter(Query query, String name, List<String> values) {
        query.setParameter(name, values.size() == 1 ? values.get(0) : values);
    }
}
