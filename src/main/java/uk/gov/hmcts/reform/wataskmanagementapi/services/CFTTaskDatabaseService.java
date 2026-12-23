package uk.gov.hmcts.reform.wataskmanagementapi.services;

import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.access.entities.AccessControlResponse;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.RoleAssignment;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.RoleAttributeDefinition;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.enums.GrantType;
import uk.gov.hmcts.reform.wataskmanagementapi.cft.enums.CFTTaskState;
import uk.gov.hmcts.reform.wataskmanagementapi.cft.query.TaskResourceCaseQueryBuilder;
import uk.gov.hmcts.reform.wataskmanagementapi.config.LaunchDarklyFeatureFlagProvider;
import uk.gov.hmcts.reform.wataskmanagementapi.controllers.response.GetTasksResponse;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SearchRequest;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.task.Task;
import uk.gov.hmcts.reform.wataskmanagementapi.entity.TaskResource;
import uk.gov.hmcts.reform.wataskmanagementapi.repository.TaskResourceRepository;
import uk.gov.hmcts.reform.wataskmanagementapi.repository.TaskSearchPage;
import uk.gov.hmcts.reform.wataskmanagementapi.services.signature.RoleSignatureBuilder;
import uk.gov.hmcts.reform.wataskmanagementapi.services.signature.SearchFilterSignatureBuilder;

import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static com.nimbusds.oauth2.sdk.util.CollectionUtils.isEmpty;
import static uk.gov.hmcts.reform.wataskmanagementapi.config.features.FeatureFlag.WA_TASK_SEARCH_BUCKETED_INDEX;

@Slf4j
@Service
@SuppressWarnings({
    "PMD.TooManyMethods"
})
public class CFTTaskDatabaseService {

    private static final int ROLE_ASSIGNMENTS_LOG_THRESHOLD = 100;
    private static final String SERVICE_USER_ID = "wa-task-management-api";
    private static final String SERVICE_EMAIL = "wa-task-management-api@hmcts.net";

    private final TaskResourceRepository tasksRepository;
    private final CFTTaskMapper cftTaskMapper;
    private final LaunchDarklyFeatureFlagProvider launchDarklyFeatureFlagProvider;

    public CFTTaskDatabaseService(TaskResourceRepository tasksRepository,
                                  CFTTaskMapper cftTaskMapper,
                                  LaunchDarklyFeatureFlagProvider launchDarklyFeatureFlagProvider) {
        this.tasksRepository = tasksRepository;
        this.cftTaskMapper = cftTaskMapper;
        this.launchDarklyFeatureFlagProvider = launchDarklyFeatureFlagProvider;
    }

    public Optional<TaskResource> findByIdAndObtainPessimisticWriteLock(String taskId) {
        return tasksRepository.findById(taskId);
    }

    public Optional<TaskResource> findByIdAndStateInObtainPessimisticWriteLock(String taskId,
                                                                               List<CFTTaskState> states) {
        return tasksRepository.findByIdAndStateIn(taskId, states);
    }

    public Optional<TaskResource> findByIdAndWaitAndObtainPessimisticWriteLock(String taskId) {
        return tasksRepository.findByIdAndWaitForLock(taskId);
    }

    public Optional<TaskResource> findByIdOnly(String taskId) {
        return tasksRepository.getByTaskId(taskId);
    }

    public List<TaskResource> findByCaseIdOnly(String caseId) {
        return tasksRepository.getByCaseId(caseId);
    }

    public List<TaskResourceCaseQueryBuilder> findByTaskIdsByCaseId(final String caseId) {
        return tasksRepository.getTaskIdsByCaseId(caseId);
    }

    public List<TaskResource> getActiveTasksByCaseIdsAndReconfigureRequestTimeIsNull(
        List<String> caseIds, List<CFTTaskState> states) {
        return tasksRepository.findByCaseIdInAndStateInAndReconfigureRequestTimeIsNull(caseIds, states);
    }

    public List<String> getActiveTaskIdsAndReconfigureRequestTimeGreaterThan(
        List<CFTTaskState> states, OffsetDateTime reconfigureRequestTime) {
        return tasksRepository.findTaskIdsByStateInAndReconfigureRequestTimeGreaterThan(
            states, reconfigureRequestTime);
    }

    public List<TaskResource> getTasksByTaskIdAndStateInAndReconfigureRequestTimeIsLessThanRetry(
        List<String> taskIds, List<CFTTaskState> states, OffsetDateTime retryWindow) {
        return tasksRepository.findByTaskIdInAndStateInAndReconfigureRequestTimeIsLessThan(
            taskIds, states, retryWindow);
    }

    public List<TaskResource> getActiveTasksAndReconfigureRequestTimeIsLessThanRetry(
        List<CFTTaskState> states, OffsetDateTime retryWindow) {
        return tasksRepository.findByStateInAndReconfigureRequestTimeIsLessThan(states, retryWindow);
    }

    public TaskResource saveTask(TaskResource task) {
        if (task.getPriorityDate() == null) {
            task.setPriorityDate(task.getDueDateTime());
        }
        return tasksRepository.save(task);
    }

    public void markTasksToDeleteByTaskId(final List<String> taskIds) {
        tasksRepository.updateTaskDeletionTimestampByTaskIds(taskIds);
    }

    public void insertAndLock(String taskId, OffsetDateTime dueDate) throws SQLException {
        OffsetDateTime created = OffsetDateTime.now();
        tasksRepository.insertAndLock(taskId, dueDate, created, dueDate);
    }

    public Optional<TaskResource> findTaskBySpecification(Specification<TaskResource> specification) {
        return tasksRepository.findOne(specification);
    }

    public Optional<String> findCaseId(String taskId) {
        Optional<TaskResource> taskResource = findByIdOnly(taskId);
        if (taskResource.isPresent() && taskResource.get().getCaseId() != null) {
            return Optional.of(taskResource.get().getCaseId());
        }
        return Optional.empty();
    }

    public GetTasksResponse<Task> searchForTasks(int firstResult,
                                                 int maxResults,
                                                 SearchRequest searchRequest,
                                                 AccessControlResponse accessControlResponse) {

        List<RoleAssignment> roleAssignments = accessControlResponse.getRoleAssignments();

        if (ROLE_ASSIGNMENTS_LOG_THRESHOLD <= roleAssignments.size()) {
            log.info("Total volume of Role Assignments for current user: {}", roleAssignments.size());
        }

        Set<String> filterSignature = SearchFilterSignatureBuilder.buildFilterSignatures(searchRequest);
        Set<String> roleSignature = RoleSignatureBuilder.buildRoleSignatures(roleAssignments, searchRequest);
        List<String> excludeCaseIds = buildExcludedCaseIds(roleAssignments);

        log.info("Task search for filter signatures {} \nrole signatures {} \nexcluded case ids {}",
                 filterSignature, roleSignature, excludeCaseIds
        );
        TaskSearchPage page = isBucketedSearchIndexEnabled()
            ? tasksRepository.searchTasksUsingBucketedIndex(
                firstResult, maxResults, filterSignature, roleSignature, excludeCaseIds, searchRequest)
            : searchUsingSearchIndex(
                firstResult, maxResults, filterSignature, roleSignature, excludeCaseIds, searchRequest);

        List<String> taskIds = page.getTaskIds();
        if (isEmpty(taskIds)) {
            return new GetTasksResponse<>(List.of(), 0);
        }

        Sort sort = TaskSearchSortProvider.getSortOrders(searchRequest);
        final List<TaskResource> taskResources = tasksRepository.findAllByTaskIdIn(taskIds, sort);

        final List<Task> tasks = taskResources.stream()
            .map(taskResource ->
                     cftTaskMapper.mapToTaskAndExtractPermissionsUnion(
                         taskResource,
                         roleAssignments
                     )
            ).toList();

        return new GetTasksResponse<>(tasks, page.getTotalCount());
    }

    public List<TaskResource> findTaskToUpdateIndex() {
        return tasksRepository.findByIndexedFalseAndStateIn(List.of(CFTTaskState.ASSIGNED, CFTTaskState.UNASSIGNED));
    }

    public List<TaskResource> findLastFiveUpdatedTasks() {
        return tasksRepository.findTop5ByOrderByLastUpdatedTimestampDesc();
    }

    /**
     * The page, then its count in a second statement. A page without tasks is not counted.
     */
    private TaskSearchPage searchUsingSearchIndex(int firstResult,
                                                  int maxResults,
                                                  Set<String> filterSignature,
                                                  Set<String> roleSignature,
                                                  List<String> excludeCaseIds,
                                                  SearchRequest searchRequest) {
        List<String> taskIds = tasksRepository.searchTasksIds(
            firstResult, maxResults, filterSignature, roleSignature, excludeCaseIds, searchRequest);

        if (isEmpty(taskIds)) {
            return new TaskSearchPage(List.of(), 0);
        }

        Long count = tasksRepository.searchTasksCount(filterSignature, roleSignature, excludeCaseIds, searchRequest);
        return new TaskSearchPage(taskIds, count);
    }

    /**
     * Off unless LaunchDarkly says otherwise, so the search keeps using search_index when the flag is missing
     * or LaunchDarkly cannot be reached.
     */
    private boolean isBucketedSearchIndexEnabled() {
        return launchDarklyFeatureFlagProvider.getBooleanValue(
            WA_TASK_SEARCH_BUCKETED_INDEX, SERVICE_USER_ID, SERVICE_EMAIL, false);
    }

    private List<String> buildExcludedCaseIds(List<RoleAssignment> roleAssignments) {
        return roleAssignments.stream()
            .filter(ra -> ra.getGrantType() == GrantType.EXCLUDED)
            .map(ra -> ra.getAttributes().get(RoleAttributeDefinition.CASE_ID.value()))
            .filter(Objects::nonNull)
            .toList();
    }
}
