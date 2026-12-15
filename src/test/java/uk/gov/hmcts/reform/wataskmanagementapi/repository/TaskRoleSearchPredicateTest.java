package uk.gov.hmcts.reform.wataskmanagementapi.repository;

import org.junit.jupiter.api.Test;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.TaskSearchRoleCriteria;

import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class TaskRoleSearchPredicateTest {

    private static final Pattern EXISTS_PATTERN = Pattern.compile("EXISTS \\(");
    private static final String FENCED_PERMISSION_CHECK_SEPARATOR = "OFFSET 0\\s*\\)\\s*\\) OR ";

    @Test
    void should_fence_every_permission_check_with_offset_zero() {
        TaskRoleSearchPredicate predicate = TaskRoleSearchPredicate.from(readManageAndAvailableCriteria());

        assertThat(EXISTS_PATTERN.matcher(predicate.sql()).results().count()).isEqualTo(3);
        assertThat(predicate.sql().split("OFFSET 0\\s*\\)", -1)).hasSize(4);
        assertThat(predicate.sql())
            .containsPattern("(?s)OFFSET 0\\s*\\)\\s*\\)$")
            .doesNotContain("LIMIT");
    }

    @Test
    void should_hoist_the_task_scopes_before_each_permission_check() {
        TaskRoleSearchPredicate predicate = TaskRoleSearchPredicate.from(readManageAndAvailableCriteria());

        String[] permissionChecks = predicate.sql().split(FENCED_PERMISSION_CHECK_SEPARATOR);

        assertThat(permissionChecks).hasSize(3);
        assertThat(permissionChecks).allSatisfy(check ->
            assertThat(check).startsWith("((").contains(") AND EXISTS ("));
        assertThat(hoistedScopes(permissionChecks[0]))
            .contains("t.jurisdiction = CAST(:scope_r_0_jurisdiction AS text)",
                "t.region = CAST(:scope_r_0_region AS text)",
                "t.location = CAST(:scope_r_0_location AS text)")
            .doesNotContain("scope_m_", "scope_a_");
        assertThat(hoistedScopes(permissionChecks[1]))
            .contains("t.jurisdiction = CAST(:scope_m_0_jurisdiction AS text)")
            .doesNotContain("scope_r_", "scope_a_", "region", "location", "case_id");
        assertThat(hoistedScopes(permissionChecks[2]))
            .contains("t.jurisdiction = CAST(:scope_a_0_jurisdiction AS text)",
                "t.case_id = CAST(:scope_a_1_caseId AS text)")
            .doesNotContain("scope_r_", "scope_m_");
    }

    @Test
    void should_bind_scope_and_role_name_parameters_per_permission() {
        TaskRoleSearchPredicate predicate = TaskRoleSearchPredicate.from(readManageAndAvailableCriteria());

        assertThat(predicate.parameters())
            .containsEntry("scope_r_0_region", "1")
            .containsEntry("scope_r_0_location", "765324")
            .containsEntry("scope_r_0_roleNames", List.of("reader"))
            .containsEntry("scope_m_0_roleNames", List.of("manager"))
            .containsEntry("scope_a_0_roleNames", List.of("owner"))
            .containsEntry("scope_a_1_roleNames", List.of("case-owner"))
            .containsEntry("scope_a_0_acceptsWildcard", true)
            .containsEntry("scope_a_1_caseId", "case-1")
            .containsEntry("permission_r_roleNames", List.of("reader"))
            .containsEntry("permission_m_roleNames", List.of("manager"))
            .containsEntry("permission_a_roleNames", List.of("owner", "case-owner"));
    }

    @Test
    void should_bind_authorizations_only_for_scopes_that_require_them() {
        TaskRoleSearchPredicate predicate = TaskRoleSearchPredicate.from(readManageAndAvailableCriteria());

        assertThat(predicate.parameters())
            .doesNotContainKeys("scope_m_0_authorizations", "scope_r_0_authorizations", "scope_a_1_authorizations");
        assertThat((String[]) predicate.parameters().get("scope_a_0_authorizations")).containsExactly("skill-1");
        assertThat(predicate.sql())
            .contains(":scope_a_0_authorizations")
            .doesNotContain(":scope_m_0_authorizations", ":scope_r_0_authorizations", ":scope_a_1_authorizations");
    }

    @Test
    void should_expose_selective_task_scopes_outside_the_permission_check() {
        List<TaskSearchRoleCriteria> criteria = List.of(
            new TaskSearchRoleCriteria(null, null, null, "case-reader", "case-1", "r", "U", null),
            new TaskSearchRoleCriteria(null, "1", "765324", "location-reader", null, "r", "U", null)
        );

        TaskRoleSearchPredicate predicate = TaskRoleSearchPredicate.from(criteria);

        assertThat(hoistedScopes(predicate.sql()))
            .contains("t.case_id = CAST(:scope_r_0_caseId AS text)", " OR ",
                "t.region = CAST(:scope_r_1_region AS text) AND t.location = CAST(:scope_r_1_location AS text)")
            .doesNotContain("role_name", "authorizations", "IS NULL");
        assertThat(predicate.sql())
            .contains("tr.role_name IN (:scope_r_0_roleNames)", "tr.role_name IN (:scope_r_1_roleNames)");
    }

    @Test
    void should_leave_task_scan_unrestricted_when_a_role_has_no_task_scope() {
        TaskRoleSearchPredicate predicate = TaskRoleSearchPredicate.from(List.of(
            new TaskSearchRoleCriteria(null, null, null, "reader", null, "r", "U", null)
        ));

        assertThat(hoistedScopes(predicate.sql())).contains("TRUE");
        assertThat(predicate.sql()).contains("tr.role_name IN (:scope_r_0_roleNames)", "OFFSET 0");
    }

    @Test
    void should_apply_common_classification_only_on_the_task_scan() {
        List<TaskSearchRoleCriteria> criteria = List.of(
            new TaskSearchRoleCriteria("IA", null, null, "manager", null, "m", "U", null),
            new TaskSearchRoleCriteria("PUBLICLAW", null, null, "owner", null, "a", "U", null)
        );

        TaskRoleSearchPredicate predicate = TaskRoleSearchPredicate.from(criteria);

        assertThat(predicate.taskClassificationSql()).isEqualTo("t.security_classification = 'PUBLIC'");
        assertThat(predicate.sql()).doesNotContain("security_classification");
        assertThat(predicate.parameters())
            .doesNotContainKeys("taskRoleClassifications", "scope_m_0_classifications", "scope_a_0_classifications");
    }

    @Test
    void should_keep_narrower_classification_checks_attached_to_their_roles() {
        List<TaskSearchRoleCriteria> criteria = List.of(
            new TaskSearchRoleCriteria("IA", null, null, "public-manager", null, "m", "U", null),
            new TaskSearchRoleCriteria("IA", null, null, "private-manager", null, "m", "P", null),
            new TaskSearchRoleCriteria("IA", null, null, "restricted-manager", null, "m", "R", null)
        );

        TaskRoleSearchPredicate predicate = TaskRoleSearchPredicate.from(criteria);

        assertThat(predicate.taskClassificationSql())
            .isEqualTo("t.security_classification IN ('PUBLIC', 'PRIVATE', 'RESTRICTED')");
        assertThat(predicate.sql())
            .contains("AND t.security_classification = 'PUBLIC'\n    AND tr.role_name IN (:scope_m_0_roleNames)",
                "AND t.security_classification IN ('PUBLIC', 'PRIVATE')\n"
                    + "    AND tr.role_name IN (:scope_m_1_roleNames)")
            .doesNotContain("'RESTRICTED'");
    }

    @Test
    void should_deny_everything_when_no_roles_are_supplied() {
        TaskRoleSearchPredicate predicate = TaskRoleSearchPredicate.from(List.of());

        assertThat(predicate.sql()).isEqualTo("FALSE");
        assertThat(predicate.parameters()).isEmpty();
    }

    @Test
    void should_deny_everything_when_roles_cannot_match_permissions() {
        List<TaskSearchRoleCriteria> criteria = List.of(
            new TaskSearchRoleCriteria("IA", null, null, "reader", null, "invalid", "U", null),
            new TaskSearchRoleCriteria("IA", null, null, "reader", null, "r", "invalid", null)
        );

        TaskRoleSearchPredicate predicate = TaskRoleSearchPredicate.from(criteria);

        assertThat(predicate.sql()).isEqualTo("FALSE");
        assertThat(predicate.parameters()).isEmpty();
    }

    @Test
    void should_not_reference_the_search_active_flag_unless_asked() {
        TaskRoleSearchPredicate predicate = TaskRoleSearchPredicate.from(readManageAndAvailableCriteria());

        assertThat(predicate.sql()).doesNotContain("search_active");
        assertThat(predicate).usingRecursiveComparison()
            .isEqualTo(TaskRoleSearchPredicate.from(readManageAndAvailableCriteria(), false));
    }

    @Test
    void should_require_the_search_active_flag_beside_the_permission_flag_of_every_probe_when_asked() {
        TaskRoleSearchPredicate unflagged = TaskRoleSearchPredicate.from(readManageAndAvailableCriteria());

        TaskRoleSearchPredicate flagged = TaskRoleSearchPredicate.from(readManageAndAvailableCriteria(), true);

        assertThat(flagged.sql())
            .containsOnlyOnce("AND tr.read AND tr.search_active")
            .containsOnlyOnce("AND tr.manage AND tr.search_active")
            .containsOnlyOnce("AND tr.own AND tr.claim AND tr.search_active");
        assertThat(flagged.sql().replace(" AND tr.search_active", "")).isEqualTo(unflagged.sql());
        assertThat(flagged.taskClassificationSql()).isEqualTo(unflagged.taskClassificationSql());
        assertThat(flagged.parameters()).usingRecursiveComparison().isEqualTo(unflagged.parameters());
    }

    private static List<TaskSearchRoleCriteria> readManageAndAvailableCriteria() {
        return List.of(
            new TaskSearchRoleCriteria("IA", "1", "765324", "reader", null, "r", "U", null),
            new TaskSearchRoleCriteria("IA", null, null, "manager", null, "m", "R", null),
            new TaskSearchRoleCriteria("IA", null, null, "owner", null, "a", "P", null),
            new TaskSearchRoleCriteria("IA", null, null, "owner", null, "a", "P", "skill-1"),
            new TaskSearchRoleCriteria("IA", null, null, "case-owner", "case-1", "a", "P", null)
        );
    }

    private static String hoistedScopes(String sql) {
        return sql.substring(0, sql.indexOf("EXISTS"));
    }
}
