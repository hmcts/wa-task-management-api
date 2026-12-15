package uk.gov.hmcts.reform.wataskmanagementapi.repository;

import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SearchRequest;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.TaskSearchRoleCriteria;

import java.util.Collection;
import java.util.List;
import java.util.Set;

public interface TaskResourceCustomRepository {

    /**
     * One page of task ids plus the exact total, using the task-role permission check. A page whose order an
     * index provides (default order, or a leading case_id / task_id sort) stops early on that index and the
     * total comes from the separate count, which is skipped for an empty page; any other sort answers page and
     * total from one pass over the candidate tasks in task_id order.
     */
    @Transactional(readOnly = true)
    TaskRoleSearchPage searchTasksUsingTaskRoles(int firstResult,
                                                 int maxResults,
                                                 Collection<TaskSearchRoleCriteria> roleCriteria,
                                                 List<String> excludeCaseIds,
                                                 SearchRequest searchRequest);

    @Transactional(readOnly = true)
    List<String> searchTasksIdsUsingTaskRoles(int firstResult,
                                              int maxResults,
                                              Collection<TaskSearchRoleCriteria> roleCriteria,
                                              List<String> excludeCaseIds,
                                              SearchRequest searchRequest);

    @Transactional(readOnly = true)
    Long searchTasksCountUsingTaskRoles(Collection<TaskSearchRoleCriteria> roleCriteria,
                                        List<String> excludeCaseIds,
                                        SearchRequest searchRequest);

    @Transactional
    List<String> searchTasksIdsUsingSearchIndex(int firstResult,
                                                int maxResults,
                                                Set<String> filterSignature,
                                                Set<String> roleSignature,
                                                List<String> excludeCaseIds,
                                                SearchRequest searchRequest);

    @Transactional
    Long searchTasksCountUsingSearchIndex(Set<String> filterSignature,
                                          Set<String> roleSignature,
                                          List<String> excludeCaseIds,
                                          SearchRequest searchRequest);

    /**
     * The signature search as one statement over search_index_bucketed: the same probes as the legacy
     * search, run once per task_id hash bucket so that no single bitmap can outgrow work_mem.
     */
    @Transactional(readOnly = true)
    List<String> searchTasksIdsUsingBucketedSearchIndex(int firstResult,
                                                        int maxResults,
                                                        Set<String> filterSignature,
                                                        Set<String> roleSignature,
                                                        List<String> excludeCaseIds,
                                                        SearchRequest searchRequest);

    @Transactional(readOnly = true)
    Long searchTasksCountUsingBucketedSearchIndex(Set<String> filterSignature,
                                                  Set<String> roleSignature,
                                                  List<String> excludeCaseIds,
                                                  SearchRequest searchRequest);

}
