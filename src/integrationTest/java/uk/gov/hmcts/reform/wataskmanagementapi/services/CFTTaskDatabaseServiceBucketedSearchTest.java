package uk.gov.hmcts.reform.wataskmanagementapi.services;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import uk.gov.hmcts.reform.wataskmanagementapi.config.LaunchDarklyFeatureFlagProvider;
import uk.gov.hmcts.reform.wataskmanagementapi.repository.TaskResourceRepository;

import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static uk.gov.hmcts.reform.wataskmanagementapi.config.features.FeatureFlag.WA_TASK_SEARCH_BUCKETED_INDEX;

/**
 * Every search scenario of {@link CFTTaskDatabaseServiceSearchTest}, the available tasks and all work ones
 * included, with the bucketed index feature flag on.
 */
class CFTTaskDatabaseServiceBucketedSearchTest extends CFTTaskDatabaseServiceSearchTest {

    private TaskResourceRepository observedRepository;

    @BeforeEach
    void searchWithBucketedIndexFeatureFlagOn() {
        observedRepository = mock(TaskResourceRepository.class, delegatesTo(taskResourceRepository));
        LaunchDarklyFeatureFlagProvider featureFlagProvider = mock(LaunchDarklyFeatureFlagProvider.class);
        when(featureFlagProvider.getBooleanValue(
            WA_TASK_SEARCH_BUCKETED_INDEX, "wa-task-management-api", "wa-task-management-api@hmcts.net", false))
            .thenReturn(true);

        cftTaskDatabaseService = new CFTTaskDatabaseService(
            observedRepository, new CFTTaskMapper(objectMapper), featureFlagProvider);
    }

    @AfterEach
    void verifyTheBucketedIndexAnsweredTheSearch() {
        verify(observedRepository, atLeastOnce())
            .searchTasksUsingBucketedIndex(anyInt(), anyInt(), any(), any(), any(), any());
        verify(observedRepository, never()).searchTasksIds(anyInt(), anyInt(), any(), any(), any(), any());
        verify(observedRepository, never()).searchTasksCount(any(), any(), any(), any());
    }
}
