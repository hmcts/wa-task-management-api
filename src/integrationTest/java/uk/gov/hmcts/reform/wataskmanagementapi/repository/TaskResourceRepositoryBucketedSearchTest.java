package uk.gov.hmcts.reform.wataskmanagementapi.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.junit.jupiter.Testcontainers;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.RoleAssignment;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.RoleAttributeDefinition;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.enums.Classification;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.enums.GrantType;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.enums.RoleCategory;
import uk.gov.hmcts.reform.wataskmanagementapi.cft.enums.CFTTaskState;
import uk.gov.hmcts.reform.wataskmanagementapi.config.AllowedJurisdictionConfiguration;
import uk.gov.hmcts.reform.wataskmanagementapi.config.JacksonConfiguration;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.RequestContext;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SearchRequest;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SortField;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SortOrder;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SortingParameter;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.parameter.SearchRequestCustomDeserializer;
import uk.gov.hmcts.reform.wataskmanagementapi.services.signature.RoleSignatureBuilder;
import uk.gov.hmcts.reform.wataskmanagementapi.services.signature.SearchFilterSignatureBuilder;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static uk.gov.hmcts.reform.wataskmanagementapi.repository.TaskResourceCustomRepositoryImpl.SEARCH_BUCKET_EXPRESSION;

/**
 * The bucketed search against the legacy search it has to agree with, over the tasks of search_tasks_data.sql
 * and the signature edge cases.
 */
@ActiveProfiles("integration")
@DataJpaTest
@Import({AllowedJurisdictionConfiguration.class, JacksonConfiguration.class, SearchRequestCustomDeserializer.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Sql({"/scripts/wa/search_tasks_data.sql", "/scripts/wa/search_signature_edge_cases.sql"})
class TaskResourceRepositoryBucketedSearchTest {

    private static final int SEARCH_BUCKET_COUNT = 16;
    private static final String PRIVATE_TASK_WITH_AUTHORIZATIONS = "8d6cc5cf-c973-11eb-eeee-000000000001";
    private static final String TASK_WITH_UNMAPPED_ROLE_CATEGORY = "8d6cc5cf-c973-11eb-eeee-000000000003";
    private static final String ROLE_SIGNATURES_V2 = "cft_task_db.role_signatures_v2(t.task_id, t.jurisdiction, "
        + "t.region, t.location, t.case_id, t.security_classification)";
    private static final String FILTER_SIGNATURES_V2 = "cft_task_db.filter_signatures_v2(t.task_id, t.state, "
        + "t.jurisdiction, t.role_category, t.work_type, t.region, t.location)";
    /**
     * Tasks whose legacy and v2 signature functions disagree on the set of distinct signatures.
     */
    private static final String TASKS_WITH_DIFFERENT_SIGNATURES = """
        SELECT t.task_id
        FROM cft_task_db.tasks t
        WHERE (SELECT array_agg(DISTINCT s ORDER BY s)
               FROM unnest(cft_task_db.role_signatures(t.task_id, t.jurisdiction, t.region, t.location,
                                                       t.case_id, t.security_classification)) s)
              IS DISTINCT FROM
              (SELECT array_agg(DISTINCT s ORDER BY s) FROM unnest(%s) s)
           OR (SELECT array_agg(DISTINCT s ORDER BY s)
               FROM unnest(cft_task_db.filter_signatures(t.task_id, t.state, t.jurisdiction, t.role_category,
                                                         t.work_type, t.region, t.location)) s)
              IS DISTINCT FROM
              (SELECT array_agg(DISTINCT s ORDER BY s) FROM unnest(%s) s)
        """.formatted(ROLE_SIGNATURES_V2, FILTER_SIGNATURES_V2);
    private static final List<RoleAssignment> ROLE_ASSIGNMENTS = List.of(
        roleAssignment("tribunal-caseworker", GrantType.STANDARD, Map.of(), List.of("skill1", "SKILL_A")),
        roleAssignment("senior-tribunal-caseworker", GrantType.STANDARD,
                       Map.of(RoleAttributeDefinition.JURISDICTION.value(), "WA"), List.of()),
        roleAssignment("pagination-role", GrantType.STANDARD, Map.of(), List.of()),
        roleAssignment("lead-judge", GrantType.SPECIFIC,
                       Map.of(RoleAttributeDefinition.CASE_ID.value(), "1623278362400011"), List.of()));

    @Autowired
    private TaskResourceRepository taskResourceRepository;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void indexTasksAndSearchThroughTheIndexes() {
        jdbcTemplate.update("UPDATE cft_task_db.tasks SET indexed = true");
        // With so few tasks the planner would otherwise answer every search from a sequential scan.
        jdbcTemplate.execute("SET LOCAL enable_seqscan = off");
        jdbcTemplate.execute("SET LOCAL enable_indexscan = off");
    }

    @Test
    void should_build_a_valid_search_index_bucketed_over_open_indexed_tasks() {
        Map<String, Object> index = jdbcTemplate.queryForMap(
            """
                SELECT pg_get_indexdef(indexrelid) AS definition, indisvalid AS valid
                FROM pg_index
                WHERE indexrelid = 'cft_task_db.search_index_bucketed'::regclass
                """
        );

        assertThat(index.get("valid")).isEqualTo(true);
        assertThat((String) index.get("definition"))
            .contains("USING gin (")
            .contains("cft_task_db.filter_signatures_v2(task_id, state, jurisdiction, role_category, work_type, "
                      + "region, location)")
            .contains("cft_task_db.role_signatures_v2(task_id, jurisdiction, region, location, case_id, "
                      + "security_classification)")
            .contains("case_id, assignee")
            .contains("'ASSIGNED'", "'UNASSIGNED'", "AND indexed");
    }

    @Test
    void should_use_the_bucket_expression_of_search_index_bucketed() {
        String indexExpressions = jdbcTemplate.queryForObject(
            """
                SELECT pg_get_expr(indexprs, indrelid)
                FROM pg_index
                WHERE indexrelid = 'cft_task_db.search_index_bucketed'::regclass
                """,
            String.class
        );
        List<String> queryPlan = jdbcTemplate.queryForList(
            "EXPLAIN (VERBOSE, COSTS OFF) SELECT " + SEARCH_BUCKET_EXPRESSION + " FROM cft_task_db.tasks t",
            String.class
        );
        String queryExpression = queryPlan.stream()
            .map(String::trim)
            .filter(line -> line.startsWith("Output: "))
            .findFirst()
            .orElseThrow()
            .substring("Output: ".length())
            .replace("t.task_id", "task_id");

        // The deparsed forms are equal only when the parse trees are, which is what index matching needs.
        assertThat(queryExpression).contains("get_byte(decode(md5(task_id)");
        assertThat(indexExpressions).contains(queryExpression);
    }

    @Test
    void should_declare_the_v2_signature_functions_as_immutable_parallel_safe_sql() {
        List<Map<String, Object>> signatureFunctions = jdbcTemplate.queryForList(
            """
                SELECT proc.proname, lang.lanname, proc.provolatile, proc.proparallel
                FROM pg_proc proc
                JOIN pg_namespace namespace ON namespace.oid = proc.pronamespace
                JOIN pg_language lang ON lang.oid = proc.prolang
                WHERE namespace.nspname = 'cft_task_db'
                  AND proc.proname IN ('filter_signatures_v2', 'role_signatures_v2')
                ORDER BY proc.proname
                """
        );

        assertThat(signatureFunctions)
            .extracting("proname", "lanname", "provolatile", "proparallel")
            .containsExactly(
                tuple("filter_signatures_v2", "sql", "i", "s"),
                tuple("role_signatures_v2", "sql", "i", "s"));
    }

    @Test
    void should_return_the_same_signatures_from_the_v2_functions_as_from_the_legacy_functions() {
        Integer comparedTasks = jdbcTemplate.queryForObject("SELECT count(*) FROM cft_task_db.tasks", Integer.class);
        List<String> differingTasks = jdbcTemplate.queryForList(TASKS_WITH_DIFFERENT_SIGNATURES, String.class);

        assertThat(comparedTasks).isEqualTo(51);
        assertThat(differingTasks).isEmpty();
    }

    @Test
    void should_return_each_role_signature_once_for_every_role_permission_and_authorization() {
        List<String> roleSignatures = jdbcTemplate.queryForList(
            "SELECT unnest(" + ROLE_SIGNATURES_V2 + ") FROM cft_task_db.tasks t WHERE t.task_id = ?",
            String.class, PRIVATE_TASK_WITH_AUTHORIZATIONS);

        assertThat(roleSignatures)
            .doesNotHaveDuplicates()
            .contains(
                "IA:1:765324:tribunal-caseworker:*:a:P:SKILL_A",
                "IA:*:*:tribunal-caseworker:*:a:R:SKILL_B",
                "*:*:*:tribunal-caseworker:*:r:P:*",
                "IA:*:*:tribunal-caseworker:1623278362490001:a:P:*",
                "*:1:*:senior-tribunal-caseworker:*:r:R:*")
            .noneMatch(signature -> signature.contains(":U:"));
    }

    @Test
    void should_return_only_wildcards_for_filter_attributes_a_task_does_not_have() {
        List<String> filterSignatures = jdbcTemplate.queryForList(
            "SELECT unnest(" + FILTER_SIGNATURES_V2 + ") FROM cft_task_db.tasks t WHERE t.task_id = ?",
            String.class, TASK_WITH_UNMAPPED_ROLE_CATEGORY);

        assertThat(filterSignatures)
            .hasSize(16)
            .doesNotHaveDuplicates()
            .contains("U:WA:*:routine_work:1:*", "*:*:*:*:*:*")
            .allMatch(signature -> signature.matches("^[U*]:(WA|\\*):\\*:(routine_work|\\*):(1|\\*):\\*$"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("searches")
    void should_return_the_same_page_and_count_as_the_legacy_search(String description,
                                                                    int firstResult,
                                                                    int maxResults,
                                                                    SearchRequest request,
                                                                    List<String> excludeCaseIds) {
        Set<String> filterSignatures = SearchFilterSignatureBuilder.buildFilterSignatures(request);
        Set<String> roleSignatures = RoleSignatureBuilder.buildRoleSignatures(ROLE_ASSIGNMENTS, request);

        List<String> legacyPage = taskResourceRepository.searchTasksIds(
            firstResult, maxResults, filterSignatures, roleSignatures, excludeCaseIds, request);
        Long legacyCount = taskResourceRepository.searchTasksCount(
            filterSignatures, roleSignatures, excludeCaseIds, request);
        TaskSearchPage bucketed = taskResourceRepository.searchTasksUsingBucketedIndex(
            firstResult, maxResults, filterSignatures, roleSignatures, excludeCaseIds, request);

        assertThat(legacyCount).as("the legacy search must match some of the tasks").isPositive();
        assertThat(legacyPage)
            .as("legacy page")
            .hasSize((int) Math.max(0, Math.min(maxResults, legacyCount - firstResult)))
            .doesNotHaveDuplicates();
        assertThat(bucketed.getTaskIds()).as("bucketed page").containsExactlyElementsOf(legacyPage);
        // A page past the last task has no row to carry the total: the service reports no tasks and no total.
        assertThat(bucketed.getTotalCount())
            .as("bucketed total")
            .isEqualTo(legacyPage.isEmpty() ? 0 : legacyCount);
    }

    private static Stream<Arguments> searches() {
        SearchRequest defaultRequest = SearchRequest.builder().build();
        return Stream.of(
            Arguments.of("default order first page", 0, 10, defaultRequest, List.of()),
            Arguments.of("default order second page", 10, 10, defaultRequest, List.of()),
            Arguments.of("default order page that ends the results", 30, 25, defaultRequest, List.of()),
            Arguments.of("beyond the last page", 100, 10, defaultRequest, List.of()),
            Arguments.of("due date descending from an offset", 5, 10,
                         requestSortedBy(new SortingParameter(SortField.DUE_DATE_CAMEL_CASE, SortOrder.DESCENDANT)),
                         List.of()),
            Arguments.of("case name then next hearing date", 0, 15,
                         requestSortedBy(
                             new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT),
                             new SortingParameter(SortField.NEXT_HEARING_DATE_SNAKE_CASE, SortOrder.DESCENDANT)),
                         List.of()),
            Arguments.of("case id descending", 3, 7,
                         requestSortedBy(new SortingParameter(SortField.CASE_ID, SortOrder.DESCENDANT)), List.of()),
            Arguments.of("available tasks", 0, 25,
                         SearchRequest.builder()
                             .requestContext(RequestContext.AVAILABLE_TASKS)
                             .cftTaskStates(List.of(CFTTaskState.UNASSIGNED))
                             .build(),
                         List.of()),
            Arguments.of("available tasks without a state filter", 0, 25,
                         SearchRequest.builder().requestContext(RequestContext.AVAILABLE_TASKS).build(),
                         List.of()),
            Arguments.of("available tasks by due date descending from an offset", 2, 5,
                         SearchRequest.builder()
                             .requestContext(RequestContext.AVAILABLE_TASKS)
                             .sortingParameters(List.of(
                                 new SortingParameter(SortField.DUE_DATE_CAMEL_CASE, SortOrder.DESCENDANT)))
                             .build(),
                         List.of()),
            Arguments.of("available tasks of one jurisdiction with excluded cases", 0, 25,
                         SearchRequest.builder()
                             .requestContext(RequestContext.AVAILABLE_TASKS)
                             .jurisdictions(List.of("IA"))
                             .build(),
                         List.of("1623278362400001")),
            Arguments.of("available tasks ignore the users of the request", 0, 25,
                         SearchRequest.builder()
                             .requestContext(RequestContext.AVAILABLE_TASKS)
                             .users(List.of("SELF"))
                             .build(),
                         List.of()),
            Arguments.of("all work", 0, 25,
                         SearchRequest.builder().requestContext(RequestContext.ALL_WORK).build(),
                         List.of()),
            Arguments.of("all work for WA tasks", 0, 25,
                         SearchRequest.builder()
                             .requestContext(RequestContext.ALL_WORK)
                             .jurisdictions(List.of("WA"))
                             .build(),
                         List.of()),
            Arguments.of("all work second page by case name", 5, 5,
                         SearchRequest.builder()
                             .requestContext(RequestContext.ALL_WORK)
                             .sortingParameters(List.of(
                                 new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT)))
                             .build(),
                         List.of()),
            Arguments.of("all work in both open states", 0, 25,
                         SearchRequest.builder()
                             .requestContext(RequestContext.ALL_WORK)
                             .cftTaskStates(List.of(CFTTaskState.ASSIGNED, CFTTaskState.UNASSIGNED))
                             .build(),
                         List.of()),
            Arguments.of("all work of one assignee", 0, 25,
                         SearchRequest.builder()
                             .requestContext(RequestContext.ALL_WORK)
                             .users(List.of("SELF"))
                             .build(),
                         List.of()),
            Arguments.of("tasks of two assignees from an offset", 1, 3,
                         SearchRequest.builder().users(List.of("SELF", "USER1")).build(),
                         List.of()),
            Arguments.of("attribute filters", 0, 25,
                         SearchRequest.builder()
                             .users(List.of("SELF", "USER1"))
                             .taskTypes(List.of("reviewAppeal"))
                             .workTypes(List.of("hearing_work"))
                             .roleCategories(List.of(RoleCategory.JUDICIAL))
                             .locations(List.of("765324"))
                             .build(),
                         List.of()),
            Arguments.of("case id filter", 0, 25,
                         SearchRequest.builder().caseIds(List.of("1623278362400001", "1623278362490001")).build(),
                         List.of()),
            Arguments.of("states partly outside the indexes", 0, 25,
                         SearchRequest.builder()
                             .cftTaskStates(List.of(CFTTaskState.ASSIGNED, CFTTaskState.COMPLETED))
                             .build(),
                         List.of()),
            Arguments.of("excluded cases", 0, 25, defaultRequest, List.of("1623278362400001", "1623278362490001")),
            Arguments.of("largest page size from an offset", 1, Integer.MAX_VALUE, defaultRequest, List.of())
        );
    }

    @Test
    void should_find_no_task_in_a_state_outside_the_indexes_like_the_legacy_search() {
        SearchRequest request = SearchRequest.builder().cftTaskStates(List.of(CFTTaskState.COMPLETED)).build();
        Set<String> filterSignatures = SearchFilterSignatureBuilder.buildFilterSignatures(request);
        Set<String> roleSignatures = RoleSignatureBuilder.buildRoleSignatures(ROLE_ASSIGNMENTS, request);

        assertThat(taskResourceRepository.searchTasksIds(0, 25, filterSignatures, roleSignatures, List.of(), request))
            .isEmpty();
        assertThat(taskResourceRepository.searchTasksUsingBucketedIndex(
            0, 25, filterSignatures, roleSignatures, List.of(), request))
            .isEqualTo(new TaskSearchPage(List.of(), 0));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("searchesOfEveryBucket")
    void should_answer_page_and_total_with_one_probe_of_search_index_bucketed_per_bucket(String description,
                                                                                         SearchRequest request) {
        Set<String> filterSignatures = SearchFilterSignatureBuilder.buildFilterSignatures(request);
        Set<String> roleSignatures = RoleSignatureBuilder.buildRoleSignatures(ROLE_ASSIGNMENTS, request);
        long bucketedScansBefore = indexScans("search_index_bucketed");
        long legacyScansBefore = indexScans("search_index");

        TaskSearchPage page = taskResourceRepository.searchTasksUsingBucketedIndex(
            0, 25, filterSignatures, roleSignatures, List.of(), request);

        assertThat(page.getTaskIds()).isNotEmpty();
        assertThat(page.getTotalCount()).isGreaterThanOrEqualTo(page.getTaskIds().size());
        assertThat(indexScans("search_index_bucketed") - bucketedScansBefore).isEqualTo(SEARCH_BUCKET_COUNT);
        assertThat(indexScans("search_index") - legacyScansBefore).isZero();
    }

    private static Stream<Arguments> searchesOfEveryBucket() {
        return Stream.of(
            Arguments.of("my tasks without an assignee", SearchRequest.builder().build()),
            Arguments.of("all work", SearchRequest.builder().requestContext(RequestContext.ALL_WORK).build()),
            Arguments.of("available tasks",
                         SearchRequest.builder().requestContext(RequestContext.AVAILABLE_TASKS).build()),
            Arguments.of("available tasks with users, which do not narrow the search",
                         SearchRequest.builder()
                             .requestContext(RequestContext.AVAILABLE_TASKS)
                             .users(List.of("SELF"))
                             .build()),
            Arguments.of("an open and a closed state, which the index predicate does not cover",
                         SearchRequest.builder()
                             .cftTaskStates(List.of(CFTTaskState.ASSIGNED, CFTTaskState.COMPLETED))
                             .build())
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("searchesNarrowedByTheIndex")
    void should_not_probe_every_bucket_when_the_search_names_assignees_or_cases(String description,
                                                                                SearchRequest request,
                                                                                int namedValues) {
        Set<String> filterSignatures = SearchFilterSignatureBuilder.buildFilterSignatures(request);
        Set<String> roleSignatures = RoleSignatureBuilder.buildRoleSignatures(ROLE_ASSIGNMENTS, request);
        long bucketedScansBefore = indexScans("search_index_bucketed");

        TaskSearchPage page = taskResourceRepository.searchTasksUsingBucketedIndex(
            0, 25, filterSignatures, roleSignatures, List.of(), request);

        assertThat(page.getTaskIds()).isNotEmpty();
        // One statement with one probe, which PostgreSQL runs once for each assignee or case of a list. The
        // planner is free to answer it from another index on assignee or case_id, so the bucketed index is
        // scanned once per named value or not at all, never once per bucket.
        assertThat(indexScans("search_index_bucketed") - bucketedScansBefore).isLessThanOrEqualTo(namedValues);
    }

    private static Stream<Arguments> searchesNarrowedByTheIndex() {
        return Stream.of(
            Arguments.of("tasks of one assignee", SearchRequest.builder().users(List.of("SELF")).build(), 1),
            Arguments.of("all work of one assignee",
                         SearchRequest.builder()
                             .requestContext(RequestContext.ALL_WORK)
                             .users(List.of("SELF"))
                             .build(),
                         1),
            Arguments.of("tasks of one case",
                         SearchRequest.builder().caseIds(List.of("1623278362400001")).build(), 1),
            Arguments.of("available tasks of two cases",
                         SearchRequest.builder()
                             .requestContext(RequestContext.AVAILABLE_TASKS)
                             .caseIds(List.of("1623278362400001", "1623278362490001"))
                             .build(),
                         2)
        );
    }

    /**
     * Scans of the index that this connection has counted and not yet reported to the statistics collector.
     * The figure carries over from one quick test to the next, so tests compare it before and after a search.
     */
    private long indexScans(String indexName) {
        return jdbcTemplate.queryForObject(
            "SELECT pg_stat_get_xact_numscans(?::regclass)", Long.class, "cft_task_db." + indexName);
    }

    private static SearchRequest requestSortedBy(SortingParameter... sortingParameters) {
        return SearchRequest.builder().sortingParameters(List.of(sortingParameters)).build();
    }

    private static RoleAssignment roleAssignment(String roleName,
                                                 GrantType grantType,
                                                 Map<String, String> attributes,
                                                 List<String> authorisations) {
        return RoleAssignment.builder()
            .roleName(roleName)
            .classification(Classification.RESTRICTED)
            .grantType(grantType)
            .attributes(attributes)
            .authorisations(authorisations)
            .build();
    }
}
