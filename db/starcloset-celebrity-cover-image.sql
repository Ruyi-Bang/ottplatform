-- Apply manually in Neon after the celebrity master and event cover migrations.
-- One full compressed JPEG (not the cropped item or 256px thumbnail) per celebrity.
-- This is a derived copy of the latest approved event with a published item.
-- Keep event cover rows as the source of truth. No original uploads are stored.
BEGIN;

ALTER TABLE starcloset_celebrity
    ADD COLUMN IF NOT EXISTS cover_image_bytes bytea;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'starcloset_celebrity'::regclass
          AND conname = 'starcloset_celebrity_cover_size'
    ) THEN
        ALTER TABLE starcloset_celebrity
            ADD CONSTRAINT starcloset_celebrity_cover_size
            CHECK (cover_image_bytes IS NULL OR
                   octet_length(cover_image_bytes) BETWEEN 1 AND 307200);
    END IF;
END $$;

-- Serialize recomputation per celebrity; choose the latest event by event date.
-- Ties use cover update time then event UUID for deterministic selection.
CREATE OR REPLACE FUNCTION starcloset_refresh_celebrity_cover(p_celebrity_id uuid)
RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    selected_image bytea;
BEGIN
    IF p_celebrity_id IS NULL THEN RETURN; END IF;
    PERFORM 1 FROM starcloset_celebrity
      WHERE id = p_celebrity_id FOR UPDATE;
    IF NOT FOUND THEN RETURN; END IF;

    SELECT c.preview_bytes INTO selected_image
    FROM starcloset_event_draft e
    JOIN starcloset_event_cover c ON c.event_id = e.id
    WHERE e.celebrity_id = p_celebrity_id
      AND c.public_approved IS TRUE
      AND EXISTS (
          SELECT 1 FROM starcloset_published_item p WHERE p.event_id = e.id
      )
    ORDER BY e.event_date DESC, c.updated_at DESC, e.id DESC
    LIMIT 1;

    UPDATE starcloset_celebrity
    SET cover_image_bytes = selected_image
    WHERE id = p_celebrity_id
      AND cover_image_bytes IS DISTINCT FROM selected_image;
END $$;

-- Cover replacement/approval/revocation and publication changes both use event_id.
CREATE OR REPLACE FUNCTION starcloset_refresh_cover_from_event_child()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    old_celebrity uuid;
    new_celebrity uuid;
    affected uuid;
BEGIN
    IF TG_OP <> 'INSERT' THEN
        SELECT celebrity_id INTO old_celebrity
        FROM starcloset_event_draft WHERE id = OLD.event_id;
    END IF;
    IF TG_OP <> 'DELETE' THEN
        SELECT celebrity_id INTO new_celebrity
        FROM starcloset_event_draft WHERE id = NEW.event_id;
    END IF;
    FOR affected IN
        SELECT DISTINCT v.id FROM (VALUES (old_celebrity),(new_celebrity)) v(id)
        WHERE v.id IS NOT NULL ORDER BY v.id
    LOOP
        PERFORM starcloset_refresh_celebrity_cover(affected);
    END LOOP;
    RETURN NULL;
END $$;

-- Handle reassignment, corrected event dates, and event deletion as well.
CREATE OR REPLACE FUNCTION starcloset_refresh_cover_from_event()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    old_celebrity uuid;
    new_celebrity uuid;
    affected uuid;
BEGIN
    IF TG_OP <> 'INSERT' THEN old_celebrity := OLD.celebrity_id; END IF;
    IF TG_OP <> 'DELETE' THEN new_celebrity := NEW.celebrity_id; END IF;
    FOR affected IN
        SELECT DISTINCT v.id FROM (VALUES (old_celebrity),(new_celebrity)) v(id)
        WHERE v.id IS NOT NULL ORDER BY v.id
    LOOP
        PERFORM starcloset_refresh_celebrity_cover(affected);
    END LOOP;
    RETURN NULL;
END $$;

DROP TRIGGER IF EXISTS starcloset_refresh_master_cover ON starcloset_event_cover;
CREATE TRIGGER starcloset_refresh_master_cover
AFTER INSERT OR UPDATE OF preview_bytes, public_approved, updated_at, event_id OR DELETE
ON starcloset_event_cover FOR EACH ROW
EXECUTE FUNCTION starcloset_refresh_cover_from_event_child();

DROP TRIGGER IF EXISTS starcloset_refresh_master_cover_publication ON starcloset_published_item;
CREATE TRIGGER starcloset_refresh_master_cover_publication
AFTER INSERT OR UPDATE OF event_id OR DELETE
ON starcloset_published_item FOR EACH ROW
EXECUTE FUNCTION starcloset_refresh_cover_from_event_child();

DROP TRIGGER IF EXISTS starcloset_refresh_master_cover_event ON starcloset_event_draft;
CREATE TRIGGER starcloset_refresh_master_cover_event
AFTER UPDATE OF celebrity_id, event_date OR DELETE
ON starcloset_event_draft FOR EACH ROW
EXECUTE FUNCTION starcloset_refresh_cover_from_event();

-- Backfill all current celebrities. If no eligible event exists, leave NULL.
DO $$
DECLARE
    celebrity uuid;
BEGIN
    FOR celebrity IN SELECT id FROM starcloset_celebrity ORDER BY id LOOP
        PERFORM starcloset_refresh_celebrity_cover(celebrity);
    END LOOP;
END $$;

COMMIT;

-- Verify without returning image bytes.
SELECT id, display_name, octet_length(cover_image_bytes) AS cover_bytes
FROM starcloset_celebrity ORDER BY display_name;
