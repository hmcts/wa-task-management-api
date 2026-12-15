package uk.gov.hmcts.reform.wataskmanagementapi.repository;

import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.RoleAssignment;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.enums.Classification;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.enums.GrantType;
import uk.gov.hmcts.reform.wataskmanagementapi.auth.role.entities.enums.RoleCategory;
import uk.gov.hmcts.reform.wataskmanagementapi.cft.enums.CFTTaskState;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.RequestContext;
import uk.gov.hmcts.reform.wataskmanagementapi.domain.search.SearchRequest;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads the request and role-assignment dump returned by the recorded scenario SQL files. */
record RecordedSearchScenario(String description,
                              SearchRequest request,
                              List<RoleAssignment> roleAssignments,
                              int firstResult,
                              int maxResults) {

    private static final Pattern ROLE_ASSIGNMENT = Pattern.compile("RoleAssignment\\(([^)]*)\\)");
    private static final Pattern ATTRIBUTE = Pattern.compile(
        "(?:^|, )([A-Za-z][A-Za-z0-9]*)=(.*?)(?=, [A-Za-z][A-Za-z0-9]*=|$)");

    static RecordedSearchScenario read(ResultSet result, List<String> selectedJurisdictions) throws SQLException {
        return read(result, selectedJurisdictions, null);
    }

    static RecordedSearchScenario read(ResultSet result,
                                       List<String> selectedJurisdictions,
                                       RequestContext contextOverride) throws SQLException {
        List<String> jurisdictions = strings(result, "jurisdictions");
        if (!selectedJurisdictions.isEmpty()) {
            if (!jurisdictions.containsAll(selectedJurisdictions)) {
                throw new IllegalArgumentException("Selected jurisdictions must occur in the recorded SQL request");
            }
            jurisdictions = jurisdictions.stream().filter(selectedJurisdictions::contains).distinct().toList();
        }
        String context = result.getString("request_context");
        RequestContext requestContext = contextOverride;
        if (requestContext == null && context != null) {
            requestContext = RequestContext.valueOf(context);
        }
        SearchRequest request = SearchRequest.builder()
            .cftTaskStates(requestContext == RequestContext.AVAILABLE_TASKS
                ? List.of(CFTTaskState.UNASSIGNED)
                : strings(result, "states").stream().map(CFTTaskState::valueOf).toList())
            .jurisdictions(jurisdictions)
            .locations(strings(result, "locations"))
            .regions(strings(result, "regions"))
            .caseIds(strings(result, "case_ids"))
            .users(strings(result, "users"))
            .taskTypes(strings(result, "task_types"))
            .workTypes(strings(result, "work_types"))
            .roleCategories(strings(result, "role_categories").stream().map(RoleCategory::valueOf).toList())
            .requestContext(requestContext)
            .build();
        return new RecordedSearchScenario(
            result.getString("description"), request, roleAssignments(result.getString("role_assignments")),
            result.getInt("first_result"), result.getInt("max_results"));
    }

    private static List<String> strings(ResultSet result, String column) throws SQLException {
        java.sql.Array value = result.getArray(column);
        return value == null ? List.of() : Arrays.asList((String[]) value.getArray());
    }

    private static List<RoleAssignment> roleAssignments(String dump) {
        List<RoleAssignment> assignments = new ArrayList<>();
        Matcher matcher = ROLE_ASSIGNMENT.matcher(dump);
        while (matcher.find()) {
            String role = matcher.group(1);
            // Only fields used by signature generation and exclusions are required for this historical replay.
            assignments.add(RoleAssignment.builder()
                .roleName(field(role, "roleName=([^,]+)"))
                .classification(Classification.valueOf(field(role, "classification=([^,]+)")))
                .grantType(GrantType.valueOf(field(role, "grantType=([^,]+)")))
                .attributes(attributes(field(role, "attributes=\\{([^}]*)\\}")))
                .authorisations(authorisations(field(role, "authorisations=(null|\\[[^\\]]*\\])")))
                .build());
        }
        if (assignments.isEmpty()) {
            throw new IllegalArgumentException("Recorded SQL must supply at least one RoleAssignment");
        }
        return List.copyOf(assignments);
    }

    private static Map<String, String> attributes(String text) {
        Map<String, String> attributes = new LinkedHashMap<>();
        Matcher matcher = ATTRIBUTE.matcher(text);
        while (matcher.find()) {
            attributes.put(matcher.group(1), matcher.group(2));
        }
        return attributes;
    }

    private static List<String> authorisations(String text) {
        if ("null".equals(text) || "[]".equals(text)) {
            return List.of();
        }
        return Arrays.asList(text.substring(1, text.length() - 1).split(", "));
    }

    private static String field(String text, String expression) {
        Matcher matcher = Pattern.compile(expression).matcher(text);
        if (!matcher.find()) {
            throw new IllegalArgumentException("Recorded role assignment is missing " + expression);
        }
        return matcher.group(1);
    }
}
