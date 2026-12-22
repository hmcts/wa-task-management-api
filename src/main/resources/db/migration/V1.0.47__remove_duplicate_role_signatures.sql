/*
 * role_signatures (V1.0.26) declared a case_ids list ('*' plus the task's case id)
 * and cross joined it into both halves of the union without ever selecting from it.
 * For every task with a case id that doubled the rows, so each role signature was
 * emitted twice: twice the array to build whenever the task is written, and twice
 * the elements to compare whenever a search rechecks the && overlap on a heap tuple.
 *
 * This is V1.0.26's function without that list; nothing else is changed.
 *
 * The set of distinct signatures is the same, and GIN stores each distinct key once
 * per row, so the entries already in search_index are exactly what this function
 * produces: no reindex is needed and search results do not change.
 */

create or replace function cft_task_db.role_signatures(l_task_id text, l_jurisdiction text, l_region text,
l_location text, l_case_id text, l_security_classification cft_task_db.security_classification_enum)
  returns text[] language plpgsql immutable
as $$
declare
l_signatures text[];
begin

-- Generate all the role assignment signatures which will match this task
select array_agg(
                   sig.jurisdiction
                   || ':' || sig.region
                   || ':' || sig.location
                   || ':' || sig.role_name
                   || ':' || sig.case_id
                   || ':' || sig.permission
                   || ':' || sig.classification
                   || ':' || sig.authorization)
into l_signatures
from (
         with
             jurisdictions (jurisdiction) as (
                 select unnest(cft_task_db.add_wildcard(l_jurisdiction))),
             regions (region) as (
                 select unnest(cft_task_db.add_wildcard(l_region))),
             locations (location) as (
                 select unnest(cft_task_db.add_wildcard(l_location))),
             classifications (classification) as (
                 select cft_task_db.abbreviate_classification(higher)
                 from cft_task_db.classifications
                 where lower = l_security_classification::text),
             -- Org role permissions use authorizations.  Note that authorisations
             -- are only present in the view for the "a" (available) permission.
             org_role_permissions (role_name, "permission", "authorization") as (
                 select distinct role_name, "permission", "authorization"
                 from cft_task_db.task_permissions
                 where task_id = l_task_id),
             -- Case role permissions do not use authorisations (=> wildcard)
             case_role_permissions (role_name, "permission", "authorization") as (
                 select distinct role_name, "permission", '*' as authorization
                 from cft_task_db.task_permissions
                 where task_id = l_task_id)
-- Org role permissions
select
    j.jurisdiction as jurisdiction,
    r.region as region,
    l.location as location,
    -- Org role assignments do not have a case ID
    '*' as case_id,
    p.role_name as role_name,
    p.permission as "permission",
    p.authorization as "authorization",
    c.classification as classification
from
    jurisdictions j,
    regions r,
    locations l,
    -- Use the permissions data for org roles (has authorisations).
    org_role_permissions p,
    classifications c
union all
-- Case role permissions
select
    j.jurisdiction as jurisdiction,
    r.region as region,
    l.location as location,
    -- Case roles have the case ID specified (no wildcard)
    l_case_id as case_id,
    p.role_name as role_name,
    p.permission as "permission",
    p.authorization as "authorization",
    c.classification as classification
from
    jurisdictions j,
    regions r,
    locations l,
    -- Use the permissions data for case roles (no authorisations).
    case_role_permissions p,
    classifications c) sig;
return l_signatures;
end;
$$;
