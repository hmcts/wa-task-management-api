---
name: debug-replication
description: Diagnose problems between the primary and replica databases - replication not starting, stalled or lagging, tasks missing from task_history, reportable_task or task_assignments, wrong reporting values, TASK_REPLICATION_ERROR in logs. Use for any "MI data is missing or wrong" or "replica is behind" question.
argument-hint: "<symptom, environment, task ids if known>"
---

# Debug replication and reporting

Symptom: $ARGUMENTS

Background: `docs/replication-and-reporting.md`. Read "The pipeline" and "Failure modes" first.

## Rules
- Do not connect to any deployed database. Give the user the query to run and interpret what they paste
  back. Locally, the Testcontainers databases from an integration test are the place to reproduce.
- Every query here is read-only. Anything that changes replication state (drop or create a slot,
  enable, disable or refresh a subscription, skip a transaction, re-copy a table) is a production change
  with data-loss potential: explain the options and consequences and let the user decide and run it.
- Say which statements are confirmed by the user's output and which are inference from the code.

## 1. Place the symptom on the pipeline
```
primary tasks -> slot/publication -> subscription -> replica tasks -> task_history -> reportable_task / task_assignments -> analytics.*
```
| Symptom | Start at |
|---|---|
| nothing recent on the replica at all | step 2 |
| replica `tasks` is current but `task_history` is not | step 4 (triggers) |
| `task_history` has the task but `reportable_task` does not | step 5 (first-row rule) |
| values wrong in `reportable_task` or `task_assignments` | step 6 |
| one period of time missing, everything looks healthy now | step 3 (silent gap) |
| new column empty on the replica | step 7 |

## 2. Is replication running?
On the **primary**:
```sql
select slot_name, plugin, active, restart_lsn, confirmed_flush_lsn,
       pg_size_pretty(pg_wal_lsn_diff(pg_current_wal_lsn(), confirmed_flush_lsn)) as lag
from pg_replication_slots where slot_name = 'main_slot_v1';

select application_name, state, sent_lsn, replay_lsn, reply_time from pg_stat_replication;

select * from pg_publication_tables where pubname = 'task_publication';
show wal_level;
```
On the **replica**:
```sql
select subname, subenabled, subslotname, subpublications from pg_subscription;
select subname, pid, received_lsn, latest_end_lsn, last_msg_receipt_time, latest_end_time
from pg_stat_subscription;
```
Reading the result:
- No slot, publication or subscription: the service creates them only under the `replica` or `preview`
  profile. Look for `Postgresql logical replication check executed` in the application log every 30
  seconds, then `WAL LEVEL for primaryDB`, `Error setting up replication`, or
  `Primary datasource connection exception`.
- Slot `active = false` and lag growing: nothing is consuming. Check `subenabled`, then the replica's
  PostgreSQL log.
- Subscription enabled, `pid` null or changing every few seconds, lag not shrinking: the apply worker is
  failing and retrying the same change. The replica's PostgreSQL log has the error. Usual causes: an
  exception raised by one of the triggers (step 4), or a column the replica does not have (step 7).
- Worker alive but one large transaction never finishes: it may be exceeding the sender or receiver
  timeout and starting over each time. This is general PostgreSQL behaviour, not something this repo
  configures; check `wal_sender_timeout` on the primary.

## 3. Is there a silent gap?
If the slot was ever lost while the subscription survived, the service recreated it at the then-current
position and everything looks healthy afterwards. Compare both sides:
```sql
select date_trunc('day', last_updated_timestamp) as day, count(*)
from cft_task_db.tasks
where last_updated_timestamp > now() - interval '30 days'
group by 1 order by 1;
```
Days where the replica has fewer rows than the primary mark the gap. The same check per task:
```sql
select task_id, state, last_updated_action, last_updated_timestamp
from cft_task_db.tasks where task_id = '<id>';          -- run on both
```

## 4. Are the triggers firing and succeeding?
On the replica:
```sql
select tgname, tgenabled from pg_trigger
where tgrelid = 'cft_task_db.tasks'::regclass and not tgisinternal;
```
All five must show `A` (always). `O` means the trigger fires only for ordinary writes and replicated rows
bypass it; some migration recreated it without `enable always`.

History for one task:
```sql
select update_id, state, assignee, update_action, updated, updated_by
from cft_task_db.task_history where task_id = '<id>' order by updated, update_id;
```

## 5. In history but not reported
`add_reportable_task` only creates a row when the **first** history row is (`Configure`, `UNASSIGNED`) or
(`AutoAssign`, `ASSIGNED`). Tasks that arrived by initial table copy, or whose first changes fell in a
gap, usually fail this rule (their first row carries a later action) and are skipped with a WARNING in the
replica log ("incomplete history"). `add_task_assignments` applies the same rule before it writes a
task's first assignment row.
```sql
select distinct on (task_id) task_id, update_action, state, updated
from cft_task_db.task_history where task_id = '<id>' order by task_id, updated, update_id;
```

## 6. Wrong values
1. Find the function's current source: `.claude/scripts/sql-object-history.sh add_reportable_task replica`
   (or `add_task_assignments`, `upsert_task_assignment`).
2. Walk the task's history rows through it by hand. Check the action strings against `enums/TaskAction`
   and the known quirks listed in the reference document before calling it a bug.
3. Look for repeated history rows. Every update of the primary row adds one that repeats the last action:
   the `indexed` flip after initiation (two rows for a new task is normal), a reindex, a backfill; and on
   the replica itself, mark and refresh or a hand-run script. Repeated assign-type rows inflate
   `number_of_reassignments`.
4. Reproduce in `MIReplicaReportingServiceTest` with the same sequence of actions.

## 7. A column that does not arrive
```bash
.claude/scripts/sql-object-history.sh <column_name>
```
The column must exist on replica `tasks` to arrive at all; in `task_history` and in the insert lists of
`add_task_history` to reach history; and in all five lists of `add_reportable_task` to reach reporting.

## 8. The service's own check
Operation `PERFORM_REPLICATION_CHECK` on `POST /task/operation` (`services/operation/ReplicationChecker`)
compares recent primary tasks with `task_history` and logs
`TASK_REPLICATION_ERROR: Task replication not found for [...]`. Working examples:
`src/integrationTest/.../services/ReplicationCheckerTest`. Under the replica profiles,
`GET /task/{task-id}/history`, `/reportable` and `/assignments` show the replica rows for a task. They
return 403 when `environment` is `prod`.

## 9. Reproduce locally
```bash
./gradlew integration --tests '*MIReplicaReportingServiceTest' --tests '*ReplicationCheckerTest'
```
These start a primary and a replica container with real logical replication between them.

## 10. Report
What is confirmed and by which output, where on the pipeline the fault is, the candidate causes ranked,
and the options with their consequences. If data was lost in a gap, say so plainly: replication will not
replay it, and rebuilding history is a separate piece of work.
