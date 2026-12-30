package uk.gov.hmcts.reform.wataskmanagementapi.repository;

import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SearchRequest;

import java.util.List;
import java.util.Set;

public interface TaskResourceCustomRepository {

    @Transactional
    List<String> searchTasksIds(int firstResult,
                                int maxResults,
                                Set<String> filterSignature,
                                Set<String> roleSignature,
                                List<String> excludeCaseIds,
                                SearchRequest searchRequest);

    @Transactional
    Long searchTasksCount(Set<String> filterSignature,
                          Set<String> roleSignature,
                          List<String> excludeCaseIds,
                          SearchRequest searchRequest);

    /**
     * The same search as {@link #searchTasksIds} and {@link #searchTasksCount}, answered by
     * search_index_bucketed in one statement: the page of task ids together with the total number of matching
     * tasks. The statement probes the index once per task_id hash bucket, so a bitmap holds at most a quarter
     * of the open tasks however many role signatures the user has. A search that names assignees or cases is
     * narrowed by the index itself and needs one probe only.
     */
    @Transactional(readOnly = true)
    TaskSearchPage searchTasksUsingBucketedIndex(int firstResult,
                                                 int maxResults,
                                                 Set<String> filterSignature,
                                                 Set<String> roleSignature,
                                                 List<String> excludeCaseIds,
                                                 SearchRequest searchRequest);

}
