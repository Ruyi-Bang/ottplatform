-- Apply manually in the existing StarCloset Neon database as a single transaction.
-- Back up the database or use a Neon test branch first.
-- No event, item, or cover rows are deleted. Old name-based application writes
-- remain compatible through the trigger until the Java/Angular ID rollout.
BEGIN;

CREATE TABLE IF NOT EXISTS starcloset_celebrity (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    display_name varchar(150) NOT NULL,
    normalized_name text GENERATED ALWAYS AS
        (lower(btrim(regexp_replace(display_name, '[[:space:]]+', ' ', 'g')))) STORED,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT starcloset_celebrity_name_nonblank CHECK (normalized_name <> ''),
    CONSTRAINT starcloset_celebrity_name_unique UNIQUE (normalized_name)
);

ALTER TABLE starcloset_event_draft
    ADD COLUMN IF NOT EXISTS celebrity_id uuid;

LOCK TABLE starcloset_event_draft IN SHARE ROW EXCLUSIVE MODE;

DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM starcloset_event_draft
        WHERE celebrity_id IS NULL AND
            (celebrity IS NULL OR btrim(regexp_replace(celebrity, '[[:space:]]+', ' ', 'g')) = '')
    ) THEN
        RAISE EXCEPTION 'Resolve blank celebrity names before applying this migration';
    END IF;
END $$;

-- Choose a deterministic display name for each normalized name.
-- Case and whitespace variants share an ID; aliases are not guessed.
INSERT INTO starcloset_celebrity (display_name)
SELECT min(btrim(regexp_replace(celebrity, '[[:space:]]+', ' ', 'g')))
FROM starcloset_event_draft
WHERE celebrity_id IS NULL
GROUP BY lower(btrim(regexp_replace(celebrity, '[[:space:]]+', ' ', 'g')))
ON CONFLICT (normalized_name) DO NOTHING;

UPDATE starcloset_event_draft e
SET celebrity_id = c.id, celebrity = c.display_name
FROM starcloset_celebrity c
WHERE e.celebrity_id IS NULL
  AND c.normalized_name = lower(btrim(regexp_replace(e.celebrity, '[[:space:]]+', ' ', 'g')));

ALTER TABLE starcloset_event_draft ALTER COLUMN celebrity_id SET NOT NULL;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'starcloset_event_draft'::regclass
          AND conname = 'starcloset_event_celebrity_fk'
    ) THEN
        ALTER TABLE starcloset_event_draft
            ADD CONSTRAINT starcloset_event_celebrity_fk
            FOREIGN KEY (celebrity_id) REFERENCES starcloset_celebrity(id)
            ON DELETE RESTRICT;
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_starcloset_event_celebrity_date
    ON starcloset_event_draft (celebrity_id, event_date DESC);

-- Transitional compatibility: legacy name writes resolve to a master ID.
-- Explicit ID writes use the canonical master name.
CREATE OR REPLACE FUNCTION starcloset_resolve_event_celebrity()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    selected_id uuid;
    selected_name text;
    clean_name text;
    use_id boolean := false;
BEGIN
    IF TG_OP = 'INSERT' THEN
        use_id := NEW.celebrity_id IS NOT NULL;
    ELSE
        use_id := NEW.celebrity_id IS DISTINCT FROM OLD.celebrity_id
                  AND NEW.celebrity_id IS NOT NULL;
    END IF;
    IF use_id THEN
        SELECT id, display_name INTO selected_id, selected_name
        FROM starcloset_celebrity WHERE id = NEW.celebrity_id;
        IF NOT FOUND THEN
            RAISE EXCEPTION 'Celebrity ID does not exist' USING ERRCODE = '23503';
        END IF;
    ELSE
        clean_name := btrim(regexp_replace(NEW.celebrity, '[[:space:]]+', ' ', 'g'));
        IF clean_name IS NULL OR clean_name = '' THEN
            RAISE EXCEPTION 'Celebrity name is required' USING ERRCODE = '23514';
        END IF;
        INSERT INTO starcloset_celebrity(display_name) VALUES (clean_name)
        ON CONFLICT (normalized_name) DO UPDATE
            SET display_name = starcloset_celebrity.display_name
        RETURNING id, display_name INTO selected_id, selected_name;
    END IF;
    NEW.celebrity_id := selected_id;
    NEW.celebrity := selected_name;
    RETURN NEW;
END $$;

DROP TRIGGER IF EXISTS starcloset_event_resolve_celebrity ON starcloset_event_draft;
CREATE TRIGGER starcloset_event_resolve_celebrity
BEFORE INSERT OR UPDATE OF celebrity, celebrity_id ON starcloset_event_draft
FOR EACH ROW EXECUTE FUNCTION starcloset_resolve_event_celebrity();

-- Keep existing public display names aligned with the master, without
-- publishing anything new. Public item identity still derives from event_id.
UPDATE starcloset_published_item p
SET celebrity = c.display_name
FROM starcloset_event_draft e
JOIN starcloset_celebrity c ON c.id = e.celebrity_id
WHERE p.event_id = e.id AND p.celebrity IS DISTINCT FROM c.display_name;

COMMIT;

-- Verification: each master ID and its linked event count.
SELECT c.id, c.display_name, count(e.id) AS event_count
FROM starcloset_celebrity c
LEFT JOIN starcloset_event_draft e ON e.celebrity_id = c.id
GROUP BY c.id, c.display_name ORDER BY c.display_name;

-- Must return 0.
SELECT count(*) AS unlinked_events FROM starcloset_event_draft WHERE celebrity_id IS NULL;
