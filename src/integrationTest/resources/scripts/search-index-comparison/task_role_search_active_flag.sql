-- Clone experiment for the task-role search, step 1 of 2: flag the task_roles rows a search can match.
--
-- search_active is true for the role rows of ASSIGNED and UNASSIGNED tasks, the only states the search
-- returns, and false for every other row, so the partial lookup indexes in
-- task_role_search_active_indexes.sql hold only those rows instead of the roles of every task ever
-- created. No row is moved or deleted.
--
-- Run with psql in autocommit mode, then run task_role_search_active_indexes.sql:
--   psql <clone connection> -v ON_ERROR_STOP=1 -f task_role_search_active_flag.sql
-- The search reads the flag only when config.search.searchActiveTaskRolesOnly is true.

SET statement_timeout = 0;
SET lock_timeout = '10s';

-- A constant default is stored in the catalogue, so every existing row reads false without being rewritten.
ALTER TABLE cft_task_db.task_roles ADD COLUMN IF NOT EXISTS search_active boolean NOT NULL DEFAULT false;

-- Flag the role rows of the tasks a search can return.
UPDATE cft_task_db.task_roles tr
SET search_active = true
FROM cft_task_db.tasks t
WHERE t.task_id = tr.task_id
  AND t.state IN ('ASSIGNED', 'UNASSIGNED')
  AND NOT tr.search_active;
