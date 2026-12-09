-- Review and provision with the existing StarCloset PostgreSQL schema.
-- Apply only to a nonproduction database first. No provider calls are enabled by this migration.
CREATE TABLE IF NOT EXISTS starcloset_ai_usage (
    provider text NOT NULL CHECK (provider IN ('GEMINI','GROQ','OPENROUTER','OPENAI','ANTHROPIC','BRAVE','CLOUDFLARE')),
    period text NOT NULL CHECK (period IN ('DAY','MONTH')),
    period_start date NOT NULL,
    attempts integer NOT NULL CHECK (attempts >= 0),
    PRIMARY KEY (provider, period, period_start)
);
-- Grant the existing restricted StarCloset application role SELECT, INSERT, UPDATE on this table.
-- Keep the ledger out of public catalog APIs; no secrets or photo content are stored.
