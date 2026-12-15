package uk.gov.hmcts.reform.wataskmanagementapi.repository;

import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.RoleAssignment;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.RoleAttributeDefinition;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.enums.Classification;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.enums.GrantType;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.enums.RoleCategory;
import uk.gov.hmcts.reform.wataskmanagementapi.cft.enums.BusinessContext;
import uk.gov.hmcts.reform.wataskmanagementapi.cft.enums.CFTTaskState;
import uk.gov.hmcts.reform.wataskmanagementapi.cft.enums.ExecutionType;
import uk.gov.hmcts.reform.wataskmanagementapi.cft.enums.TaskSystem;
import uk.gov.hmcts.reform.wataskmanagementapi.cft.enums.TerminationProcess;
import uk.gov.hmcts.reform.wataskmanagementapi.config.IntegrationTest;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.camunda.SecurityClassification;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.RequestContext;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SearchRequest;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SortField;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SortOrder;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SortingParameter;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.TaskSearchRoleCriteria;
import uk.gov.hmcts.reform.wataskmanagementapi.entity.ExecutionTypeResource;
import uk.gov.hmcts.reform.wataskmanagementapi.entity.NoteResource;
import uk.gov.hmcts.reform.wataskmanagementapi.entity.TaskResource;
import uk.gov.hmcts.reform.wataskmanagementapi.entity.TaskRoleResource;
import uk.gov.hmcts.reform.wataskmanagementapi.entity.WorkTypeResource;
import uk.gov.hmcts.reform.wataskmanagementapi.exceptions.ResourceNotFoundException;
import uk.gov.hmcts.reform.wataskmanagementapi.services.TransactionHelper;
import uk.gov.hmcts.reform.wataskmanagementapi.services.signature.RoleSignatureBuilder;
import uk.gov.hmcts.reform.wataskmanagementapi.services.signature.SearchFilterSignatureBuilder;
import uk.gov.hmcts.reform.wataskmanagementapi.utils.AwaitilityIntegrationTestConfig;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static java.util.Collections.singleton;
import static java.util.Collections.singletonList;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.TestInstance.Lifecycle.PER_CLASS;
import static uk.gov.hmcts.reform.wataskmanagementapi.repository.TaskResourceCustomRepositoryImpl.SEARCH_BUCKET_EXPRESSION;

@IntegrationTest
@AutoConfigureMockMvc(addFilters = false)
@TestInstance(PER_CLASS)
@Import(AwaitilityIntegrationTestConfig.class)
@Slf4j
class TaskResourceRepositoryTest {

    public static final Map<String, String> ADDITIONAL_PROPERTIES = Map.of(
        "name1", "value1",
        "name2", "value2",
        "name3", "value3"
    );
    private static final String EXCLUDED_CASE_ID = "1623278362430413";
    private static final String SPECIFIC_CASE_ID = "1623278362430412";
    private static final String SEARCH_ACTIVE_FLAG_SCRIPT =
        "scripts/search-index-comparison/task_role_search_active_flag.sql";
    private static final OffsetDateTime SEARCHABLE_TASKS_BASE_TIME =
        OffsetDateTime.parse("2022-05-09T20:15:45.345875+01:00");
    private static final String ROLE_SIGNATURES_V2 = "cft_task_db.role_signatures_v2(t.task_id, t.jurisdiction, "
        + "t.region, t.location, t.case_id, t.security_classification)";
    private static final String FILTER_SIGNATURES_V2 = "cft_task_db.filter_signatures_v2(t.task_id, t.state, "
        + "t.jurisdiction, t.role_category, t.work_type, t.region, t.location)";
    /**
     * Tasks whose legacy and v2 signature functions disagree on the set of distinct signatures.
     */
    private static final String SIGNATURE_DIFFERENCES_SQL = """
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

    private String taskId;
    private TaskResource task;
    @Autowired
    private TaskResourceRepository taskResourceRepository;
    @Autowired
    protected TransactionHelper transactionHelper;

    @Autowired
    private TaskRoleResourceRepository taskRoleResourceRepository;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private PlatformTransactionManager transactionManager;


    @AfterEach
    void tearDown() {
        taskRoleResourceRepository.deleteAll();
        taskResourceRepository.deleteAll();
    }

    @BeforeEach
    void setUp() {
        taskId = UUID.randomUUID().toString();
        task = createTask(taskId, "tribunal-caseofficer", "IA",
            "startAppeal", "someAssignee", "1623278362430412", CFTTaskState.ASSIGNED);
        transactionHelper.doInNewTransaction(() -> taskResourceRepository.save(task));
    }

    @Test
    void should_find_tasks_only_for_the_requested_case_and_jurisdiction() {
        String caseId = "1793986596864362";
        TaskResource probateTask = createTask(UUID.randomUUID().toString(), "case-manager", "PROBATE",
            "ResolveStoppedCase", "system-user", caseId, CFTTaskState.ASSIGNED);
        TaskResource otherJurisdictionTask = createTask(UUID.randomUUID().toString(), "case-manager", "IA",
            "reviewAppeal", "system-user", caseId, CFTTaskState.ASSIGNED);
        TaskResource otherCaseTask = createTask(UUID.randomUUID().toString(), "case-manager", "probate",
            "ResolveStoppedCase", "system-user", "1793986596864363", CFTTaskState.ASSIGNED);
        transactionHelper.doInNewTransaction(() ->
            taskResourceRepository.saveAll(List.of(probateTask, otherJurisdictionTask, otherCaseTask)));

        List<TaskResource> matchingTasks = taskResourceRepository.findByCaseIdAndJurisdictionIgnoreCase(
            caseId, "probate");

        assertThat(matchingTasks)
            .extracting(TaskResource::getTaskId)
            .containsExactly(probateTask.getTaskId());
    }

    @Test
    void should_return_no_tasks_when_case_has_no_tasks_in_the_requested_jurisdiction() {
        List<TaskResource> probateTasks = taskResourceRepository.findByCaseIdAndJurisdictionIgnoreCase(
            "1623278362430412", "probate");

        assertThat(probateTasks).isEmpty();

        List<TaskResource> iaTasks = taskResourceRepository.findByCaseIdAndJurisdictionIgnoreCase(
            "1793986596864362", "IA");

        assertThat(iaTasks).isEmpty();
    }

    @Test
    @Timeout(value = 15, unit = SECONDS)
    @Execution(ExecutionMode.CONCURRENT)
    void should_insert_and_lock_when_concurrent_calls_for_different_task_id_then_succeed()
        throws Exception {

        ExecutorService executorService = Executors.newFixedThreadPool(2);

        OffsetDateTime created = OffsetDateTime.parse("2022-05-08T20:15:45.345875+01:00");
        OffsetDateTime dueDate = OffsetDateTime.parse("2022-05-09T20:15:45.345875+01:00");
        OffsetDateTime priorityDate = OffsetDateTime.parse("2022-05-09T20:15:45.345875+01:00");

        TaskResource taskResource = new TaskResource(
            UUID.randomUUID().toString(),
            "some task name",
            "some task type",
            CFTTaskState.ASSIGNED,
            created,
            dueDate,
            priorityDate
        );
        taskResource.setCreated(created);

        executorService.execute(() -> {
            taskResourceRepository.insertAndLock(
                taskResource.getTaskId(),
                taskResource.getCreated(),
                taskResource.getDueDateTime(),
                taskResource.getPriorityDate()
            );
            await().timeout(10, SECONDS);
            taskResourceRepository.save(taskResource);
        });

        TaskResource otherTaskResource = new TaskResource(
            "other task id",
            "other task name",
            "other task type",
            CFTTaskState.ASSIGNED,
            created,
            dueDate,
            priorityDate
        );

        assertDoesNotThrow(() -> taskResourceRepository.insertAndLock(
            otherTaskResource.getTaskId(),
            otherTaskResource.getCreated(),
            otherTaskResource.getDueDateTime(),
            otherTaskResource.getPriorityDate()
        ));

        await()
            .untilAsserted(() -> {
                checkTaskWasSaved(taskResource.getTaskId());
                checkTaskWasSaved(otherTaskResource.getTaskId());
            });

        executorService.shutdown();
        //noinspection ResultOfMethodCallIgnored
        executorService.awaitTermination(13, SECONDS);

        assertAll(
            () -> assertTrue(executorService.isShutdown()),
            () -> assertTrue(executorService.isTerminated())
        );
    }

    @Test
    void given_task_is_created_when_find_by_id_then_task_roles_and_work_types_have_expected_values() {

        TaskResource createdTask = createTask(taskId, "tribunal-caseofficer", "IA",
            "startAppeal", "someAssignee", "1623278362430412", CFTTaskState.ASSIGNED);
        assertThat(createdTask.getTaskId()).isEqualTo(taskId);

        final TaskResource taskResource =
            taskResourceRepository.findById(taskId)
                .orElseThrow(
                    () -> new ResourceNotFoundException("Couldn't find the Task created using the id: " + taskId)
                );

        WorkTypeResource workTypeResource = taskResource.getWorkTypeResource();

        assertEquals("routine_work", workTypeResource.getId());
        assertEquals("Routine work", workTypeResource.getLabel());

        final List<NoteResource> notes = taskResource.getNotes();

        assertAll(
            () -> assertEquals(taskId, taskResource.getTaskId()),
            () -> assertEquals(ExecutionType.MANUAL, taskResource.getExecutionTypeCode().getExecutionCode()),
            () -> assertEquals(SecurityClassification.PUBLIC, taskResource.getSecurityClassification()),
            () -> assertEquals(CFTTaskState.ASSIGNED, taskResource.getState()),
            () -> assertEquals(TaskSystem.SELF, taskResource.getTaskSystem()),
            () -> assertEquals(BusinessContext.CFT_TASK, taskResource.getBusinessContext()),
            () -> assertEquals(ADDITIONAL_PROPERTIES, taskResource.getAdditionalProperties()),
            () -> assertEquals(
                LocalDate.of(2022, 5, 9),
                taskResource.getAssignmentExpiry().toLocalDate()
            ),
            () -> assertNotNull(notes),
            () -> assertEquals("noteTypeVal", notes.get(0).getNoteType())
        );

        final List<TaskRoleResource> taskRoleResources =
            taskRoleResourceRepository.findByTaskId(createdTask.getTaskId());

        assertThat(taskRoleResources).isNotEmpty();
        assertThat(taskRoleResources).hasSize(1);

        final TaskRoleResource taskRoleResource = taskRoleResources.get(0);

        String[] expectedAuthorizations = new String[]{"SPECIFIC", "STANDARD"};

        assertAll(
            () -> assertNotNull(taskRoleResource.getTaskRoleId()),
            () -> assertEquals(taskId, taskRoleResource.getTaskId()),
            () -> assertTrue(taskRoleResource.getRead()),
            () -> assertEquals("tribunal-caseofficer", taskRoleResource.getRoleName()),
            () -> assertArrayEquals(expectedAuthorizations, taskRoleResource.getAuthorizations())
        );

        assertFalse(taskRoleResource.getComplete());
        assertFalse(taskRoleResource.getCompleteOwn());
        assertFalse(taskRoleResource.getCancelOwn());
        assertFalse(taskRoleResource.getClaim());
        assertFalse(taskRoleResource.getUnclaim());
        assertFalse(taskRoleResource.getAssign());
        assertFalse(taskRoleResource.getUnassign());
        assertFalse(taskRoleResource.getUnclaimAssign());
        assertFalse(taskRoleResource.getUnassignClaim());
        assertFalse(taskRoleResource.getUnassignAssign());
    }

    @Test
    void given_task_is_created_when_find_by_id_and_state_return_tasks_in_the_given_state() {

        String firstTaskId = UUID.randomUUID().toString();
        String secondTaskId = UUID.randomUUID().toString();

        TaskResource firstTask = createTask(firstTaskId, "tribunal-caseofficer", "IA",
                                            "startAppeal", "someAssignee", "1623278362430412",
                                            CFTTaskState.ASSIGNED);
        TaskResource secondTask = createTask(secondTaskId, "tribunal-caseofficer", "IA",
                                              "startAppeal", "someAssignee",
                                             "1623278362430412", CFTTaskState.ASSIGNED);
        taskResourceRepository.save(firstTask);
        secondTask.setState(CFTTaskState.CANCELLED);
        taskResourceRepository.save(secondTask);
        assertThat(firstTask.getTaskId()).isEqualTo(firstTaskId);
        assertThat(secondTask.getTaskId()).isEqualTo(secondTaskId);

        final Optional<TaskResource> taskResource = taskResourceRepository
            .findByIdAndStateIn(firstTaskId, List.of(CFTTaskState.ASSIGNED, CFTTaskState.UNASSIGNED));
        assertAll(
            () -> assertTrue(taskResource.isPresent()),
            () -> assertEquals(firstTaskId, taskResource.get().getTaskId()),
            () -> assertEquals(CFTTaskState.ASSIGNED, taskResource.get().getState())
        );
        final Optional<TaskResource> taskResource2 =
            taskResourceRepository.findByIdAndStateIn(
                secondTaskId, List.of(CFTTaskState.ASSIGNED, CFTTaskState.UNASSIGNED));

        assertFalse(taskResource2.isPresent());
    }

    @ParameterizedTest
    @CsvSource(value = {
        "EXUI_CASE-EVENT_COMPLETION, EXUI_CASE_EVENT_COMPLETION",
        "EXUI_USER_COMPLETION, EXUI_USER_COMPLETION",
        "EXUI_USER_CANCELLATION, EXUI_USER_CANCELLATION",
        "CASE_EVENT_CANCELLATION, EXUI_CASE_EVENT_CANCELLATION",
        "NULL,NULL"
    }, nullValues = "NULL")
    void should_return_termination_process_when_task_is_created_and_by_id(
        String terminationProcess, TerminationProcess expectedTerminationProcess) {
        String taskId = UUID.randomUUID().toString();
        Optional<TerminationProcess> terminationProcessEnum;
        if (terminationProcess != null) {
            terminationProcessEnum = TerminationProcess.fromValue(terminationProcess);
        } else {
            terminationProcessEnum = Optional.empty();
        }

        TaskResource taskResource = createTask(taskId, "tribunal-caseofficer", "IA",
                                               "startAppeal", "someAssignee", "1623278362430412",
                                               CFTTaskState.ASSIGNED);

        taskResource.setTerminationProcess(terminationProcessEnum.orElse(null));

        taskResourceRepository.save(taskResource);

        Optional<TaskResource> taskResourceInDb = taskResourceRepository
            .findById(taskId);
        assertAll(
            () -> assertTrue(taskResourceInDb.isPresent()),
            () -> assertEquals(taskId, taskResourceInDb.get().getTaskId()),
            () -> assertEquals(expectedTerminationProcess, taskResourceInDb.get().getTerminationProcess())
        );

    }

    @Test
    void given_task_is_created_when_search_request_received_then_task_id_is_returned() {
        reindexTasks(taskId);

        Set<String> filterSignature = Set.of("*:IA:*:*:1:765324");
        Set<String> roleSignature = Set.of("IA:*:*:tribunal-caseofficer:*:r:U:*", "IA:*:*:case-manager:*:r:U:*");
        SearchRequest request = SearchRequest.builder()
            .cftTaskStates(List.of(CFTTaskState.ASSIGNED))
            .caseIds(List.of("1623278362430412"))
            .taskTypes(List.of("startAppeal"))
            .users(List.of("someAssignee"))
            .build();

        List<String> taskIds = searchTasks(filterSignature, roleSignature, List.of(), request);
        assertEquals(taskId, taskIds.get(0));
    }

    @Test
    void given_search_schema_then_task_role_indexes_exist_alongside_legacy_gin_index() {
        reindexTasks(taskId);

        List<String> indexDefinitions = jdbcTemplate.queryForList(
            """
                SELECT indexdef
                FROM pg_indexes
                WHERE schemaname = 'cft_task_db'
                  AND indexname IN (
                      'search_active_tasks_sort_idx',
                      'search_assignee_idx',
                      'search_available_tasks_count_idx',
                      'search_available_tasks_sort_idx',
                      'search_task_filters_idx',
                      'search_task_type_idx',
                      'task_roles_search_manage_task_lookup_idx',
                      'task_roles_search_available_task_lookup_idx'
                  )
                ORDER BY indexname
                """,
            String.class
        );
        Integer legacyGinIndexCount = jdbcTemplate.queryForObject(
            """
                SELECT COUNT(*)
                FROM pg_indexes
                WHERE schemaname = 'cft_task_db'
                  AND indexname = 'search_index'
                """,
            Integer.class
        );
        Integer replacementGinIndexCount = jdbcTemplate.queryForObject(
            """
                SELECT COUNT(*)
                FROM pg_indexes
                WHERE schemaname = 'cft_task_db'
                  AND indexname IN (
                      'search_signatures_idx',
                      'search_filter_signature_hashes_idx',
                      'search_role_signature_hashes_idx'
                  )
                """,
            Integer.class
        );
        Integer materialisedSignatureColumnCount = jdbcTemplate.queryForObject(
            """
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_schema = 'cft_task_db'
                  AND table_name = 'tasks'
                  AND column_name IN (
                      'filter_signatures',
                      'role_signatures',
                      'filter_signature_hashes',
                      'role_signature_hashes'
                  )
                """,
            Integer.class
        );
        Integer materialisedSignatureTriggerCount = jdbcTemplate.queryForObject(
            """
                SELECT COUNT(*)
                FROM pg_trigger
                WHERE tgrelid IN ('cft_task_db.tasks'::regclass, 'cft_task_db.task_roles'::regclass)
                  AND tgname IN (
                      'refresh_task_search_columns_on_tasks',
                      'refresh_task_search_columns_on_task_roles'
                  )
                """,
            Integer.class
        );
        Integer materialisedSignatureFunctionCount = jdbcTemplate.queryForObject(
            """
                SELECT COUNT(*)
                FROM pg_proc proc
                JOIN pg_namespace namespace
                  ON namespace.oid = proc.pronamespace
                WHERE namespace.nspname = 'cft_task_db'
                  AND proc.proname IN (
                      'refresh_task_search_columns',
                      'refresh_task_role_search_columns',
                      'materialise_filter_signatures',
                      'materialise_role_signatures',
                      'signature_hashes',
                      'canonical_signatures'
                  )
                """,
            Integer.class
        );
        Integer retiredPermissionTableCount = jdbcTemplate.queryForObject(
            """
                SELECT COUNT(*)
                FROM information_schema.tables
                WHERE table_schema = 'cft_task_db'
                  AND table_name = 'task_search_permissions'
                """,
            Integer.class
        );
        Integer retiredPermissionIndexCount = jdbcTemplate.queryForObject(
            """
                SELECT COUNT(*)
                FROM pg_indexes
                WHERE schemaname = 'cft_task_db'
                  AND indexname IN (
                      'task_search_permissions_authorization_lookup_idx',
                      'task_search_permissions_task_lookup_idx'
                  )
                """,
            Integer.class
        );

        assertThat(indexDefinitions)
            .hasSize(8)
            .allSatisfy(index -> assertThat(index).contains("USING btree"));
        assertThat(indexDefinitions)
            .anySatisfy(index -> assertThat(index)
                .contains("task_roles_search_available_task_lookup_idx")
                .contains("(task_id)")
                .contains("INCLUDE (role_name, authorizations)"));
        assertThat(legacyGinIndexCount).isOne();
        assertThat(replacementGinIndexCount).isZero();
        assertThat(materialisedSignatureColumnCount).isZero();
        assertThat(materialisedSignatureTriggerCount).isZero();
        assertThat(materialisedSignatureFunctionCount).isZero();
        assertThat(retiredPermissionTableCount).isZero();
        assertThat(retiredPermissionIndexCount).isZero();
    }

    @Test
    void given_search_schema_then_bucketed_gin_index_and_v2_signature_functions_exist_beside_the_legacy_ones() {
        String bucketedIndexDefinition = jdbcTemplate.queryForObject(
            """
                SELECT indexdef
                FROM pg_indexes
                WHERE schemaname = 'cft_task_db'
                  AND indexname = 'search_index_bucketed'
                """,
            String.class
        );
        List<Map<String, Object>> signatureFunctions = jdbcTemplate.queryForList(
            """
                SELECT proc.proname, lang.lanname, proc.provolatile, proc.proparallel
                FROM pg_proc proc
                JOIN pg_namespace namespace ON namespace.oid = proc.pronamespace
                JOIN pg_language lang ON lang.oid = proc.prolang
                WHERE namespace.nspname = 'cft_task_db'
                  AND proc.proname IN ('filter_signatures', 'filter_signatures_v2',
                                       'role_signatures', 'role_signatures_v2')
                ORDER BY proc.proname, proc.pronargs
                """
        );

        assertThat(bucketedIndexDefinition)
            .contains("USING gin (")
            .contains("cft_task_db.filter_signatures_v2(task_id, state, jurisdiction, role_category, work_type, "
                      + "region, location)")
            .contains("cft_task_db.role_signatures_v2(task_id, jurisdiction, region, location, case_id, "
                      + "security_classification)")
            .contains("case_id, assignee")
            .contains("get_byte(decode(md5(task_id), 'hex'::text), 0) & 15")
            .contains("AND indexed");
        assertThat(signatureFunctions)
            .extracting("proname", "lanname", "provolatile", "proparallel")
            .containsExactly(
                tuple("filter_signatures", "plpgsql", "i", "u"),
                tuple("filter_signatures_v2", "sql", "i", "s"),
                tuple("role_signatures", "plpgsql", "i", "u"),
                tuple("role_signatures_v2", "sql", "i", "s"));
    }

    @Test
    void should_use_the_same_bucket_expression_as_the_search_index_bucketed_index() {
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
    void should_produce_the_same_signatures_from_the_v2_functions_as_the_legacy_functions() {
        String privateTaskId = UUID.randomUUID().toString();
        String unmappedCategoryTaskId = UUID.randomUUID().toString();
        List<TaskResource> edgeCaseTasks = List.of(
            privateTaskWithAvailablePermissionsAndAuthorizations(privateTaskId),
            taskWithoutWorkTypeRegionOrAuthorizations(UUID.randomUUID().toString()),
            restrictedTaskWithUnmappedRoleCategoryAndNoLocation(unmappedCategoryTaskId),
            completedTaskWithoutCaseId(UUID.randomUUID().toString()),
            taskWithoutRoles(UUID.randomUUID().toString()));
        transactionHelper.doInNewTransaction(() -> taskResourceRepository.saveAll(edgeCaseTasks));

        Integer comparedTasks = jdbcTemplate.queryForObject("SELECT count(*) FROM cft_task_db.tasks", Integer.class);
        List<String> differingTasks = jdbcTemplate.queryForList(SIGNATURE_DIFFERENCES_SQL, String.class);
        Map<String, Object> baseTaskCardinalities = jdbcTemplate.queryForMap(
            """
                SELECT cardinality(cft_task_db.role_signatures(t.task_id, t.jurisdiction, t.region, t.location,
                                                               t.case_id, t.security_classification)) AS legacy,
                       cardinality(%s) AS v2,
                       (SELECT count(DISTINCT s) FROM unnest(%s) s) AS v2_distinct
                FROM cft_task_db.tasks t
                WHERE t.task_id = ?
                """.formatted(ROLE_SIGNATURES_V2, ROLE_SIGNATURES_V2),
            taskId
        );
        List<String> privateTaskRoleSignatures = jdbcTemplate.queryForList(
            "SELECT unnest(" + ROLE_SIGNATURES_V2 + ") FROM cft_task_db.tasks t WHERE t.task_id = ?",
            String.class, privateTaskId);
        List<String> unmappedCategoryFilterSignatures = jdbcTemplate.queryForList(
            "SELECT unnest(" + FILTER_SIGNATURES_V2 + ") FROM cft_task_db.tasks t WHERE t.task_id = ?",
            String.class, unmappedCategoryTaskId);

        assertThat(comparedTasks).isEqualTo(6);
        assertThat(differingTasks).isEmpty();
        // The base task has a case id, so the legacy function emitted every signature twice; v2 emits each once.
        long v2Cardinality = ((Number) baseTaskCardinalities.get("v2")).longValue();
        assertThat(v2Cardinality)
            .isPositive()
            .isEqualTo(((Number) baseTaskCardinalities.get("v2_distinct")).longValue());
        assertThat(((Number) baseTaskCardinalities.get("legacy")).longValue()).isEqualTo(2L * v2Cardinality);
        assertThat(privateTaskRoleSignatures)
            .doesNotHaveDuplicates()
            .contains(
                "IA:1:765324:tribunal-caseofficer:*:a:P:SKILL_A",
                "IA:*:*:tribunal-caseofficer:*:a:R:SKILL_B",
                "*:*:*:tribunal-caseofficer:*:r:P:*",
                "IA:*:*:tribunal-caseofficer:1623278362430499:a:P:*",
                "*:1:*:senior-tribunal-caseworker:*:r:R:*")
            .noneMatch(signature -> signature.contains(":U:"));
        assertThat(unmappedCategoryFilterSignatures)
            .hasSize(16)
            .contains("U:WA:*:routine_work:1:*", "*:*:*:*:*:*")
            .allMatch(signature -> signature.matches("^[U*]:(WA|\\*):\\*:(routine_work|\\*):(1|\\*):\\*$"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("bucketedSearchRequests")
    void should_return_the_same_page_and_count_from_bucketed_and_legacy_search_index(String description,
                                                                                     int firstResult,
                                                                                     int maxResults,
                                                                                     SearchRequest request) {
        List<String> searchableTaskIds = createSearchableTasks();
        reindexTasks(searchableTaskIds.toArray(new String[0]));
        Set<String> filterSignatures = SearchFilterSignatureBuilder.buildFilterSignatures(request);
        Set<String> roleSignatures = RoleSignatureBuilder.buildRoleSignatures(searchRoleAssignments(), request);
        List<String> excludeCaseIds = List.of(EXCLUDED_CASE_ID);

        List<String> legacyPage = taskResourceRepository.searchTasksIdsUsingSearchIndex(
            firstResult, maxResults, filterSignatures, roleSignatures, excludeCaseIds, request);
        Long legacyCount = taskResourceRepository.searchTasksCountUsingSearchIndex(
            filterSignatures, roleSignatures, excludeCaseIds, request);
        List<String> bucketedPage = taskResourceRepository.searchTasksIdsUsingBucketedSearchIndex(
            firstResult, maxResults, filterSignatures, roleSignatures, excludeCaseIds, request);
        Long bucketedCount = taskResourceRepository.searchTasksCountUsingBucketedSearchIndex(
            filterSignatures, roleSignatures, excludeCaseIds, request);

        assertThat(legacyCount).as("%s: the legacy search must match some of the tasks", description).isPositive();
        assertThat(legacyPage)
            .as("%s: legacy page size", description)
            .hasSize((int) Math.max(0, Math.min(maxResults, legacyCount - firstResult)))
            .doesNotHaveDuplicates();
        assertThat(bucketedPage).as("%s: bucketed page", description).containsExactlyElementsOf(legacyPage);
        assertThat(bucketedCount).as("%s: bucketed count", description).isEqualTo(legacyCount);
    }

    private static Stream<Arguments> bucketedSearchRequests() {
        return Stream.of(
            Arguments.of("default order first page", 0, 10, SearchRequest.builder().build()),
            Arguments.of("default order second page", 10, 10, SearchRequest.builder().build()),
            Arguments.of("default order last partial page", 30, 15, SearchRequest.builder().build()),
            Arguments.of("beyond the last page", 100, 10, SearchRequest.builder().build()),
            Arguments.of("due date descending from an offset", 5, 10,
                         requestSortedBy(SortField.DUE_DATE_CAMEL_CASE, SortOrder.DESCENDANT)),
            Arguments.of("case name then minor priority", 0, 15, SearchRequest.builder()
                .sortingParameters(List.of(
                    new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT),
                    new SortingParameter(SortField.MINOR_PRIORITY, SortOrder.DESCENDANT)))
                .build()),
            Arguments.of("case id descending", 3, 7, requestSortedBy(SortField.CASE_ID, SortOrder.DESCENDANT)),
            Arguments.of("available tasks", 0, 25,
                         SearchRequest.builder().requestContext(RequestContext.AVAILABLE_TASKS).build()),
            Arguments.of("all work for unassigned IA tasks", 0, 25, SearchRequest.builder()
                .requestContext(RequestContext.ALL_WORK)
                .jurisdictions(List.of("IA"))
                .cftTaskStates(List.of(CFTTaskState.UNASSIGNED))
                .build()),
            Arguments.of("attribute filters", 0, 25, SearchRequest.builder()
                .users(List.of("assignee-1"))
                .taskTypes(List.of("reviewAppeal"))
                .workTypes(List.of("routine_work"))
                .roleCategories(List.of(RoleCategory.JUDICIAL))
                .locations(List.of("765324"))
                .build()),
            Arguments.of("case id filter", 0, 25,
                         SearchRequest.builder().caseIds(List.of(SPECIFIC_CASE_ID, "1623278362430414")).build())
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("searchActiveTaskRoleSearches")
    void should_return_the_same_task_role_page_and_total_when_probing_only_search_active_task_roles(
        String description,
        List<TaskSearchRoleCriteria> criteria,
        int firstResult,
        int maxResults,
        SearchRequest request) {
        List<String> searchableTaskIds = createSearchableTasks();
        reindexTasks(searchableTaskIds.toArray(new String[0]));
        List<String> excludeCaseIds = List.of(EXCLUDED_CASE_ID);
        TaskRoleSearchPage unflaggedPage = taskResourceRepository.searchTasksUsingTaskRoles(
            firstResult, maxResults, criteria, excludeCaseIds, request);

        assertThat(unflaggedPage.taskIds())
            .as("%s: the search must match some of the tasks", description)
            .isNotEmpty();
        withSearchActiveFlag(searchActiveRepository ->
            assertThat(searchActiveRepository.searchTasksUsingTaskRoles(
                firstResult, maxResults, criteria, excludeCaseIds, request))
                .as("%s: page and total when probing only search_active task roles", description)
                .isEqualTo(unflaggedPage));
    }

    private static Stream<Arguments> searchActiveTaskRoleSearches() {
        return Stream.of(
            Arguments.of("read permission in the default order",
                         tribunalCaseOfficerCriteria("r", null), 0, 10, SearchRequest.builder().build()),
            Arguments.of("read permission from the second page ordered by case id",
                         tribunalCaseOfficerCriteria("r", null), 5, 10,
                         requestSortedBy(SortField.CASE_ID, SortOrder.DESCENDANT)),
            Arguments.of("manage permission for all work ordered by case name",
                         tribunalCaseOfficerCriteria("m", null), 0, 10,
                         SearchRequest.builder()
                             .requestContext(RequestContext.ALL_WORK)
                             .sortingParameters(List.of(
                                 new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT)))
                             .build()),
            Arguments.of("own and claim permission for available tasks",
                         tribunalCaseOfficerCriteria("a", "SKILL_A"), 0, 10,
                         SearchRequest.builder().requestContext(RequestContext.AVAILABLE_TASKS).build())
        );
    }

    @Test
    void should_leave_out_tasks_whose_task_roles_are_not_search_active() {
        List<String> searchableTaskIds = createSearchableTasks();
        reindexTasks(searchableTaskIds.toArray(new String[0]));
        List<TaskSearchRoleCriteria> criteria = tribunalCaseOfficerReadCriteria();
        SearchRequest request = SearchRequest.builder().build();
        TaskRoleSearchPage unflaggedPage = taskResourceRepository.searchTasksUsingTaskRoles(
            0, 50, criteria, List.of(), request);
        String inactiveTaskId = unflaggedPage.taskIds().get(0);
        List<String> remainingTaskIds = unflaggedPage.taskIds().subList(1, unflaggedPage.taskIds().size());

        withSearchActiveFlag(searchActiveRepository -> {
            jdbcTemplate.update(
                "UPDATE cft_task_db.task_roles SET search_active = false WHERE task_id = ?", inactiveTaskId);

            assertThat(searchActiveRepository.searchTasksUsingTaskRoles(0, 50, criteria, List.of(), request))
                .isEqualTo(new TaskRoleSearchPage(remainingTaskIds, unflaggedPage.totalRecords() - 1));
        });
    }

    @Test
    void should_flag_only_the_task_roles_of_assigned_and_unassigned_tasks() {
        List<TaskResource> tasks = Stream.of(CFTTaskState.UNCONFIGURED, CFTTaskState.UNASSIGNED,
                                             CFTTaskState.COMPLETED, CFTTaskState.CANCELLED,
                                             CFTTaskState.TERMINATED)
            .map(state -> createTask(UUID.randomUUID().toString(), "tribunal-caseofficer", "IA", "startAppeal",
                                     null, "1623278362430414", state))
            .toList();
        transactionHelper.doInNewTransaction(() -> taskResourceRepository.saveAll(tasks));

        withSearchActiveFlag(searchActiveRepository ->
            assertThat(jdbcTemplate.queryForList("""
                SELECT t.state::text AS state, tr.search_active
                FROM cft_task_db.tasks t
                JOIN cft_task_db.task_roles tr ON tr.task_id = t.task_id
                """))
                .extracting(row -> row.get("state"), row -> row.get("search_active"))
                .containsExactlyInAnyOrder(
                    tuple("ASSIGNED", true),
                    tuple("UNASSIGNED", true),
                    tuple("UNCONFIGURED", false),
                    tuple("COMPLETED", false),
                    tuple("CANCELLED", false),
                    tuple("TERMINATED", false)));
    }

    @Test
    void given_multiple_tasks_created_when_search_request_received_then_task_ids_are_returned() {
        String taskId2 = UUID.randomUUID().toString();
        TaskResource createdTask = createTask(taskId2, "case-manager", "IA",
            "reviewAppeal", "anotherAssignee", "1623278362430413", CFTTaskState.ASSIGNED);

        transactionHelper.doInNewTransaction(() -> taskResourceRepository.save(createdTask));

        reindexTasks(taskId, taskId2);

        Set<String> filterSignature = Set.of("*:IA:*:*:1:765324");
        Set<String> roleSignature = Set.of("IA:*:*:tribunal-caseofficer:*:r:U:*", "IA:*:*:case-manager:*:r:U:*");
        SearchRequest request = SearchRequest.builder()
            .cftTaskStates(List.of(CFTTaskState.ASSIGNED, CFTTaskState.COMPLETED))
            .caseIds(List.of("1623278362430412", "1623278362430413"))
            .taskTypes(List.of("startAppeal", "reviewAppeal"))
            .users(List.of("someAssignee", "anotherAssignee"))
            .sortingParameters(List.of(new SortingParameter(SortField.CASE_ID, SortOrder.ASCENDANT)))
            .build();

        List<String> taskIds = searchTasks(filterSignature, roleSignature, List.of(), request);
        assertEquals(2, taskIds.size());
        assertEquals(taskId, taskIds.get(0));
        assertEquals(taskId2, taskIds.get(1));
    }

    @Test
    void given_tasks_created_when_search_request_received_then_task_ids_are_returned_and_filter_by_case_id() {
        String taskId2 = UUID.randomUUID().toString();
        TaskResource createdTask = createTask(taskId2, "case-manager", "IA",
            "reviewAppeal", "anotherAssignee", "1623278362430413", CFTTaskState.ASSIGNED);

        transactionHelper.doInNewTransaction(() -> taskResourceRepository.save(createdTask));

        reindexTasks(taskId, taskId2);

        Set<String> filterSignature = Set.of("*:IA:*:*:1:765324");
        Set<String> roleSignature = Set.of("IA:*:*:tribunal-caseofficer:*:r:U:*", "IA:*:*:case-manager:*:r:U:*");
        SearchRequest request = SearchRequest.builder()
            .cftTaskStates(List.of(CFTTaskState.ASSIGNED, CFTTaskState.COMPLETED))
            .caseIds(List.of("1623278362430412"))
            .taskTypes(List.of("startAppeal", "reviewAppeal"))
            .users(List.of("someAssignee", "anotherAssignee"))
            .build();

        List<String> taskIds = searchTasks(filterSignature, roleSignature, List.of(), request);
        assertEquals(1, taskIds.size());
        assertEquals(taskId, taskIds.get(0));
    }

    @Test
    void given_tasks_created_when_search_request_received_then_task_ids_are_returned_and_filter_by_task_type() {
        String taskId2 = UUID.randomUUID().toString();
        TaskResource createdTask = createTask(taskId2, "case-manager", "IA",
            "reviewAppeal", "anotherAssignee", "1623278362430413", CFTTaskState.ASSIGNED);

        transactionHelper.doInNewTransaction(() -> taskResourceRepository.save(createdTask));

        reindexTasks(taskId, taskId2);

        Set<String> filterSignature = Set.of("*:IA:*:*:1:765324");
        Set<String> roleSignature = Set.of("IA:*:*:tribunal-caseofficer:*:r:U:*", "IA:*:*:case-manager:*:r:U:*");
        SearchRequest request = SearchRequest.builder()
            .cftTaskStates(List.of(CFTTaskState.ASSIGNED, CFTTaskState.COMPLETED))
            .caseIds(List.of("1623278362430412", "1623278362430413"))
            .taskTypes(List.of("startAppeal"))
            .users(List.of("someAssignee", "anotherAssignee"))
            .build();

        List<String> taskIds = searchTasks(filterSignature, roleSignature, List.of(), request);
        assertEquals(1, taskIds.size());
        assertEquals(taskId, taskIds.get(0));
    }

    @Test
    void given_tasks_created_when_search_request_received_then_task_ids_are_returned_and_filter_by_assignee() {
        String taskId2 = UUID.randomUUID().toString();
        TaskResource createdTask = createTask(taskId2, "case-manager", "IA",
            "reviewAppeal", "anotherAssignee", "1623278362430413", CFTTaskState.ASSIGNED);

        transactionHelper.doInNewTransaction(() -> taskResourceRepository.save(createdTask));

        reindexTasks(taskId, taskId2);

        Set<String> filterSignature = Set.of("*:IA:*:*:1:765324");
        Set<String> roleSignature = Set.of("IA:*:*:tribunal-caseofficer:*:r:U:*", "IA:*:*:case-manager:*:r:U:*");
        SearchRequest request = SearchRequest.builder()
            .cftTaskStates(List.of(CFTTaskState.ASSIGNED, CFTTaskState.COMPLETED))
            .caseIds(List.of("1623278362430412", "1623278362430413"))
            .taskTypes(List.of("startAppeal", "reviewAppeal"))
            .users(List.of("someAssignee"))
            .build();

        List<String> taskIds = searchTasks(filterSignature, roleSignature, List.of(), request);
        assertEquals(1, taskIds.size());
        assertEquals(taskId, taskIds.get(0));
    }

    @Test
    void given_tasks_created_when_search_request_received_then_task_ids_are_returned_and_filter_by_state() {
        String taskId2 = UUID.randomUUID().toString();
        TaskResource createdTask = createTask(taskId2, "case-manager", "IA",
            "reviewAppeal", "anotherAssignee", "1623278362430413", CFTTaskState.COMPLETED);

        transactionHelper.doInNewTransaction(() -> taskResourceRepository.save(createdTask));

        reindexTasks(taskId, taskId2);

        Set<String> filterSignature = Set.of("*:IA:*:*:1:765324");
        Set<String> roleSignature = Set.of("IA:*:*:tribunal-caseofficer:*:r:U:*", "IA:*:*:case-manager:*:r:U:*");
        SearchRequest request = SearchRequest.builder()
            .cftTaskStates(List.of(CFTTaskState.ASSIGNED))
            .caseIds(List.of("1623278362430412", "1623278362430413"))
            .taskTypes(List.of("startAppeal", "reviewAppeal"))
            .users(List.of("someAssignee", "anotherAssignee"))
            .build();

        List<String> taskIds = searchTasks(filterSignature, roleSignature, List.of(), request);
        assertEquals(1, taskIds.size());
        assertEquals(taskId, taskIds.get(0));
    }

    @Test
    void given_tasks_created_when_search_request_received_then_task_ids_are_returned_and_filter_by_filter_signature() {
        String taskId2 = UUID.randomUUID().toString();
        TaskResource createdTask = createTask(taskId2, "case-manager", "WA",
            "reviewAppeal", "anotherAssignee", "1623278362430413", CFTTaskState.ASSIGNED);
        transactionHelper.doInNewTransaction(() -> taskResourceRepository.save(createdTask));

        transactionHelper.doInNewTransaction(() -> taskResourceRepository.save(createdTask));

        reindexTasks(taskId, taskId2);

        Set<String> filterSignature = Set.of("*:WA:*:*:1:765324");
        Set<String> roleSignature = Set.of("IA:*:*:tribunal-caseofficer:*:r:U:*", "WA:*:*:case-manager:*:r:U:*");
        SearchRequest request = SearchRequest.builder()
            .cftTaskStates(List.of(CFTTaskState.ASSIGNED))
            .caseIds(List.of("1623278362430412", "1623278362430413"))
            .taskTypes(List.of("startAppeal", "reviewAppeal"))
            .users(List.of("someAssignee", "anotherAssignee"))
            .build();

        List<String> taskIds = searchTasks(filterSignature, roleSignature, List.of(), request);
        assertEquals(1, taskIds.size());
        assertEquals(taskId2, taskIds.get(0));
    }

    @Test
    void given_tasks_created_when_search_request_received_then_task_ids_are_returned_and_filter_by_role_signature() {
        String taskId2 = UUID.randomUUID().toString();
        TaskResource createdTask = createTask(taskId2, "case-manager", "WA",
            "reviewAppeal", "anotherAssignee", "1623278362430413", CFTTaskState.ASSIGNED);

        transactionHelper.doInNewTransaction(() -> taskResourceRepository.save(createdTask));

        reindexTasks(taskId, taskId2);

        Set<String> filterSignature = Set.of("*:WA:*:*:1:765324", "*:IA:*:*:1:765324");
        Set<String> roleSignature = Set.of("WA:*:*:case-manager:*:r:U:*");
        SearchRequest request = SearchRequest.builder()
            .cftTaskStates(List.of(CFTTaskState.ASSIGNED))
            .caseIds(List.of("1623278362430412", "1623278362430413"))
            .taskTypes(List.of("startAppeal", "reviewAppeal"))
            .users(List.of("someAssignee", "anotherAssignee"))
            .build();

        List<String> taskIds = searchTasks(filterSignature, roleSignature, List.of(), request);
        assertEquals(1, taskIds.size());
        assertEquals(taskId2, taskIds.get(0));
    }

    @Test
    void given_tasks_created_when_search_request_for_available_task_then_task_ids_without_assignee_are_returned() {
        String taskId2 = UUID.randomUUID().toString();
        TaskResource createdTask = createTask(taskId2, "case-manager", "IA",
            "reviewAppeal", null, "1623278362430413", CFTTaskState.UNASSIGNED);

        transactionHelper.doInNewTransaction(() -> taskResourceRepository.save(createdTask));

        reindexTasks(taskId, taskId2);

        Set<String> filterSignature = Set.of("*:IA:*:*:1:765324");
        Set<String> roleSignature = Set.of("IA:*:*:tribunal-caseofficer:*:r:U:*", "IA:*:*:case-manager:*:r:U:*");
        SearchRequest request = SearchRequest.builder()
            .requestContext(RequestContext.AVAILABLE_TASKS)
            .caseIds(List.of("1623278362430412", "1623278362430413"))
            .taskTypes(List.of("startAppeal", "reviewAppeal"))
            .users(List.of("someAssignee", "anotherAssignee"))
            .build();

        List<String> taskIds = searchTasks(filterSignature, roleSignature, List.of(), request);
        assertEquals(1, taskIds.size());
        assertEquals(taskId2, taskIds.get(0));
    }

    @Test
    void given_tasks_created_when_search_request_without_state_filter_then_return_only_assigned_and_unassigned_tasks() {
        String taskId2 = UUID.randomUUID().toString();
        TaskResource createdTask = createTask(taskId2, "case-manager", "IA",
            "reviewAppeal", "anotherAssignee", "1623278362430413", CFTTaskState.UNASSIGNED);

        transactionHelper.doInNewTransaction(() -> taskResourceRepository.save(createdTask));

        reindexTasks(taskId, taskId2);

        Set<String> filterSignature = Set.of("*:IA:*:*:1:765324");
        Set<String> roleSignature = Set.of("IA:*:*:tribunal-caseofficer:*:r:U:*", "IA:*:*:case-manager:*:r:U:*");
        SearchRequest request = SearchRequest.builder()
            .caseIds(List.of("1623278362430412", "1623278362430413"))
            .taskTypes(List.of("startAppeal", "reviewAppeal"))
            .users(List.of("someAssignee", "anotherAssignee"))
            .sortingParameters(List.of(new SortingParameter(SortField.CASE_ID, SortOrder.ASCENDANT)))
            .build();

        List<String> taskIds = searchTasks(filterSignature, roleSignature, List.of(), request);
        assertEquals(2, taskIds.size());
        assertEquals(taskId, taskIds.get(0));
        assertEquals(taskId2, taskIds.get(1));
    }

    @Test
    void given_tasks_created_when_search_request_with_excluded_case_id_then_tasks_from_excluded_id_is_not_returned() {
        String taskId2 = UUID.randomUUID().toString();
        TaskResource createdTask = createTask(taskId2, "case-manager", "IA",
            "reviewAppeal", "anotherAssignee", "1623278362430413", CFTTaskState.ASSIGNED);

        transactionHelper.doInNewTransaction(() -> taskResourceRepository.save(createdTask));

        reindexTasks(taskId, taskId2);

        Set<String> filterSignature = Set.of("*:IA:*:*:1:765324");
        Set<String> roleSignature = Set.of("IA:*:*:tribunal-caseofficer:*:r:U:*", "IA:*:*:case-manager:*:r:U:*");
        SearchRequest request = SearchRequest.builder()
            .cftTaskStates(List.of(CFTTaskState.ASSIGNED, CFTTaskState.COMPLETED))
            .caseIds(List.of("1623278362430412", "1623278362430413"))
            .taskTypes(List.of("startAppeal", "reviewAppeal"))
            .users(List.of("someAssignee", "anotherAssignee"))
            .build();

        List<String> taskIds = searchTasks(
            filterSignature,
            roleSignature,
            List.of("1623278362430413", "88888888888888"),
            request
        );
        assertEquals(1, taskIds.size());
        assertEquals(taskId, taskIds.get(0));
    }

    @Test
    void given_multiple_tasks_created_when_find_by_task_ids_then_return_ordered_task_list() {
        String taskId2 = UUID.randomUUID().toString();
        TaskResource createdTask = createTask(taskId2, "tribunal-caseofficer", "IA",
            "startAppeal", "someAssignee", "1623278362430412", CFTTaskState.ASSIGNED);
        createdTask.setCaseName("TestCaseB");

        transactionHelper.doInNewTransaction(() -> taskResourceRepository.save(createdTask));

        Sort sort = Sort.by(Sort.Order.asc("caseName"));
        List<TaskResource> tasksResult = taskResourceRepository.findAllByTaskIdIn(List.of(taskId), sort);
        assertEquals(1, tasksResult.size());

        sort = Sort.by(Sort.Order.asc("caseName"));
        tasksResult = taskResourceRepository.findAllByTaskIdIn(List.of(taskId, taskId2), sort);
        assertEquals(2, tasksResult.size());
        assertEquals(taskId, tasksResult.get(0).getTaskId());
        assertEquals(taskId2, tasksResult.get(1).getTaskId());
        assertEquals("TestCaseA", tasksResult.get(0).getCaseName());
        assertEquals("TestCaseB", tasksResult.get(1).getCaseName());

        sort = Sort.by(Sort.Order.desc("caseName"));
        tasksResult = taskResourceRepository.findAllByTaskIdIn(List.of(taskId, taskId2), sort);
        assertEquals(2, tasksResult.size());
        assertEquals(taskId2, tasksResult.get(0).getTaskId());
        assertEquals(taskId, tasksResult.get(1).getTaskId());
        assertEquals("TestCaseB", tasksResult.get(0).getCaseName());
        assertEquals("TestCaseA", tasksResult.get(1).getCaseName());
    }

    @Test
    void given_multiple_tasks_created_when_find_task_with_multiple_order_filed_then_return_ordered_task_list() {
        String taskId2 = UUID.randomUUID().toString();
        TaskResource createdTask = createTask(taskId2, "tribunal-caseofficer", "IA",
            "startAppeal", "someAssignee", "1623278362430412", CFTTaskState.ASSIGNED);
        createdTask.setCaseName("TestCaseB");
        createdTask.setCaseCategory("caseCategoryB");

        transactionHelper.doInNewTransaction(() -> taskResourceRepository.save(createdTask));

        String taskId3 = UUID.randomUUID().toString();
        TaskResource createdTask2 = createTask(taskId3, "tribunal-caseofficer", "IA",
            "startAppeal", "someAssignee", "1623278362430412", CFTTaskState.ASSIGNED);
        createdTask2.setCaseName("TestCaseB");
        createdTask2.setCaseCategory("caseCategoryC");

        transactionHelper.doInNewTransaction(() -> taskResourceRepository.save(createdTask2));

        Sort sort = Sort.by(Sort.Order.asc("caseName"),
            Sort.Order.desc("caseCategory"));
        List<TaskResource> tasksResult = taskResourceRepository.findAllByTaskIdIn(List.of(taskId, taskId2, taskId3),
            sort);

        assertEquals(3, tasksResult.size());
        assertEquals(taskId, tasksResult.get(0).getTaskId());
        assertEquals(taskId3, tasksResult.get(1).getTaskId());
        assertEquals(taskId2, tasksResult.get(2).getTaskId());
        assertEquals("TestCaseA", tasksResult.get(0).getCaseName());
        assertEquals("TestCaseB", tasksResult.get(1).getCaseName());
        assertEquals("TestCaseB", tasksResult.get(2).getCaseName());
        assertEquals("caseCategoryA", tasksResult.get(0).getCaseCategory());
        assertEquals("caseCategoryC", tasksResult.get(1).getCaseCategory());
        assertEquals("caseCategoryB", tasksResult.get(2).getCaseCategory());
    }

    @Test
    void given_tasks_exist_with_index_flag_false_when_find_by_index_false_then_tasks_returned() {
        String taskId2 = UUID.randomUUID().toString();
        TaskResource createdTask = createTask(taskId2, "case-manager", "IA",
            "reviewAppeal", "anotherAssignee", "1623278362430413", CFTTaskState.ASSIGNED);

        transactionHelper.doInNewTransaction(() -> {
            task.setIndexed(false);
            createdTask.setIndexed(false);
            taskResourceRepository.save(task);
            taskResourceRepository.save(createdTask);
        });

        List<TaskResource> taskResult = taskResourceRepository
            .findByIndexedFalseAndStateIn(List.of(CFTTaskState.ASSIGNED));
        assertNotNull(taskResult);
        assertEquals(2, taskResult.size());
        assertThat(List.of(taskId2, taskId)).contains(taskResult.get(0).getTaskId());
        assertThat(List.of(taskId2, taskId)).contains(taskResult.get(1).getTaskId());
    }

    @Test
    void given_tasks_exist_with_index_flag_true_when_find_by_index_false_then_tasks_not_returned() {
        String taskId2 = UUID.randomUUID().toString();
        TaskResource createdTask = createTask(taskId2, "case-manager", "IA",
            "reviewAppeal", "anotherAssignee", "1623278362430413", CFTTaskState.UNASSIGNED);

        transactionHelper.doInNewTransaction(() -> {
            task.setIndexed(true);
            createdTask.setIndexed(true);
            taskResourceRepository.save(task);
            taskResourceRepository.save(createdTask);
        });

        List<TaskResource> taskResult = taskResourceRepository
            .findByIndexedFalseAndStateIn(List.of(CFTTaskState.UNASSIGNED));

        assertNotNull(taskResult);
        assertEquals(0, taskResult.size());
    }

    @Test
    void given_tasks_exist_with_index_flag_true_when_find_by_index_true_state_completed_then_tasks_not_returned() {
        String taskId2 = UUID.randomUUID().toString();
        TaskResource createdTask = createTask(taskId2, "case-manager", "IA",
            "reviewAppeal", "anotherAssignee", "1623278362430413", CFTTaskState.COMPLETED);

        transactionHelper.doInNewTransaction(() -> {
            task.setIndexed(false);
            createdTask.setIndexed(false);
            taskResourceRepository.save(task);
            taskResourceRepository.save(createdTask);
        });

        List<TaskResource> taskResult = taskResourceRepository
            .findByIndexedFalseAndStateIn(List.of(CFTTaskState.UNASSIGNED));

        assertNotNull(taskResult);
        assertEquals(0, taskResult.size());
    }


    @Test
    void given_tasks_exist_when_get_top_5_order_by_lastUpdated_timestamp_asc_then_return_max_5_tasks_ordered() {
        taskResourceRepository.deleteAll();
        List<TaskResource> createdTasks = new ArrayList<>(6);
        createdTasks.add(createTask(UUID.randomUUID().toString(),
            OffsetDateTime.parse("2021-05-09T20:15:45.345875+01:00")));
        createdTasks.add(createTask(UUID.randomUUID().toString(),
            OffsetDateTime.parse("2021-05-09T20:15:46.345875+01:00")));
        createdTasks.add(createTask(UUID.randomUUID().toString(),
            OffsetDateTime.parse("2021-05-09T20:15:47.345875+01:00")));
        createdTasks.add(createTask(UUID.randomUUID().toString(),
            OffsetDateTime.parse("2021-05-09T20:15:48.345875+01:00")));
        createdTasks.add(createTask(UUID.randomUUID().toString(),
            OffsetDateTime.parse("2021-05-09T20:15:49.345875+01:00")));
        createdTasks.add(createTask(UUID.randomUUID().toString(),
            OffsetDateTime.parse("2021-05-09T20:15:50.345875+01:00")));

        taskResourceRepository.saveAll(createdTasks);

        List<TaskResource> results = taskResourceRepository.findTop5ByOrderByLastUpdatedTimestampDesc();
        assertEquals(5, results.size());
        assertTrue(results.get(0).getLastUpdatedTimestamp()
            .isEqual(OffsetDateTime.parse("2021-05-09T20:15:50.345875+01:00")));
        assertTrue(results.get(1).getLastUpdatedTimestamp()
            .isEqual(OffsetDateTime.parse("2021-05-09T20:15:49.345875+01:00")));
        assertTrue(results.get(2).getLastUpdatedTimestamp()
            .isEqual(OffsetDateTime.parse("2021-05-09T20:15:48.345875+01:00")));
        assertTrue(results.get(3).getLastUpdatedTimestamp()
            .isEqual(OffsetDateTime.parse("2021-05-09T20:15:47.345875+01:00")));
        assertTrue(results.get(4).getLastUpdatedTimestamp()
            .isEqual(OffsetDateTime.parse("2021-05-09T20:15:46.345875+01:00")));

    }

    @ParameterizedTest(name = "requested states {0} return active states {1}")
    @MethodSource("taskRoleSearchStates")
    void should_intersect_requested_states_with_active_states_for_task_role_page_and_count(
        List<CFTTaskState> requestedStates, List<CFTTaskState> expectedStates) {
        TaskResource unassigned = createTask("unassigned-task", "tribunal-caseofficer", "IA",
            "startAppeal", null, "1623278362430413", CFTTaskState.UNASSIGNED);
        TaskResource completed = createTask("completed-task", "tribunal-caseofficer", "IA",
            "startAppeal", null, "1623278362430411", CFTTaskState.COMPLETED);
        transactionHelper.doInNewTransaction(() -> taskResourceRepository.saveAll(List.of(unassigned, completed)));
        reindexTasks(taskId, unassigned.getTaskId(), completed.getTaskId());
        List<TaskSearchRoleCriteria> criteria = List.of(
            new TaskSearchRoleCriteria("IA", null, null, "tribunal-caseofficer", null, "r", "U", null)
        );
        SearchRequest request = SearchRequest.builder()
            .cftTaskStates(requestedStates)
            .sortingParameters(List.of(new SortingParameter(SortField.CASE_ID, SortOrder.ASCENDANT)))
            .build();
        Map<CFTTaskState, String> taskIdsByState = Map.of(
            CFTTaskState.ASSIGNED, taskId, CFTTaskState.UNASSIGNED, unassigned.getTaskId());
        List<String> expectedIds = expectedStates.stream().map(taskIdsByState::get).toList();

        assertThat(taskResourceRepository.searchTasksIdsUsingTaskRoles(0, 25, criteria, List.of(), request))
            .containsExactlyElementsOf(expectedIds);
        assertThat(taskResourceRepository.searchTasksCountUsingTaskRoles(criteria, List.of(), request))
            .isEqualTo(expectedIds.size());
    }

    private static Stream<Arguments> taskRoleSearchStates() {
        List<CFTTaskState> activeStates = List.of(CFTTaskState.ASSIGNED, CFTTaskState.UNASSIGNED);
        return Stream.of(
            Arguments.of(null, activeStates),
            Arguments.of(List.of(), activeStates),
            Arguments.of(List.of(CFTTaskState.ASSIGNED), List.of(CFTTaskState.ASSIGNED)),
            Arguments.of(List.of(CFTTaskState.UNASSIGNED), List.of(CFTTaskState.UNASSIGNED)),
            Arguments.of(activeStates, activeStates),
            Arguments.of(List.of(CFTTaskState.UNASSIGNED, CFTTaskState.UNASSIGNED),
                List.of(CFTTaskState.UNASSIGNED)),
            Arguments.of(List.of(CFTTaskState.UNASSIGNED, CFTTaskState.ASSIGNED, CFTTaskState.UNASSIGNED),
                activeStates),
            Arguments.of(List.of(CFTTaskState.COMPLETED, CFTTaskState.UNASSIGNED),
                List.of(CFTTaskState.UNASSIGNED)),
            Arguments.of(List.of(CFTTaskState.UNASSIGNED, CFTTaskState.COMPLETED, CFTTaskState.ASSIGNED),
                activeStates),
            Arguments.of(List.of(CFTTaskState.COMPLETED), List.of()),
            Arguments.of(List.of(CFTTaskState.COMPLETED, CFTTaskState.CANCELLED), List.of())
        );
    }

    @Test
    void should_filter_available_task_role_page_and_count_by_assignee_without_forcing_unassigned_state() {
        TaskResource assignedWithoutAssignee = createTask("assigned-without-assignee", "tribunal-caseofficer", "IA",
            "startAppeal", null, "1623278362430413", CFTTaskState.ASSIGNED);
        TaskResource unassignedWithoutAssignee = createTask("unassigned-without-assignee", "tribunal-caseofficer", "IA",
            "startAppeal", null, "1623278362430414", CFTTaskState.UNASSIGNED);
        TaskResource unassignedWithAssignee = createTask("unassigned-with-assignee", "tribunal-caseofficer", "IA",
            "startAppeal", "someAssignee", "1623278362430415", CFTTaskState.UNASSIGNED);
        TaskResource completedWithoutAssignee = createTask("completed-without-assignee", "tribunal-caseofficer", "IA",
            "startAppeal", null, "1623278362430411", CFTTaskState.COMPLETED);
        transactionHelper.doInNewTransaction(() -> taskResourceRepository.saveAll(List.of(
            assignedWithoutAssignee, unassignedWithoutAssignee, unassignedWithAssignee, completedWithoutAssignee)));
        jdbcTemplate.update("UPDATE cft_task_db.task_roles SET own = true, claim = true");
        reindexTasks(taskId, assignedWithoutAssignee.getTaskId(), unassignedWithoutAssignee.getTaskId(),
            unassignedWithAssignee.getTaskId(), completedWithoutAssignee.getTaskId());
        List<TaskSearchRoleCriteria> criteria = List.of(
            new TaskSearchRoleCriteria("IA", null, null, "tribunal-caseofficer", null, "a", "U", "STANDARD")
        );
        SearchRequest request = SearchRequest.builder()
            .requestContext(RequestContext.AVAILABLE_TASKS)
            .sortingParameters(List.of(new SortingParameter(SortField.CASE_ID, SortOrder.ASCENDANT)))
            .build();

        assertThat(taskResourceRepository.searchTasksIdsUsingTaskRoles(0, 25, criteria, List.of(), request))
            .containsExactly(assignedWithoutAssignee.getTaskId(), unassignedWithoutAssignee.getTaskId());
        assertThat(taskResourceRepository.searchTasksCountUsingTaskRoles(criteria, List.of(), request)).isEqualTo(2L);
    }

    @Test
    void should_page_and_count_task_roles_once_with_duplicate_roles_and_overlapping_scopes() {
        TaskResource second = createTask("second-task", "tribunal-caseofficer", "IA",
            "startAppeal", "someAssignee", "second-case", CFTTaskState.ASSIGNED);
        second.setMinorPriority(1);
        TaskResource third = createTask("third-task", "tribunal-caseofficer", "IA",
            "startAppeal", "someAssignee", "third-case", CFTTaskState.ASSIGNED);
        third.setMinorPriority(2);
        transactionHelper.doInNewTransaction(() -> taskResourceRepository.saveAll(List.of(second, third)));
        jdbcTemplate.update("""
            INSERT INTO cft_task_db.task_roles (task_role_id, task_id, role_name, read)
            VALUES (?, ?, 'tribunal-caseofficer', true)
            """, UUID.randomUUID(), taskId);
        reindexTasks(taskId, second.getTaskId(), third.getTaskId());
        List<TaskSearchRoleCriteria> criteria = List.of(
            new TaskSearchRoleCriteria("IA", null, null, "tribunal-caseofficer", null, "r", "U", null),
            new TaskSearchRoleCriteria("IA", "1", "765324", "tribunal-caseofficer", null, "r", "U", null)
        );
        SearchRequest request = SearchRequest.builder().jurisdictions(List.of("IA")).build();

        assertThat(taskResourceRepository.searchTasksCountUsingTaskRoles(criteria, List.of(), request)).isEqualTo(3L);
        assertThat(taskResourceRepository.searchTasksIdsUsingTaskRoles(0, 2, criteria, List.of(), request))
            .containsExactly(taskId, second.getTaskId());
        assertThat(taskResourceRepository.searchTasksIdsUsingTaskRoles(2, 2, criteria, List.of(), request))
            .containsExactly(third.getTaskId());
        assertThat(taskResourceRepository.searchTasksIdsUsingTaskRoles(3, 2, criteria, List.of(), request)).isEmpty();
        assertThat(taskResourceRepository.searchTasksCountUsingTaskRoles(criteria, List.of("second-case"), request))
            .isEqualTo(2L);
        assertThat(taskResourceRepository.searchTasksIdsUsingTaskRoles(
            0, 2, criteria, List.of("second-case"), request)).containsExactly(taskId, third.getTaskId());
    }

    @ParameterizedTest
    @CsvSource(value = {
        "NULL, 1",
        "{}, 1",
        "{*}, 1",
        "{skill-1}, 1",
        "{skill-2}, 0",
        "{NULL}, 0"
    }, nullValues = "NULL")
    void should_match_task_role_page_and_count_authorizations(String authorizations, long expectedCount) {
        jdbcTemplate.update("UPDATE cft_task_db.tasks SET state = 'UNASSIGNED', assignee = NULL WHERE task_id = ?",
            taskId);
        jdbcTemplate.update("""
            UPDATE cft_task_db.task_roles
            SET own = true, claim = true, authorizations = CAST(? AS text[])
            WHERE task_id = ?
            """, authorizations, taskId);
        reindexTasks(taskId);
        List<TaskSearchRoleCriteria> criteria = List.of(
            new TaskSearchRoleCriteria("IA", null, null, "tribunal-caseofficer", null, "a", "U", null),
            new TaskSearchRoleCriteria("IA", null, null, "tribunal-caseofficer", null, "a", "U", "skill-1")
        );
        SearchRequest request = SearchRequest.builder().requestContext(RequestContext.AVAILABLE_TASKS).build();
        List<String> expectedIds = expectedCount == 1 ? List.of(taskId) : List.of();

        assertThat(taskResourceRepository.searchTasksIdsUsingTaskRoles(0, 25, criteria, List.of(), request))
            .containsExactlyElementsOf(expectedIds);
        assertThat(taskResourceRepository.searchTasksCountUsingTaskRoles(criteria, List.of(), request))
            .isEqualTo(expectedCount);
    }

    @Test
    void should_keep_task_role_names_correlated_with_case_scopes_without_request_filters() {
        TaskResource matching = createTask("matching-scope-task", "case-manager", "IA",
            "startAppeal", "someAssignee", task.getCaseId(), CFTTaskState.ASSIGNED);
        TaskResource mismatched = createTask("mismatched-scope-task", "case-manager", "IA",
            "startAppeal", "someAssignee", "other-case", CFTTaskState.ASSIGNED);
        transactionHelper.doInNewTransaction(() -> taskResourceRepository.saveAll(List.of(matching, mismatched)));
        reindexTasks(taskId, matching.getTaskId(), mismatched.getTaskId());
        List<TaskSearchRoleCriteria> criteria = List.of(
            new TaskSearchRoleCriteria("IA", null, null, "case-manager", task.getCaseId(), "r", "U", null),
            new TaskSearchRoleCriteria("IA", null, null, "tribunal-caseofficer", "other-case", "r", "U", null)
        );
        SearchRequest request = SearchRequest.builder().build();

        assertThat(taskResourceRepository.searchTasksIdsUsingTaskRoles(0, 25, criteria, List.of(), request))
            .containsExactly(matching.getTaskId());
        assertThat(taskResourceRepository.searchTasksCountUsingTaskRoles(criteria, List.of(), request)).isEqualTo(1L);
    }

    @Test
    void should_preserve_case_role_authorization_bypass_in_task_role_page_and_count() {
        jdbcTemplate.update("UPDATE cft_task_db.tasks SET state = 'UNASSIGNED', assignee = NULL WHERE task_id = ?",
            taskId);
        jdbcTemplate.update("""
            UPDATE cft_task_db.task_roles
            SET own = true, claim = true, authorizations = ARRAY['skill-not-held']
            WHERE task_id = ?
            """, taskId);
        reindexTasks(taskId);
        List<TaskSearchRoleCriteria> criteria = List.of(
            new TaskSearchRoleCriteria("IA", null, null, "tribunal-caseofficer",
                task.getCaseId(), "a", "U", null)
        );
        SearchRequest request = SearchRequest.builder().requestContext(RequestContext.AVAILABLE_TASKS).build();

        assertThat(taskResourceRepository.searchTasksIdsUsingTaskRoles(0, 25, criteria, List.of(), request))
            .containsExactly(taskId);
        assertThat(taskResourceRepository.searchTasksCountUsingTaskRoles(criteria, List.of(), request)).isEqualTo(1L);
    }

    @Test
    void should_return_case_name_sorted_task_role_page_and_total_matching_separate_page_and_count() {
        TaskResource alphaLate = createSortableTask("alpha-late", "1623278362430414", "Alpha", 2);
        TaskResource alphaEarly = createSortableTask("alpha-early", "1623278362430413", "Alpha", 1);
        TaskResource bravo = createSortableTask("bravo", "1623278362430415", "Bravo", 0);
        TaskResource charlie = createSortableTask("charlie", "1623278362430416", "Charlie", 0);
        transactionHelper.doInNewTransaction(() ->
            taskResourceRepository.saveAll(List.of(alphaLate, alphaEarly, bravo, charlie)));
        reindexTasks(taskId, "alpha-late", "alpha-early", "bravo", "charlie");
        List<TaskSearchRoleCriteria> criteria = tribunalCaseOfficerReadCriteria();
        SearchRequest request = requestSortedBy(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT);

        TaskRoleSearchPage firstPage = taskResourceRepository.searchTasksUsingTaskRoles(
            0, 2, criteria, List.of(), request);
        TaskRoleSearchPage secondPage = taskResourceRepository.searchTasksUsingTaskRoles(
            2, 2, criteria, List.of(), request);
        TaskRoleSearchPage lastPage = taskResourceRepository.searchTasksUsingTaskRoles(
            4, 2, criteria, List.of(), request);

        assertThat(firstPage).isEqualTo(new TaskRoleSearchPage(List.of("alpha-early", "alpha-late"), 5L));
        assertThat(secondPage).isEqualTo(new TaskRoleSearchPage(List.of("bravo", "charlie"), 5L));
        assertThat(lastPage).isEqualTo(new TaskRoleSearchPage(List.of(taskId), 5L));
        assertMatchesSeparatePageAndCount(firstPage, 0, 2, criteria, List.of(), request);
        assertMatchesSeparatePageAndCount(secondPage, 2, 2, criteria, List.of(), request);
        assertMatchesSeparatePageAndCount(lastPage, 4, 2, criteria, List.of(), request);
    }

    @Test
    void should_return_descending_case_name_sorted_task_role_page_with_tie_breaks_on_default_order() {
        TaskResource alphaLate = createSortableTask("alpha-late", "1623278362430414", "Alpha", 2);
        TaskResource alphaEarly = createSortableTask("alpha-early", "1623278362430413", "Alpha", 1);
        transactionHelper.doInNewTransaction(() -> taskResourceRepository.saveAll(List.of(alphaLate, alphaEarly)));
        reindexTasks(taskId, "alpha-late", "alpha-early");
        List<TaskSearchRoleCriteria> criteria = tribunalCaseOfficerReadCriteria();
        SearchRequest request = requestSortedBy(SortField.CASE_NAME_CAMEL_CASE, SortOrder.DESCENDANT);

        TaskRoleSearchPage page = taskResourceRepository.searchTasksUsingTaskRoles(
            0, 25, criteria, List.of(), request);

        assertThat(page).isEqualTo(new TaskRoleSearchPage(List.of(taskId, "alpha-early", "alpha-late"), 3L));
        assertMatchesSeparatePageAndCount(page, 0, 25, criteria, List.of(), request);
    }

    @Test
    void should_apply_filters_and_exclusions_to_case_name_sorted_task_role_page_and_total() {
        TaskResource alpha = createSortableTask("alpha", "1623278362430413", "Alpha", 0);
        TaskResource excluded = createSortableTask("excluded", "1623278362430414", "Bravo", 0);
        TaskResource otherJurisdiction = createTask("other-jurisdiction", "tribunal-caseofficer", "SSCS",
            "startAppeal", "someAssignee", "1623278362430415", CFTTaskState.ASSIGNED);
        otherJurisdiction.setCaseName("Charlie");
        transactionHelper.doInNewTransaction(() ->
            taskResourceRepository.saveAll(List.of(alpha, excluded, otherJurisdiction)));
        reindexTasks(taskId, "alpha", "excluded", "other-jurisdiction");
        List<TaskSearchRoleCriteria> criteria = List.of(
            new TaskSearchRoleCriteria(null, null, null, "tribunal-caseofficer", null, "r", "U", null)
        );
        SearchRequest request = SearchRequest.builder()
            .jurisdictions(List.of("IA"))
            .sortingParameters(List.of(new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT)))
            .build();
        List<String> excludeCaseIds = List.of("1623278362430414");

        TaskRoleSearchPage page = taskResourceRepository.searchTasksUsingTaskRoles(
            0, 25, criteria, excludeCaseIds, request);

        assertThat(page).isEqualTo(new TaskRoleSearchPage(List.of("alpha", taskId), 2L));
        assertMatchesSeparatePageAndCount(page, 0, 25, criteria, excludeCaseIds, request);
    }

    @Test
    void should_return_default_ordered_task_role_page_with_total_count() {
        TaskResource second = createSortableTask("second-task", "1623278362430413", "TestCaseA", 1);
        TaskResource third = createSortableTask("third-task", "1623278362430414", "TestCaseA", 2);
        transactionHelper.doInNewTransaction(() -> taskResourceRepository.saveAll(List.of(second, third)));
        reindexTasks(taskId, "second-task", "third-task");
        List<TaskSearchRoleCriteria> criteria = tribunalCaseOfficerReadCriteria();
        SearchRequest request = SearchRequest.builder().build();

        TaskRoleSearchPage firstPage = taskResourceRepository.searchTasksUsingTaskRoles(
            0, 2, criteria, List.of(), request);
        TaskRoleSearchPage lastPage = taskResourceRepository.searchTasksUsingTaskRoles(
            2, 2, criteria, List.of(), request);

        assertThat(firstPage).isEqualTo(new TaskRoleSearchPage(List.of(taskId, "second-task"), 3L));
        assertThat(lastPage).isEqualTo(new TaskRoleSearchPage(List.of("third-task"), 3L));
        assertMatchesSeparatePageAndCount(firstPage, 0, 2, criteria, List.of(), request);
        assertMatchesSeparatePageAndCount(lastPage, 2, 2, criteria, List.of(), request);
    }

    @Test
    void should_return_case_id_ordered_task_role_page_with_total_count() {
        TaskResource second = createSortableTask("second-task", "1623278362430413", "TestCaseA", 0);
        TaskResource third = createSortableTask("third-task", "1623278362430414", "TestCaseA", 0);
        transactionHelper.doInNewTransaction(() -> taskResourceRepository.saveAll(List.of(second, third)));
        reindexTasks(taskId, "second-task", "third-task");
        List<TaskSearchRoleCriteria> criteria = tribunalCaseOfficerReadCriteria();
        SearchRequest request = requestSortedBy(SortField.CASE_ID, SortOrder.DESCENDANT);

        TaskRoleSearchPage page = taskResourceRepository.searchTasksUsingTaskRoles(
            0, 2, criteria, List.of(), request);

        assertThat(page).isEqualTo(new TaskRoleSearchPage(List.of("third-task", "second-task"), 3L));
        assertMatchesSeparatePageAndCount(page, 0, 2, criteria, List.of(), request);
    }

    @ParameterizedTest(name = "{0} returns the empty page when no task matches the roles")
    @MethodSource("taskRoleSortings")
    void should_return_empty_task_role_page_when_no_task_matches_the_roles(String description,
                                                                           List<SortingParameter> sortingParameters) {
        reindexTasks(taskId);
        List<TaskSearchRoleCriteria> criteria = List.of(
            new TaskSearchRoleCriteria("IA", null, null, "unknown-role", null, "r", "U", null)
        );
        SearchRequest request = SearchRequest.builder().sortingParameters(sortingParameters).build();

        TaskRoleSearchPage page = taskResourceRepository.searchTasksUsingTaskRoles(
            0, 25, criteria, List.of(), request);

        assertThat(page).isEqualTo(TaskRoleSearchPage.EMPTY);
    }

    @ParameterizedTest(name = "{0} returns the empty page beyond the last page")
    @MethodSource("taskRoleSortings")
    void should_return_empty_task_role_page_beyond_the_last_page(String description,
                                                                 List<SortingParameter> sortingParameters) {
        reindexTasks(taskId);
        SearchRequest request = SearchRequest.builder().sortingParameters(sortingParameters).build();

        TaskRoleSearchPage page = taskResourceRepository.searchTasksUsingTaskRoles(
            25, 25, tribunalCaseOfficerReadCriteria(), List.of(), request);

        assertThat(page).isEqualTo(TaskRoleSearchPage.EMPTY);
    }

    private static Stream<Arguments> taskRoleSortings() {
        return Stream.of(
            Arguments.of("default order", List.of()),
            Arguments.of("leading case_id", List.of(new SortingParameter(SortField.CASE_ID, SortOrder.DESCENDANT))),
            Arguments.of("leading case_name",
                List.of(new SortingParameter(SortField.CASE_NAME_CAMEL_CASE, SortOrder.ASCENDANT)))
        );
    }

    private void assertMatchesSeparatePageAndCount(TaskRoleSearchPage page,
                                                   int firstResult,
                                                   int maxResults,
                                                   List<TaskSearchRoleCriteria> criteria,
                                                   List<String> excludeCaseIds,
                                                   SearchRequest request) {
        assertThat(page.taskIds()).containsExactlyElementsOf(taskResourceRepository.searchTasksIdsUsingTaskRoles(
            firstResult, maxResults, criteria, excludeCaseIds, request));
        assertThat(page.totalRecords()).isEqualTo(
            taskResourceRepository.searchTasksCountUsingTaskRoles(criteria, excludeCaseIds, request));
    }

    private static List<TaskSearchRoleCriteria> tribunalCaseOfficerReadCriteria() {
        return List.of(new TaskSearchRoleCriteria("IA", null, null, "tribunal-caseofficer", null, "r", "U", null));
    }

    private static List<TaskSearchRoleCriteria> tribunalCaseOfficerCriteria(String permission,
                                                                             String authorization) {
        return List.of(new TaskSearchRoleCriteria(
            "IA", null, null, "tribunal-caseofficer", null, permission, "U", authorization));
    }

    /**
     * Runs the assertions with a repository that probes only search_active task roles, inside a transaction
     * that first applies the clone flag script and is always rolled back, so neither the column nor the
     * flags outlive the test.
     */
    private void withSearchActiveFlag(Consumer<TaskResourceCustomRepositoryImpl> assertions) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
                ScriptUtils.executeSqlScript(connection, new ClassPathResource(SEARCH_ACTIVE_FLAG_SCRIPT));
                return null;
            });
            TaskResourceCustomRepositoryImpl searchActiveRepository = new TaskResourceCustomRepositoryImpl(true);
            searchActiveRepository.setEntityManager(entityManager);
            assertions.accept(searchActiveRepository);
        });
    }

    private static SearchRequest requestSortedBy(SortField sortField, SortOrder sortOrder) {
        return SearchRequest.builder().sortingParameters(List.of(new SortingParameter(sortField, sortOrder))).build();
    }

    private TaskResource createSortableTask(String taskId, String caseId, String caseName, int minorPriority) {
        TaskResource sortableTask = createTask(taskId, "tribunal-caseofficer", "IA",
            "startAppeal", "someAssignee", caseId, CFTTaskState.ASSIGNED);
        sortableTask.setCaseName(caseName);
        sortableTask.setMinorPriority(minorPriority);
        return sortableTask;
    }

    private void checkTaskWasSaved(String taskId) {
        assertTrue(taskResourceRepository.getByTaskId(taskId).isPresent());
    }

    private void reindexTasks(String... taskIds) {
        transactionHelper.doInNewTransaction(() -> {
            for (String id : taskIds) {
                TaskResource taskToIndex = taskResourceRepository.findById(id).orElseThrow();
                taskToIndex.setIndexed(true);
                taskResourceRepository.save(taskToIndex);
            }
        });
    }

    private List<String> searchTasks(Set<String> filterSignatures,
                                     Set<String> roleSignatures,
                                     List<String> excludeCaseIds,
                                     SearchRequest searchRequest) {
        return taskResourceRepository.searchTasksIdsUsingTaskRoles(
            0,
            25,
            toRoleCriteria(roleSignatures),
            excludeCaseIds,
            withFilterCriteria(searchRequest, filterSignatures)
        );
    }

    private SearchRequest withFilterCriteria(SearchRequest searchRequest, Set<String> filterSignatures) {
        SearchFilterCriteria filterCriteria = SearchFilterCriteria.from(filterSignatures);
        return SearchRequest.builder()
            .cftTaskStates(searchRequest.getCftTaskStates())
            .jurisdictions(defaultIfEmpty(searchRequest.getJurisdictions(), filterCriteria.jurisdictions()))
            .locations(defaultIfEmpty(searchRequest.getLocations(), filterCriteria.locations()))
            .regions(defaultIfEmpty(searchRequest.getRegions(), filterCriteria.regions()))
            .caseIds(searchRequest.getCaseIds())
            .users(searchRequest.getUsers())
            .taskTypes(searchRequest.getTaskTypes())
            .workTypes(defaultIfEmpty(searchRequest.getWorkTypes(), filterCriteria.workTypes()))
            .roleCategories(defaultIfEmpty(searchRequest.getRoleCategories(), filterCriteria.roleCategories()))
            .requestContext(requestContext(searchRequest))
            .sortingParameters(searchRequest.getSortingParameters())
            .build();
    }

    private <T> List<T> defaultIfEmpty(List<T> existingValues, List<T> defaultValues) {
        return existingValues == null || existingValues.isEmpty() ? defaultValues : existingValues;
    }

    private RequestContext requestContext(SearchRequest searchRequest) {
        if (searchRequest.isAvailableTasksOnly()) {
            return RequestContext.AVAILABLE_TASKS;
        } else if (searchRequest.isAllWork()) {
            return RequestContext.ALL_WORK;
        }
        return null;
    }

    private List<TaskSearchRoleCriteria> toRoleCriteria(Set<String> roleSignatures) {
        return roleSignatures.stream()
            .map(this::toRoleCriteria)
            .toList();
    }

    private TaskSearchRoleCriteria toRoleCriteria(String roleSignature) {
        String[] parts = roleSignature.split(":", 8);
        return new TaskSearchRoleCriteria(
            nullIfWildcard(parts[0]),
            nullIfWildcard(parts[1]),
            nullIfWildcard(parts[2]),
            parts[3],
            nullIfWildcard(parts[4]),
            parts[5],
            parts[6],
            nullIfWildcard(parts[7])
        );
    }

    private String nullIfWildcard(String value) {
        return "*".equals(value) ? null : value;
    }

    private record SearchFilterCriteria(List<String> jurisdictions,
                                        List<RoleCategory> roleCategories,
                                        List<String> workTypes,
                                        List<String> regions,
                                        List<String> locations) {

        private static SearchFilterCriteria from(Set<String> filterSignatures) {
            Set<String> jurisdictions = new LinkedHashSet<>();
            Set<RoleCategory> roleCategories = new LinkedHashSet<>();
            Set<String> workTypes = new LinkedHashSet<>();
            Set<String> regions = new LinkedHashSet<>();
            Set<String> locations = new LinkedHashSet<>();

            for (String filterSignature : filterSignatures) {
                String[] parts = filterSignature.split(":", -1);
                addIfConstrained(jurisdictions, parts[1]);
                if (!"*".equals(parts[2])) {
                    roleCategories.add(expandRoleCategory(parts[2]));
                }
                addIfConstrained(workTypes, parts[3]);
                addIfConstrained(regions, parts[4]);
                addIfConstrained(locations, parts[5]);
            }

            return new SearchFilterCriteria(
                List.copyOf(jurisdictions),
                List.copyOf(roleCategories),
                List.copyOf(workTypes),
                List.copyOf(regions),
                List.copyOf(locations)
            );
        }

        private static void addIfConstrained(Set<String> values, String value) {
            if (!"*".equals(value)) {
                values.add(value);
            }
        }

        private static RoleCategory expandRoleCategory(String value) {
            return switch (value) {
                case "J" -> RoleCategory.JUDICIAL;
                case "L" -> RoleCategory.LEGAL_OPERATIONS;
                case "A" -> RoleCategory.ADMIN;
                case "C" -> RoleCategory.CTSC;
                case "E" -> RoleCategory.ENFORCEMENT;
                default -> throw new IllegalArgumentException("Invalid filter role category: " + value);
            };
        }
    }

    /**
     * Forty open tasks spread over jurisdictions, states, assignees, cases, priorities, dates and permissions,
     * so that pages, counts and sorts have ties to break and every task_id hash bucket is likely to be used.
     */
    private List<String> createSearchableTasks() {
        List<TaskResource> tasks = new ArrayList<>();
        for (int index = 0; index < 40; index++) {
            String id = UUID.randomUUID().toString();
            boolean unassigned = index % 3 == 0;
            TaskResource task = createTask(id, "tribunal-caseofficer", index % 5 == 0 ? "WA" : "IA",
                index % 2 == 0 ? "startAppeal" : "reviewAppeal",
                unassigned ? null : "assignee-" + (index % 2),
                "16232783624304" + (10 + index % 7),
                unassigned ? CFTTaskState.UNASSIGNED : CFTTaskState.ASSIGNED);
            task.setCaseName("Case " + (char) ('A' + index % 5));
            task.setRoleCategory(index % 6 == 0 ? "LEGAL_OPERATIONS" : "JUDICIAL");
            task.setMajorPriority(5000 - index % 3 * 1000);
            task.setMinorPriority(index % 4);
            task.setPriorityDate(SEARCHABLE_TASKS_BASE_TIME.plusHours(index % 10));
            task.setDueDateTime(SEARCHABLE_TASKS_BASE_TIME.plusDays(index % 6));
            if (index % 8 == 0) {
                task.setWorkTypeResource(null);
            }
            if (index % 9 == 0) {
                task.setLocation("123456");
            }
            Set<TaskRoleResource> roles = new LinkedHashSet<>();
            roles.add(taskRole(id, "tribunal-caseofficer", true, index % 2 == 0, unassigned,
                               index % 2 == 0 ? new String[]{"SKILL_A"} : new String[0]));
            if (index % 3 == 1) {
                roles.add(taskRole(id, "hearing-judge", true, false, false, new String[0]));
            }
            if (index % 7 == 2) {
                roles.add(taskRole(id, "case-manager", true, true, false, new String[0]));
            }
            task.setTaskRoleResources(roles);
            tasks.add(task);
        }
        transactionHelper.doInNewTransaction(() -> taskResourceRepository.saveAll(tasks));
        return tasks.stream().map(TaskResource::getTaskId).toList();
    }

    private static List<RoleAssignment> searchRoleAssignments() {
        return List.of(
            roleAssignment("tribunal-caseofficer", GrantType.STANDARD,
                           Map.of(RoleAttributeDefinition.JURISDICTION.value(), "IA"), List.of("SKILL_A")),
            roleAssignment("hearing-judge", GrantType.STANDARD,
                           Map.of(RoleAttributeDefinition.JURISDICTION.value(), "IA",
                                  RoleAttributeDefinition.REGION.value(), "1"), List.of()),
            roleAssignment("case-manager", GrantType.SPECIFIC,
                           Map.of(RoleAttributeDefinition.JURISDICTION.value(), "IA",
                                  RoleAttributeDefinition.CASE_ID.value(), SPECIFIC_CASE_ID), List.of()),
            roleAssignment("conflict-of-interest", GrantType.EXCLUDED,
                           Map.of(RoleAttributeDefinition.CASE_ID.value(), EXCLUDED_CASE_ID), List.of())
        );
    }

    private static RoleAssignment roleAssignment(String roleName,
                                                 GrantType grantType,
                                                 Map<String, String> attributes,
                                                 List<String> authorisations) {
        return RoleAssignment.builder()
            .roleName(roleName)
            .classification(Classification.PUBLIC)
            .grantType(grantType)
            .attributes(attributes)
            .authorisations(authorisations)
            .build();
    }

    private TaskResource privateTaskWithAvailablePermissionsAndAuthorizations(String id) {
        TaskResource edgeCaseTask = createTask(id, "tribunal-caseofficer", "IA", "startAppeal", null,
                                               "1623278362430499", CFTTaskState.UNASSIGNED);
        edgeCaseTask.setSecurityClassification(SecurityClassification.PRIVATE);
        edgeCaseTask.setTaskRoleResources(Set.of(
            taskRole(id, "tribunal-caseofficer", true, true, true, new String[]{"SKILL_A", "SKILL_B"}),
            taskRole(id, "senior-tribunal-caseworker", true, false, false, new String[0])));
        return edgeCaseTask;
    }

    private TaskResource taskWithoutWorkTypeRegionOrAuthorizations(String id) {
        TaskResource edgeCaseTask = createTask(id, "case-manager", "IA", "reviewAppeal", "someAssignee",
                                               "1623278362430498", CFTTaskState.ASSIGNED);
        edgeCaseTask.setWorkTypeResource(null);
        edgeCaseTask.setRegion(null);
        edgeCaseTask.setTaskRoleResources(Set.of(
            taskRole(id, "case-manager", true, true, false, null),
            taskRole(id, "hearing-judge", false, false, true, null)));
        return edgeCaseTask;
    }

    private TaskResource restrictedTaskWithUnmappedRoleCategoryAndNoLocation(String id) {
        TaskResource edgeCaseTask = createTask(id, "tribunal-caseofficer", "WA", "processApplication", null,
                                               "1623278362430497", CFTTaskState.UNASSIGNED);
        edgeCaseTask.setSecurityClassification(SecurityClassification.RESTRICTED);
        edgeCaseTask.setRoleCategory("UNKNOWN_CATEGORY");
        edgeCaseTask.setLocation(null);
        edgeCaseTask.setTaskRoleResources(Set.of(
            taskRole(id, "tribunal-caseofficer", true, false, true, new String[0])));
        return edgeCaseTask;
    }

    private TaskResource completedTaskWithoutCaseId(String id) {
        return createTask(id, "tribunal-caseofficer", "IA", "startAppeal", "someAssignee", null,
                          CFTTaskState.COMPLETED);
    }

    private TaskResource taskWithoutRoles(String id) {
        TaskResource edgeCaseTask = createTask(id, "tribunal-caseofficer", "IA", "startAppeal", "someAssignee",
                                               "1623278362430496", CFTTaskState.ASSIGNED);
        edgeCaseTask.setTaskRoleResources(Set.of());
        return edgeCaseTask;
    }

    private static TaskRoleResource taskRole(String taskId,
                                             String roleName,
                                             boolean read,
                                             boolean manage,
                                             boolean ownAndClaim,
                                             String[] authorizations) {
        return new TaskRoleResource(
            roleName,
            read,
            ownAndClaim,
            false,
            manage,
            false,
            false,
            authorizations,
            0,
            false,
            "JUDICIAL",
            taskId,
            OffsetDateTime.parse("2021-05-09T20:15:45.345875+01:00"),
            false,
            false,
            false,
            ownAndClaim,
            false,
            false,
            false,
            false,
            false,
            false
        );
    }

    private TaskResource createTask(String taskId, OffsetDateTime lastUpdated) {
        TaskResource createdTask = createTask(taskId, "case-manager", "IA",
            "reviewAppeal", "anotherAssignee", "1623278362430413", CFTTaskState.COMPLETED);
        createdTask.setLastUpdatedTimestamp(lastUpdated);
        return createdTask;
    }

    private TaskResource createTask(String taskId, String roleName, String jurisdiction, String taskType,
                                    String assignee, String caseId, CFTTaskState state) {
        List<NoteResource> notes = singletonList(
            new NoteResource(
                "someCode",
                "noteTypeVal",
                "userVal",
                "someContent"
            ));
        return new TaskResource(
            taskId,
            "aTaskName",
            taskType,
            OffsetDateTime.parse("2022-05-09T20:15:45.345875+01:00"),
            state,
            TaskSystem.SELF,
            SecurityClassification.PUBLIC,
            "title",
            "a description",
            notes,
            0,
            0,
            assignee,
            false,
            new ExecutionTypeResource(ExecutionType.MANUAL, "Manual", "Manual Description"),
            new WorkTypeResource("routine_work", "Routine work"),
            "JUDICIAL",
            false,
            OffsetDateTime.parse("2022-05-09T20:15:45.345875+01:00"),
            caseId,
            "Asylum",
            "TestCaseA",
            jurisdiction,
            "1",
            "TestRegion",
            "765324",
            "Taylor House",
            BusinessContext.CFT_TASK,
            "Some termination reason",
            OffsetDateTime.parse("2021-05-09T20:15:45.345875+01:00"),
            singleton(new TaskRoleResource(
                roleName,
                true,
                false,
                false,
                false,
                false,
                false,
                new String[]{"SPECIFIC", "STANDARD"},
                0,
                false,
                "JUDICIAL",
                taskId,
                OffsetDateTime.parse("2021-05-09T20:15:45.345875+01:00"),
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                false
            )),
            "caseCategoryA",
            ADDITIONAL_PROPERTIES,
            "nextHearingId",
            OffsetDateTime.parse("2021-05-09T20:15:45.345875+01:00"),
            OffsetDateTime.parse("2021-05-09T20:15:45.345875+01:00")
        );
    }

}
