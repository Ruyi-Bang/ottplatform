-- Apply manually in Neon. No social accounts, tokens, or paid APIs are required.
-- Publishing an item queues an EVENT-level editorial draft; never posts externally.
BEGIN;
CREATE TABLE IF NOT EXISTS starcloset_social_post (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    event_id uuid NOT NULL REFERENCES starcloset_event_draft(id) ON DELETE CASCADE,
    platform varchar(20) NOT NULL DEFAULT 'INSTAGRAM',
    status varchar(20) NOT NULL DEFAULT 'DRAFT',
    caption varchar(2200),
    updated_at timestamptz NOT NULL DEFAULT now(),
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT starcloset_social_event_platform UNIQUE(event_id,platform),
    CONSTRAINT starcloset_social_platform_check CHECK(platform IN ('INSTAGRAM','FACEBOOK','YOUTUBE','TIKTOK','X')),
    CONSTRAINT starcloset_social_status_check CHECK(status IN ('DRAFT','REVIEWED'))
);
-- Queue one draft per event, never one per fashion item. Republishing invalidates review.
CREATE OR REPLACE FUNCTION starcloset_queue_social_draft() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        UPDATE starcloset_social_post SET status='DRAFT',updated_at=now()
        WHERE event_id=OLD.event_id;
        RETURN OLD;
    END IF;
    INSERT INTO starcloset_social_post(event_id,platform)
    VALUES(NEW.event_id,'INSTAGRAM')
    ON CONFLICT(event_id,platform) DO UPDATE SET status='DRAFT',updated_at=now();
    RETURN NEW;
END $$;
DROP TRIGGER IF EXISTS starcloset_queue_social_draft ON starcloset_published_item;
CREATE TRIGGER starcloset_queue_social_draft
AFTER INSERT OR UPDATE OR DELETE ON starcloset_published_item
FOR EACH ROW EXECUTE FUNCTION starcloset_queue_social_draft();
-- Backfill existing published events.
INSERT INTO starcloset_social_post(event_id,platform)
SELECT DISTINCT event_id,'INSTAGRAM' FROM starcloset_published_item
ON CONFLICT(event_id,platform) DO NOTHING;
COMMIT;
SELECT status,count(*) FROM starcloset_social_post GROUP BY status;
