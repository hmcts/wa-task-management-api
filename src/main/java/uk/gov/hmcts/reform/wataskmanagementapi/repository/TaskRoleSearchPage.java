package uk.gov.hmcts.reform.wataskmanagementapi.repository;

import java.util.List;

/**
 * One page of task ids from the task-role search together with the exact total of matching tasks.
 * An empty page reports a total of zero, matching the service's existing behaviour for empty pages.
 */
public record TaskRoleSearchPage(List<String> taskIds, long totalRecords) {

    public static final TaskRoleSearchPage EMPTY = new TaskRoleSearchPage(List.of(), 0L);
}
