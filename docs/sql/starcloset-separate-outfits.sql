-- Apply as one transaction using the database owner, after explicit approval.
-- Existing event IDs, look codes, covers, items, and publication state are unchanged.
-- NULL identifies the primary look; explicit alternate outfits have unique UUIDs.
BEGIN;
ALTER TABLE public.starcloset_event_draft ADD COLUMN IF NOT EXISTS look_variant uuid;
CREATE UNIQUE INDEX IF NOT EXISTS starcloset_event_primary_identity_unique
 ON public.starcloset_event_draft (celebrity_id, lower(btrim(regexp_replace(event_name::text, '[[:space:]]+', ' ', 'g'))), event_date)
 WHERE look_variant IS NULL;
CREATE INDEX IF NOT EXISTS starcloset_event_occasion_lookup
 ON public.starcloset_event_draft (lower(btrim(regexp_replace(event_name::text, '[[:space:]]+', ' ', 'g'))), event_date);
DROP INDEX IF EXISTS public.starcloset_event_identity_unique;
COMMIT;
