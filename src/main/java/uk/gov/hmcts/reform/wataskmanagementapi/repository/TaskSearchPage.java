package uk.gov.hmcts.reform.wataskmanagementapi.repository;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;

import java.util.List;

/**
 * One page of a task search: the ids of the tasks on the page, in the requested order, and the number of
 * tasks the search matches in total.
 */
@Getter
@EqualsAndHashCode
@ToString
public class TaskSearchPage {

    private final List<String> taskIds;
    private final long totalCount;

    public TaskSearchPage(List<String> taskIds, long totalCount) {
        this.taskIds = taskIds;
        this.totalCount = totalCount;
    }
}
