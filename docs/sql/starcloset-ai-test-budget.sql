-- Optional paid text testing ledger. Review and apply in nonproduction first.
-- The application reserves conservatively estimated maximum charges before outbound test calls.
-- This is not a provider invoice or a provider-enforced spend limit.
CREATE TABLE IF NOT EXISTS starcloset_ai_test_budget (
    month_start date PRIMARY KEY CHECK (extract(day FROM month_start)=1),
    reserved_cents integer NOT NULL CHECK (reserved_cents BETWEEN 0 AND 500)
);
-- Grant only SELECT, INSERT, UPDATE to the existing application role.
-- No credentials, prompts, or personal data are stored. No provider activation occurs.
