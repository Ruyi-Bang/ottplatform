-- Apply separately, after review, using the existing schema migration process.
-- No existing catalog/media columns are modified.
CREATE TABLE IF NOT EXISTS public.starcloset_display_thumbnail (
    item_id uuid PRIMARY KEY REFERENCES public.starcloset_item_draft(id) ON DELETE CASCADE,
    item_signature text NOT NULL,
    kind text NOT NULL CHECK (kind IN ('AI_ILLUSTRATION','RETAILER_IMAGE','LOCAL_PRODUCT_VISUAL')),
    provenance text NOT NULL CHECK (length(provenance) BETWEEN 1 AND 1000),
    image_bytes bytea NOT NULL CHECK (octet_length(image_bytes) BETWEEN 1 AND 102400),
    width integer NOT NULL CHECK (width BETWEEN 1 AND 800),
    height integer NOT NULL CHECK (height BETWEEN 1 AND 600),
    approved_at timestamptz NOT NULL DEFAULT now()
);
-- Grant the existing application role SELECT, INSERT, UPDATE, DELETE on this table.
-- Approved assets are separate from source photos, original item crops and existing thumbnails.
