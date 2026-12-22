/*
Tasks whose attributes take the less common branches of the search signature functions.
Loaded after search_tasks_data.sql.
 */

/*
PRIVATE - own and claim with authorizations, plus a second read-only role
 */
INSERT INTO cft_task_db.tasks (task_id, assignee, assignment_expiry, auto_assigned, business_context, case_id, case_name, case_type_id, created, description, due_date_time, has_warnings, jurisdiction, LOCATION, location_name, major_priority, minor_priority, notes, region, region_name, role_category, security_classification, state, task_name, task_system, task_type, termination_reason, title, work_type, execution_type_code, next_hearing_date, priority_date)
        values('8d6cc5cf-c973-11eb-eeee-000000000001', NULL, '2022-05-09T20:15:45.345875+01:00', FALSE, 'CFT_TASK', '1623278362490001', 'EdgeCase1', 'Asylum', '2021-05-09T20:15:45.345875+01:00', 'description', '2022-05-09T20:15:45.345875+01:00', FALSE, 'IA', '765324', 'Taylor House', 0, 0, NULL, '1', 'TestRegion', 'JUDICIAL', 'PRIVATE', 'UNASSIGNED', 'taskName', 'SELF', 'startAppeal', NULL, 'title', 'hearing_work', 'MANUAL', '2022-10-09T20:09:45.345875+01:00', '2022-05-09T20:15:45.345875+01:00');
INSERT INTO cft_task_db.task_roles (task_role_id, role_name, "read", own, "execute", manage, cancel, authorizations, assignment_priority, auto_assignable, role_category, task_id, created, complete, complete_own, cancel_own, claim, unclaim, assign, unassign, unclaim_assign, unassign_claim, unassign_assign)
        values('8d6cc5cf-c973-11eb-ffff-000000000001', 'tribunal-caseworker', TRUE, TRUE, FALSE, FALSE, FALSE, '{SKILL_A, SKILL_B}', 0, FALSE, 'JUDICIAL', '8d6cc5cf-c973-11eb-eeee-000000000001', '2021-05-09T20:15:45.345875+01:00', FALSE, FALSE, FALSE, TRUE, FALSE, FALSE, FALSE, FALSE, FALSE, FALSE);
INSERT INTO cft_task_db.task_roles (task_role_id, role_name, "read", own, "execute", manage, cancel, authorizations, assignment_priority, auto_assignable, role_category, task_id, created, complete, complete_own, cancel_own, claim, unclaim, assign, unassign, unclaim_assign, unassign_claim, unassign_assign)
        values('8d6cc5cf-c973-11eb-ffff-100000000001', 'senior-tribunal-caseworker', TRUE, FALSE, FALSE, FALSE, FALSE, NULL, 0, FALSE, 'JUDICIAL', '8d6cc5cf-c973-11eb-eeee-000000000001', '2021-05-09T20:15:45.345875+01:00', FALSE, FALSE, FALSE, FALSE, FALSE, FALSE, FALSE, FALSE, FALSE, FALSE);

/*
PUBLIC - no case id, work type, region or location
 */
INSERT INTO cft_task_db.tasks (task_id, assignee, assignment_expiry, auto_assigned, business_context, case_id, case_name, case_type_id, created, description, due_date_time, has_warnings, jurisdiction, LOCATION, location_name, major_priority, minor_priority, notes, region, region_name, role_category, security_classification, state, task_name, task_system, task_type, termination_reason, title, work_type, execution_type_code, next_hearing_date, priority_date)
        values('8d6cc5cf-c973-11eb-eeee-000000000002', 'SELF', '2022-05-09T20:15:45.345875+01:00', FALSE, 'CFT_TASK', NULL, 'EdgeCase2', 'Asylum', '2021-05-09T20:15:45.345875+01:00', 'description', '2022-05-09T20:15:45.345875+01:00', FALSE, 'IA', NULL, NULL, 0, 0, NULL, NULL, NULL, 'JUDICIAL', 'PUBLIC', 'ASSIGNED', 'taskName', 'SELF', 'reviewAppeal', NULL, 'title', NULL, 'MANUAL', '2022-10-09T20:09:45.345875+01:00', '2022-05-09T20:15:45.345875+01:00');
INSERT INTO cft_task_db.task_roles (task_role_id, role_name, "read", own, "execute", manage, cancel, authorizations, assignment_priority, auto_assignable, role_category, task_id, created, complete, complete_own, cancel_own, claim, unclaim, assign, unassign, unclaim_assign, unassign_claim, unassign_assign)
        values('8d6cc5cf-c973-11eb-ffff-000000000002', 'tribunal-caseworker', TRUE, FALSE, FALSE, TRUE, FALSE, NULL, 0, FALSE, 'JUDICIAL', '8d6cc5cf-c973-11eb-eeee-000000000002', '2021-05-09T20:15:45.345875+01:00', FALSE, FALSE, FALSE, FALSE, FALSE, FALSE, FALSE, FALSE, FALSE, FALSE);

/*
RESTRICTED - role category without an abbreviation, no location
 */
INSERT INTO cft_task_db.tasks (task_id, assignee, assignment_expiry, auto_assigned, business_context, case_id, case_name, case_type_id, created, description, due_date_time, has_warnings, jurisdiction, LOCATION, location_name, major_priority, minor_priority, notes, region, region_name, role_category, security_classification, state, task_name, task_system, task_type, termination_reason, title, work_type, execution_type_code, next_hearing_date, priority_date)
        values('8d6cc5cf-c973-11eb-eeee-000000000003', NULL, '2022-05-09T20:15:45.345875+01:00', FALSE, 'CFT_TASK', '1623278362490003', 'EdgeCase3', 'WaCaseType', '2021-05-09T20:15:45.345875+01:00', 'description', '2022-05-09T20:15:45.345875+01:00', FALSE, 'WA', NULL, NULL, 0, 0, NULL, '1', 'TestRegion', 'UNKNOWN_CATEGORY', 'RESTRICTED', 'UNASSIGNED', 'taskName', 'SELF', 'processApplication', NULL, 'title', 'routine_work', 'MANUAL', '2022-10-09T20:09:45.345875+01:00', '2022-05-09T20:15:45.345875+01:00');
INSERT INTO cft_task_db.task_roles (task_role_id, role_name, "read", own, "execute", manage, cancel, authorizations, assignment_priority, auto_assignable, role_category, task_id, created, complete, complete_own, cancel_own, claim, unclaim, assign, unassign, unclaim_assign, unassign_claim, unassign_assign)
        values('8d6cc5cf-c973-11eb-ffff-000000000003', 'tribunal-caseworker', TRUE, TRUE, FALSE, FALSE, FALSE, '{}', 0, FALSE, 'JUDICIAL', '8d6cc5cf-c973-11eb-eeee-000000000003', '2021-05-09T20:15:45.345875+01:00', FALSE, FALSE, FALSE, TRUE, FALSE, FALSE, FALSE, FALSE, FALSE, FALSE);

/*
PUBLIC - no task roles
 */
INSERT INTO cft_task_db.tasks (task_id, assignee, assignment_expiry, auto_assigned, business_context, case_id, case_name, case_type_id, created, description, due_date_time, has_warnings, jurisdiction, LOCATION, location_name, major_priority, minor_priority, notes, region, region_name, role_category, security_classification, state, task_name, task_system, task_type, termination_reason, title, work_type, execution_type_code, next_hearing_date, priority_date)
        values('8d6cc5cf-c973-11eb-eeee-000000000004', 'SELF', '2022-05-09T20:15:45.345875+01:00', FALSE, 'CFT_TASK', '1623278362490004', 'EdgeCase4', 'Asylum', '2021-05-09T20:15:45.345875+01:00', 'description', '2022-05-09T20:15:45.345875+01:00', FALSE, 'IA', '765324', 'Taylor House', 0, 0, NULL, '1', 'TestRegion', 'JUDICIAL', 'PUBLIC', 'ASSIGNED', 'taskName', 'SELF', 'startAppeal', NULL, 'title', 'hearing_work', 'MANUAL', '2022-10-09T20:09:45.345875+01:00', '2022-05-09T20:15:45.345875+01:00');
