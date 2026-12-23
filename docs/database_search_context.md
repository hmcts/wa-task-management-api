# Database Search Context

How `POST /task` search finds the tasks a user may see, and the two indexes that can answer it.

## Signature search

A search is two array overlaps on `cft_task_db.tasks`:

- `filter_signatures(...)` holds one string per combination of a task's state, jurisdiction, role
  category, work type, region and location, each with its wildcard. `SearchFilterSignatureBuilder`
  builds the matching strings from the request.
- `role_signatures(...)` holds one string per combination of a task's role permissions,
  jurisdiction, region, location, case id, classification and authorisation.
  `RoleSignatureBuilder` builds the matching strings from the user's role assignments.

Both are computed by functions and indexed by `search_index`, a partial GIN index over
`(filter_signatures, role_signatures, case_id, assignee)` for `ASSIGNED` and `UNASSIGNED` tasks with
`indexed = true`. `TaskResourceCustomRepositoryImpl.searchTasksIds` and `searchTasksCount` run the
overlaps as one page statement and one count statement.

## Bucketed search (`search_index_bucketed`)

### Why

A user with many role assignments sends hundreds of role signatures. Their combined bitmap can cover
more heap pages than `work_mem` holds, at which point PostgreSQL keeps only page numbers and has to
recompute both signature functions for every task on those pages. Searches that normally take
milliseconds then take minutes.

### What

- `V1.0.44__add_search_signature_functions_v2.sql` adds `filter_signatures_v2` and
  `role_signatures_v2`. They return the same set of signatures as the originals, but are
  `LANGUAGE sql` and `PARALLEL SAFE`, so a recheck costs a fraction of the PL/pgSQL versions.
- `V1.0.45__add_search_index_bucketed.sql` builds `search_index_bucketed` concurrently: the keys of
  `search_index`, computed by the v2 functions, plus a four-way hash bucket of `task_id`,
  `get_byte(decode(md5(task_id), 'hex'), 0) & 3`.
- `TaskResourceCustomRepositoryImpl.searchTasksUsingBucketedIndex` runs the same overlaps once per
  bucket inside one statement: `generate_series(0, 3) CROSS JOIN LATERAL (...)`. A bucket's bitmap
  covers at most a quarter of the open tasks, so it stays exact (see "How many buckets" for the
  limit). Each bucket returns its first
  `offset + size` rows and the outer query merges them and applies the real offset.
- The same statement answers the total. Each bucket counts its matches with `count(*) OVER ()`
  before its `LIMIT`, every row of a bucket carries that count, and the outer query adds the counts
  up once per bucket. A search therefore reads the index and the heap once, where the legacy search
  reads them twice (page statement, then count statement). The result is a `TaskSearchPage`.
- A search that names assignees or case ids is answered with one probe instead of four
  (`generate_series(0, 0)` and no bucket predicate). `assignee` and `case_id` are keys of the index,
  so that bitmap holds only the tasks of those assignees or cases, as it does in the legacy search,
  and needs no bucket to stay small. An available-tasks search ignores the users of the request,
  so it only counts as narrowed when it names cases.

The page, the total and their order are the same as the legacy search for every request. When the
requested page lies past the last task there is no row to carry the total, and the service answers
no tasks and a total of zero, as it does for the legacy search.

### Feature flag

`CFTTaskDatabaseService.searchForTasks` reads the LaunchDarkly flag `wa-task-search-bucketed-index`
(`FeatureFlag.WA_TASK_SEARCH_BUCKETED_INDEX`) once per search:

| Flag | Index used |
| --- | --- |
| off, missing, or LaunchDarkly unreachable | `search_index` |
| on | `search_index_bucketed` |

Turning it on:

1. Deploy, so that Flyway creates the functions and the index. On a large `tasks` table the
   concurrent build takes a long time; to keep it out of application start-up, run the
   `CREATE INDEX CONCURRENTLY` statement of `V1.0.45` by hand beforehand. The migration then finds
   the index and does nothing.
2. Check the index is valid and has the bucket expression of the query (`& 3`). A build that was
   interrupted leaves an invalid index behind, and an index built by hand from an earlier version
   of the migration has another bucket expression. `IF NOT EXISTS` rebuilds neither: drop the
   index and build it again.

   ```sql
   SELECT indisvalid, pg_get_indexdef(indexrelid)
   FROM pg_index WHERE indexrelid = 'cft_task_db.search_index_bucketed'::regclass;
   ```

3. Create the boolean flag in LaunchDarkly and turn it on. Turning it off sends the next search back
   to `search_index`.

Keep the time between step 1 and step 3 short. While both indexes exist the planner may answer a
legacy search for one assignee from the new index (assignee only) and compute the original
signature functions for each of that assignee's tasks. On a local benchmark that took such a search
from about 2 ms to about 12 ms per statement; it has not been measured on a deployed database.

### Things that must stay true

- The bucket expression in `TaskResourceCustomRepositoryImpl.SEARCH_BUCKET_EXPRESSION` is the index
  expression. If they differ PostgreSQL filters the bucket on the heap instead of in the index, so
  each of the four probes builds the bitmap for every bucket: the unbounded bitmap this index
  exists to avoid.
- The statement always repeats the predicate of the index, `indexed AND state IN ('ASSIGNED',
  'UNASSIGNED')`, ahead of the states the request asks for. A request for `ASSIGNED` and `COMPLETED`
  does not imply the predicate by itself, and without it PostgreSQL reads the whole table once per
  bucket. Closed tasks never match a state filter anyway: `abbreviate_state` gives them no state
  signature.
- The `OFFSET 0` inside each bucket keeps the planner on the index bitmap. Without it the planner
  may walk another index in sort order and run the signature functions on every row it passes.
- The one-probe form is only for requests that constrain `assignee` or `case_id` with a list of
  values (`TaskResourceCustomRepositoryImpl.namesAssigneesOrCases`). Any other request without the
  bucket predicate builds one bitmap for all its matches, the unbounded bitmap again. Excluded case
  ids, task types and the other filters do not bound the bitmap and must keep a probe per bucket.
- The statement reads its `bucket_pages` CTE twice, once for the page and once for the total. That
  second reference is what makes PostgreSQL 12 and later compute the CTE once (PostgreSQL 11 always
  does). Do not write `AS MATERIALIZED`: the integration tests run on PostgreSQL 11, which rejects
  it.
- The total is summed over `DISTINCT bucket, matched`, one figure per bucket. Summing the rows
  instead would count each bucket once per row it returned.
- Each bucket's limit is `offset + size` computed as a `bigint`. Both are `int` parameters and the
  API sets no upper limit on either, so an `int` sum can overflow.
- The v2 functions return the same signatures as the originals. Change them together, with a new
  migration that rebuilds the affected index.
- Only `ASSIGNED` and `UNASSIGNED` tasks are in either index. A request for other states alone finds
  nothing, as before.

### How many buckets

The bucket count trades speed for room.

- Every bucket is one more probe of the index, and a probe costs nearly the same however few of
  its tasks are in the bucket. On a local benchmark of 300,000 open tasks, over 76 recorded all-work
  and available-tasks searches, the bucketed search took 50-72% longer in total than the legacy page
  and count statements with sixteen buckets, 15-31% longer with eight, and the same with four.
- A bitmap stays exact while it has an entry per heap page: about 131,000 pages at the 8MB
  `work_mem` of the primary (`infrastructure/main.tf`), twice that at 16MB. A probe's bitmap holds
  every task of its bucket that matches the signatures, so with four buckets a search that sees
  up to about 524,000 open tasks stays exact (eight buckets: about 1,050,000). The figure assumes
  the worst layout, each open task on a heap page of its own.
- Past the limit the bitmap turns lossy and PostgreSQL recomputes the signature functions for every
  task on the affected pages. On the benchmark that took a 0.4 second search to 53 seconds. Only
  searches that see more open tasks than the limit are affected.

Before the open tasks a single user can see approach the limit, raise `work_mem` or move to more
buckets. More buckets means a new index expression: a migration that builds the new index, and the
same change to `SEARCH_BUCKET_EXPRESSION` and the series in `TaskResourceCustomRepositoryImpl`.
This query reports how close the widest possible search is (compare it with the limit):

```sql
SELECT count(*) AS open_indexed_tasks
FROM cft_task_db.tasks WHERE indexed AND state IN ('ASSIGNED', 'UNASSIGNED');
```

### Cost

While both indexes exist, every write to an open task maintains two GIN indexes. Once the bucketed
search is the only one in use, `search_index`, the original functions and the flag can be removed.

### Tests

- `TaskResourceRepositoryBucketedSearchTest` checks the index, the bucket expression, that the v2
  functions agree with the originals for every task in the test data, and that page and total match
  the legacy search across sorts, offsets and filters for my-tasks, `AVAILABLE_TASKS` and `ALL_WORK`
  requests. It also counts index scans: four for a search of every bucket, and no more than one
  per named assignee or case for a narrowed search.
- `CFTTaskDatabaseServiceBucketedSearchTest` reruns every scenario of
  `CFTTaskDatabaseServiceSearchTest` with the flag on.
