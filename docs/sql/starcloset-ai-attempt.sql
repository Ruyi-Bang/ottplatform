-- Additive migration. Provision the quota ledger first (starcloset-ai-usage.sql).
-- Test in a non-production branch before applying to the production database.
-- No external provider calls, no existing rows changed, and no raw prompts or responses stored.
CREATE TABLE IF NOT EXISTS public.starcloset_ai_attempt (
    id uuid PRIMARY KEY,
    provider text NOT NULL CHECK (provider IN ('GEMINI','GROQ','OPENROUTER','OPENAI','ANTHROPIC','BRAVE','CLOUDFLARE')),
    capability text NOT NULL CHECK (capability IN ('VISION','TEXT','SEARCH','IMAGE')),
    model text NOT NULL CHECK (length(model)<=256),
    started_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at timestamptz,
    outcome text NOT NULL CHECK (outcome IN ('RESERVED','RESPONSE_RECEIVED','INVALID_RESPONSE','HTTP_ERROR','TRANSPORT_ERROR','CLIENT_ERROR')),
    duration_ms bigint CHECK (duration_ms BETWEEN 0 AND 86400000),
    input_tokens bigint CHECK (input_tokens BETWEEN 0 AND 100000000),
    output_tokens bigint CHECK (output_tokens BETWEEN 0 AND 100000000),
    returned_images integer CHECK (returned_images BETWEEN 0 AND 1),
    http_status integer CHECK (http_status BETWEEN 100 AND 599),
    CHECK ((outcome='RESERVED' AND finished_at IS NULL AND duration_ms IS NULL) OR
           (outcome<>'RESERVED' AND finished_at IS NOT NULL AND duration_ms IS NOT NULL))
);
CREATE INDEX IF NOT EXISTS starcloset_ai_attempt_started_idx ON public.starcloset_ai_attempt(started_at);
-- Grant SELECT, INSERT, UPDATE on this table to the existing restricted application role.
-- No billing amounts are inferred. Returned images are not provider billing units.
-- Retention policy must be reviewed before deleting historical records.
