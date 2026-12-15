package uk.gov.hmcts.reform.wataskmanagementapi.repository;

import jakarta.persistence.Query;
import org.hibernate.query.TypedParameterValue;
import org.hibernate.type.StandardBasicTypes;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.TaskSearchRoleCriteria;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static uk.gov.hmcts.reform.wataskmanagementapi.services.signature.RoleSignatureBuilder.MANAGE_PERMISSION;
import static uk.gov.hmcts.reform.wataskmanagementapi.services.signature.RoleSignatureBuilder.OWN_AND_CLAIM_PERMISSION;
import static uk.gov.hmcts.reform.wataskmanagementapi.services.signature.RoleSignatureBuilder.READ_PERMISSION;

/**
 * Matches the original task-role rows without expanding permission or signature rows.
 * Role names are combined only when their task scope and authorizations are identical.
 *
 * <p>Every permission check is a correlated {@code EXISTS} fenced with {@code OFFSET 0}, so PostgreSQL
 * probes {@code task_roles} once per candidate task through the task-id lookup indexes instead of
 * rewriting the check into a semi-join over every role row of the requested role names. The task
 * scopes of each permission are also exposed outside the {@code EXISTS}, so the task scan can reject
 * tasks that cannot match any scope before probing.
 *
 * <p>When asked to, every probe also requires {@code tr.search_active}, the flag that is true only on the
 * role rows of {@code ASSIGNED} and {@code UNASSIGNED} tasks. The predicate sits next to the permission
 * flag so PostgreSQL can prove that the partial {@code ... AND search_active} lookup indexes apply.
 */
record TaskRoleSearchPredicate(String sql, String taskClassificationSql, Map<String, Object> parameters) {

    private static final String WILDCARD = "*";
    // Keep these as SQL predicates so permission-specific partial indexes remain eligible.
    private static final Map<String, String> PERMISSION_PREDICATES = Map.of(
        READ_PERMISSION, "tr.read",
        MANAGE_PERMISSION, "tr.manage",
        OWN_AND_CLAIM_PERMISSION, "tr.own AND tr.claim"
    );
    private static final String SEARCH_ACTIVE_PREDICATE = " AND tr.search_active";
    private static final String PERMISSION_EXISTS = """
        EXISTS (
            SELECT 1
            FROM {h-schema}task_roles tr
            WHERE tr.task_id = t.task_id
              AND %s
              AND tr.role_name IN (:%sroleNames)
              AND (%s)
            OFFSET 0
        )
        """;
    private static final String ROLE_SCOPE = """
        (
            (CAST(:scope_jurisdiction AS text) IS NULL OR t.jurisdiction = CAST(:scope_jurisdiction AS text))
            AND (CAST(:scope_region AS text) IS NULL OR t.region = CAST(:scope_region AS text))
            AND (CAST(:scope_location AS text) IS NULL OR t.location = CAST(:scope_location AS text))
            AND (CAST(:scope_caseId AS text) IS NULL OR t.case_id = CAST(:scope_caseId AS text))
            %s
            AND tr.role_name IN (:scope_roleNames)
            %s
        )
        """;
    private static final String AUTHORIZATION_SCOPE = """
        AND (
            (
                :scope_acceptsWildcard
                AND (
                    tr.authorizations IS NULL
                    OR cardinality(tr.authorizations) = 0
                    OR '*' = ANY(tr.authorizations)
                )
            )
            OR tr.authorizations && CAST(:scope_authorizations AS text[])
        )
        """;

    static TaskRoleSearchPredicate from(Collection<TaskSearchRoleCriteria> criteria) {
        return from(criteria, false);
    }

    static TaskRoleSearchPredicate from(Collection<TaskSearchRoleCriteria> criteria,
                                        boolean searchActiveRolesOnly) {
        Map<RoleGroup, Set<String>> groups = groupRoles(criteria);
        Map<String, Object> parameters = new LinkedHashMap<>();
        String taskClassificationSql = taskClassificationPredicate(groups.keySet().stream()
            .map(group -> group.scope().classification()).toList());

        Map<String, Map<RoleGroup, Set<String>>> permissions = new LinkedHashMap<>();
        groups.forEach((group, names) -> permissions
            .computeIfAbsent(group.scope().permission(), key -> new LinkedHashMap<>()).put(group, names));
        List<String> alternatives = new ArrayList<>();
        permissions.forEach((permission, matches) ->
            alternatives.add(permissionExists(permission, matches, taskClassificationSql, parameters,
                                              searchActiveRolesOnly)));

        return new TaskRoleSearchPredicate(alternatives.isEmpty() ? "FALSE" : String.join(" OR ", alternatives),
            taskClassificationSql, parameters);
    }

    void setParameters(Query query) {
        parameters.forEach((name, value) -> query.setParameter(name,
            value == null ? new TypedParameterValue<>(StandardBasicTypes.STRING, null) : value));
    }

    private static Map<RoleGroup, Set<String>> groupRoles(Collection<TaskSearchRoleCriteria> criteria) {
        Map<RoleMatch, Set<String>> authorizationsByRole = new LinkedHashMap<>();
        for (TaskSearchRoleCriteria criterion : criteria) {
            if (canMatch(criterion)) {
                RoleMatch role = new RoleMatch(Scope.from(criterion), criterion.roleName());
                authorizationsByRole.computeIfAbsent(role, key -> new LinkedHashSet<>())
                    .add(criterion.authorizationValue() == null ? WILDCARD : criterion.authorizationValue());
            }
        }

        Map<RoleGroup, Set<String>> groups = new LinkedHashMap<>();
        authorizationsByRole.forEach((role, authorizations) -> {
            Set<String> requiredAuthorizations = role.scope().requiresAuthorization()
                ? Set.copyOf(authorizations) : Set.of();
            RoleGroup group = new RoleGroup(role.scope(), requiredAuthorizations);
            groups.computeIfAbsent(group, key -> new LinkedHashSet<>()).add(role.name());
        });
        return groups;
    }

    private static boolean canMatch(TaskSearchRoleCriteria criterion) {
        return criterion.roleName() != null
            && criterion.classification() != null
            && List.of("U", "P", "R").contains(criterion.classification())
            && criterion.permission() != null
            && PERMISSION_PREDICATES.containsKey(criterion.permission())
            && (OWN_AND_CLAIM_PERMISSION.equals(criterion.permission()) || criterion.caseId() != null
                || criterion.authorizationValue() == null || WILDCARD.equals(criterion.authorizationValue()));
    }

    private static String permissionExists(String permission,
                                           Map<RoleGroup, Set<String>> groups,
                                           String taskClassificationSql,
                                           Map<String, Object> parameters,
                                           boolean searchActiveRolesOnly) {
        String prefix = "permission_" + permission + "_";
        parameters.put(prefix + "roleNames", groups.values().stream().flatMap(Collection::stream).distinct().toList());
        List<String> scopes = new ArrayList<>();
        List<String> taskScopes = new ArrayList<>();
        groups.forEach((group, names) -> {
            String scopePrefix = "scope_" + permission + "_" + scopes.size() + "_";
            scopes.add(scopePredicate(scopePrefix, group, names, taskClassificationSql, parameters));
            taskScopes.add("(" + taskScopePredicate(scopePrefix, group.scope()) + ")");
        });

        String permissionPredicate = PERMISSION_PREDICATES.get(permission)
            + (searchActiveRolesOnly ? SEARCH_ACTIVE_PREDICATE : "");
        String permissionSql = PERMISSION_EXISTS.formatted(permissionPredicate, prefix,
            String.join(" OR ", scopes));

        return "((" + String.join(" OR ", taskScopes) + ") AND " + permissionSql + ")";
    }

    private static String taskScopePredicate(String prefix, Scope scope) {
        List<String> constraints = new ArrayList<>();
        addTaskScopeConstraint(constraints, "jurisdiction", prefix + "jurisdiction", scope.jurisdiction());
        addTaskScopeConstraint(constraints, "region", prefix + "region", scope.region());
        addTaskScopeConstraint(constraints, "location", prefix + "location", scope.location());
        addTaskScopeConstraint(constraints, "case_id", prefix + "caseId", scope.caseId());
        return constraints.isEmpty() ? "TRUE" : String.join(" AND ", constraints);
    }

    private static void addTaskScopeConstraint(List<String> constraints,
                                               String column,
                                               String parameter,
                                               String value) {
        if (value != null) {
            constraints.add("t." + column + " = CAST(:" + parameter + " AS text)");
        }
    }

    private static String scopePredicate(String prefix,
                                         RoleGroup group,
                                         Set<String> names,
                                         String taskClassificationSql,
                                         Map<String, Object> parameters) {
        Scope scope = group.scope();
        parameters.put(prefix + "jurisdiction", scope.jurisdiction());
        parameters.put(prefix + "region", scope.region());
        parameters.put(prefix + "location", scope.location());
        parameters.put(prefix + "caseId", scope.caseId());
        parameters.put(prefix + "roleNames", List.copyOf(names));
        String scopeClassificationSql = taskClassificationPredicate(List.of(scope.classification()));
        // The task scan enforces the common ceiling; retain checks for roles with narrower access.
        String classificationScope = scopeClassificationSql.equals(taskClassificationSql)
            ? "" : "AND " + scopeClassificationSql;
        String authorizationScope = "";
        if (scope.requiresAuthorization()) {
            parameters.put(prefix + "acceptsWildcard", group.authorizations().contains(WILDCARD));
            parameters.put(prefix + "authorizations", group.authorizations().stream()
                .filter(value -> !WILDCARD.equals(value)).sorted().toArray(String[]::new));
            authorizationScope = AUTHORIZATION_SCOPE;
        }
        // Omit unused authorization columns so generic manage plans can use the covering index.
        return ROLE_SCOPE.formatted(classificationScope, authorizationScope).replace(":scope_", ":" + prefix);
    }

    private static String taskClassificationPredicate(Collection<String> classifications) {
        // Fixed enum literals avoid repeated varchar[]-to-enum[] casts in prepared queries.
        if (classifications.contains("R")) {
            return "t.security_classification IN ('PUBLIC', 'PRIVATE', 'RESTRICTED')";
        } else if (classifications.contains("P")) {
            return "t.security_classification IN ('PUBLIC', 'PRIVATE')";
        }
        return "t.security_classification = 'PUBLIC'";
    }

    private record RoleMatch(Scope scope, String name) {
    }

    private record RoleGroup(Scope scope, Set<String> authorizations) {
    }

    private record Scope(String jurisdiction,
                         String region,
                         String location,
                         String caseId,
                         String permission,
                         String classification) {

        private static Scope from(TaskSearchRoleCriteria criterion) {
            return new Scope(criterion.jurisdiction(), criterion.region(), criterion.location(), criterion.caseId(),
                criterion.permission(), criterion.classification());
        }

        private boolean requiresAuthorization() {
            return OWN_AND_CLAIM_PERMISSION.equals(permission) && caseId == null;
        }
    }
}
