/*
 * SQL-language twins of the PL/pgSQL signature functions behind search_index.
 *
 * They return the same set of signatures as role_signatures / filter_signatures:
 *   - role_signatures_v2 leaves out the unused case_ids cross join, which makes
 *     role_signatures return every signature twice for a task with a case id
 *     (the duplicates never change what the && overlap matches, only its cost);
 *   - filter_signatures_v2 is the same wildcard product as filter_signatures.
 *
 * Being SQL functions they are planned once and skip the PL/pgSQL interpreter,
 * so a bitmap heap scan that has to recheck them per tuple is 3-4x cheaper, and
 * being PARALLEL SAFE that recheck may use parallel workers. They are IMMUTABLE
 * for the same reason as the originals: a task only enters the index while
 * indexed = true, after its roles have been written.
 *
 * The original functions cannot be changed in place without rebuilding
 * search_index, which the default search still uses, so they are left as they
 * are. search_index_bucketed (V1.0.45) is built on these functions.
 */

create or replace function cft_task_db.role_signatures_v2(l_task_id text, l_jurisdiction text, l_region text,
l_location text, l_case_id text, l_security_classification cft_task_db.security_classification_enum)
  returns text[] language sql immutable parallel safe
as $$
with
    -- Each optional attribute contributes the wildcard plus its value when present.
    jurisdictions (jurisdiction) as (select unnest(array_remove(array['*', l_jurisdiction], null))),
    regions (region) as (select unnest(array_remove(array['*', l_region], null))),
    locations (location) as (select unnest(array_remove(array['*', l_location], null))),
    classifications (classification) as (
        select cft_task_db.abbreviate_classification(higher)
        from cft_task_db.classifications
        where lower = l_security_classification::text),
    -- Org role permissions use authorizations. Note that authorisations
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
select array_agg(
           sig.jurisdiction
           || ':' || sig.region
           || ':' || sig.location
           || ':' || sig.role_name
           || ':' || sig.case_id
           || ':' || sig.permission
           || ':' || sig.classification
           || ':' || sig.authorization)
from (
    -- Org role assignments do not have a case ID
    select j.jurisdiction, r.region, l.location, '*' as case_id,
           p.role_name, p.permission, p.authorization, c.classification
    from jurisdictions j, regions r, locations l, org_role_permissions p, classifications c
    union all
    -- Case roles have the case ID specified (no wildcard)
    select j.jurisdiction, r.region, l.location, l_case_id as case_id,
           p.role_name, p.permission, p.authorization, c.classification
    from jurisdictions j, regions r, locations l, case_role_permissions p, classifications c) sig
$$;

create or replace function cft_task_db.filter_signatures_v2(l_task_id text, l_state cft_task_db.task_state_enum,
l_jurisdiction text, l_role_category text, l_work_type text, l_region text, l_location text)
  returns text[] language sql immutable parallel safe
as $$
select array_agg(
           s.state
           || ':' || j.jurisdiction
           || ':' || c.role_category
           || ':' || w.work_type
           || ':' || r.region
           || ':' || l.location)
from unnest(array_remove(array['*', cft_task_db.abbreviate_state(l_state::text)], null)) s (state),
     unnest(array_remove(array['*', l_jurisdiction], null)) j (jurisdiction),
     unnest(array_remove(array['*', cft_task_db.abbreviate_role_category(l_role_category)], null)) c (role_category),
     unnest(array_remove(array['*', l_work_type], null)) w (work_type),
     unnest(array_remove(array['*', l_region], null)) r (region),
     unnest(array_remove(array['*', l_location], null)) l (location)
$$;
