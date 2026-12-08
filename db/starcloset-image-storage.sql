-- Stage 1: add private object keys and raise quality limits.
-- Keep legacy BYTEA values until a verified cutover; no images are deleted.
BEGIN;
ALTER TABLE starcloset_event_cover
    ADD COLUMN IF NOT EXISTS preview_object_key text,
    ADD COLUMN IF NOT EXISTS thumbnail_object_key text;
ALTER TABLE starcloset_item_draft
    ADD COLUMN IF NOT EXISTS image_object_key text,
    ADD COLUMN IF NOT EXISTS thumbnail_object_key text;
ALTER TABLE starcloset_event_cover
    DROP CONSTRAINT IF EXISTS starcloset_event_cover_preview_bytes_check,
    DROP CONSTRAINT IF EXISTS starcloset_event_cover_thumbnail_bytes_check;
ALTER TABLE starcloset_event_cover
    ADD CONSTRAINT starcloset_event_cover_preview_bytes_check CHECK (octet_length(preview_bytes) BETWEEN 1 AND 614400),
    ADD CONSTRAINT starcloset_event_cover_thumbnail_bytes_check CHECK (octet_length(thumbnail_bytes) BETWEEN 1 AND 102400);
-- Older deployments may have installed the duplicate celebrity image cache.
-- Do not create that cache: use the existing event cover reference.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema='public'
        AND table_name='starcloset_celebrity' AND column_name='cover_image_bytes') THEN
        ALTER TABLE starcloset_celebrity DROP CONSTRAINT IF EXISTS starcloset_celebrity_cover_size;
        ALTER TABLE starcloset_celebrity ADD CONSTRAINT starcloset_celebrity_cover_size
            CHECK (cover_image_bytes IS NULL OR octet_length(cover_image_bytes) BETWEEN 1 AND 614400);
    END IF;
END $$;
COMMIT;
