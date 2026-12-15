-- Clone experiment for the task-role search, step 2 of 2: lookup indexes over the flagged rows only.
--
-- Run after task_role_search_active_flag.sql, with psql in autocommit mode because CONCURRENTLY and
-- VACUUM cannot run inside a transaction:
--   psql <clone connection> -v ON_ERROR_STOP=1 -f task_role_search_active_indexes.sql
--
-- With config.search.searchActiveTaskRolesOnly=true every permission probe carries AND tr.search_active,
-- so it is answered by these indexes instead of task_roles_search_manage_task_lookup_idx and
-- task_roles_search_available_task_lookup_idx from V1.0.44. The tasks indexes of V1.0.44 are still needed.

SET statement_timeout = 0;

-- All work: manage permission probes.
CREATE INDEX CONCURRENTLY IF NOT EXISTS task_roles_search_manage_active_idx
    ON cft_task_db.task_roles (task_id)
    INCLUDE (role_name)
    WHERE manage AND search_active;

-- Available tasks: own and claim permission probes.
CREATE INDEX CONCURRENTLY IF NOT EXISTS task_roles_search_available_active_idx
    ON cft_task_db.task_roles (task_id)
    INCLUDE (role_name, authorizations)
    WHERE own AND claim AND search_active;

-- Searches without a request context: read permission probes. V1.0.44 has no read lookup index.
CREATE INDEX CONCURRENTLY IF NOT EXISTS task_roles_search_read_active_idx
    ON cft_task_db.task_roles (task_id)
    INCLUDE (role_name)
    WHERE read AND search_active;

-- The backfill rewrote the flagged rows. Until they are vacuumed the index-only probes still visit the heap.
VACUUM (ANALYZE) cft_task_db.task_roles;
