package uk.gov.hmcts.reform.wataskmanagementapi.config.features;

public enum FeatureFlag {

    WA_DELETE_TASK_BY_CASE_ID("wa-delete-task-by-case-id"),
    WA_TASK_SEARCH_BUCKETED_INDEX("wa-task-search-bucketed-index"),


    //The following keys are used for testing purposes only.
    TEST_KEY("tester"),
    NON_EXISTENT_KEY("non-existent");

    private final String key;

    FeatureFlag(String key) {
        this.key = key;
    }

    public String getKey() {
        return key;
    }
}
