-- Reviewed provisioning only; no job is scheduled or cleanup executed by this file.
-- Run as the table owner, in the authorized target database, inside a transaction.
BEGIN;
CREATE SCHEMA IF NOT EXISTS starcloset_maintenance;
REVOKE ALL ON SCHEMA starcloset_maintenance FROM PUBLIC;
CREATE OR REPLACE FUNCTION starcloset_maintenance.prune_retailer_click_aggregates()
RETURNS bigint
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $function$
DECLARE removed bigint;
BEGIN
    DELETE FROM public.starcloset_retailer_click_daily
    WHERE day < (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date - 89;
    GET DIAGNOSTICS removed = ROW_COUNT;
    RETURN removed;
END;
$function$;
REVOKE ALL ON FUNCTION starcloset_maintenance.prune_retailer_click_aggregates() FROM PUBLIC;
COMMIT;
-- Only a separately authorized maintenance login receives schema USAGE and
-- EXECUTE on this exact no-argument function. No table DELETE grant is required.
-- No grants to the app runtime, anonymous clients, or PUBLIC.
