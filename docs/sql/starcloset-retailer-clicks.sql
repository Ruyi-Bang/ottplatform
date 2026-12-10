-- Review in a nonproduction database before provisioning. Collection defaults to disabled.
-- No visitor IDs, IP addresses, full retailer URLs, or individual event rows.
CREATE TABLE IF NOT EXISTS starcloset_retailer_click_daily (
    day date NOT NULL,
    brand varchar(160) NOT NULL,
    match_type text NOT NULL CHECK (match_type IN ('EXACT','SIMILAR')),
    clicks bigint NOT NULL CHECK (clicks >= 0),
    PRIMARY KEY (day, brand, match_type)
);
-- Grant the restricted application role SELECT, INSERT, UPDATE on this table.
-- Before enabling, arrange a daily maintenance job under a separate authorized role:
-- DELETE FROM starcloset_retailer_click_daily WHERE day < (CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date - 89;
-- Do not apply this script automatically on application startup.
