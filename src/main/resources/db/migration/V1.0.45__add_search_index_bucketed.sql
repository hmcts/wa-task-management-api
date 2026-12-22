-- Bucketed twin of search_index, used by the task search when the
-- wa-task-search-bucketed-index feature flag is on.
--
-- Same keys as search_index (computed by the V1.0.44 SQL functions) plus a fifth
-- btree_gin key: a 16-way hash bucket of task_id. The search runs its probes once per
-- bucket, so each bitmap holds at most one sixteenth of the open tasks' heap pages
-- and stays exact within the default work_mem instead of degrading to a lossy
-- recheck of every tuple.
--
-- The bucket expression must be repeated verbatim by the query
-- (TaskResourceCustomRepositoryImpl.SEARCH_BUCKET_EXPRESSION) for PostgreSQL to use
-- it as an index condition. md5 is used rather than hashtext because its output is
-- guaranteed stable across PostgreSQL major versions.
--
-- Built concurrently so the tasks table stays writable. search_index is left in
-- place: it serves the search while the flag is off.
CREATE INDEX CONCURRENTLY IF NOT EXISTS search_index_bucketed
  ON cft_task_db.tasks USING gin (
    cft_task_db.filter_signatures_v2(task_id, state, jurisdiction, role_category, work_type, region, location),
    cft_task_db.role_signatures_v2(task_id, jurisdiction, region, location, case_id, security_classification),
    case_id,
    assignee,
    (get_byte(decode(md5(task_id), 'hex'), 0) & 15))
  WHERE state IN ('ASSIGNED', 'UNASSIGNED') AND indexed;
