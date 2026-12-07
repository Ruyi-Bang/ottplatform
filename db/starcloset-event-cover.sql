-- Run manually in the StarCloset Neon database before enabling event covers.
-- No automatic schema creation in the Java application.
CREATE TABLE IF NOT EXISTS starcloset_event_cover (
    event_id uuid PRIMARY KEY REFERENCES starcloset_event_draft(id) ON DELETE CASCADE,
    preview_bytes bytea NOT NULL CHECK (octet_length(preview_bytes) BETWEEN 1 AND 307200),
    thumbnail_bytes bytea NOT NULL CHECK (octet_length(thumbnail_bytes) BETWEEN 1 AND 24576),
    public_approved boolean NOT NULL DEFAULT false,
    updated_at timestamptz NOT NULL DEFAULT now()
);
