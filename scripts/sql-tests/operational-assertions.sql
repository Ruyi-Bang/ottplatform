-- Test-only database. The fixture contains no real credentials.
DO $$
BEGIN
    IF (SELECT count(*) FROM ruyibang_config.environment_variable)<>2 THEN
        RAISE EXCEPTION 'Migration modified existing rows';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.views WHERE table_schema='ruyibang_config'
        AND table_name='ottplatform_environment_write' AND check_option='LOCAL' AND is_updatable='YES') THEN
        RAISE EXCEPTION 'Restricted view lost its local check option';
    END IF;
END $$;
SET ROLE ruyibang_config_ott_runtime;
DO $$
DECLARE k text;
BEGIN
    IF (SELECT count(variable_name) FROM ruyibang_config.ottplatform_environment_write)<>1 THEN
        RAISE EXCEPTION 'Unexpected visible configuration';
    END IF;
    FOREACH k IN ARRAY ARRAY['AI_BRAVE_LOCAL_DAILY_LIMIT','AI_BRAVE_LOCAL_MONTHLY_LIMIT','AI_GEMINI_LOCAL_DAILY_LIMIT','AI_GEMINI_LOCAL_MONTHLY_LIMIT','AI_GROQ_LOCAL_DAILY_LIMIT','AI_GROQ_LOCAL_MONTHLY_LIMIT','AI_OPENROUTER_LOCAL_DAILY_LIMIT','AI_OPENROUTER_LOCAL_MONTHLY_LIMIT','AI_CLOUDFLARE_LOCAL_DAILY_LIMIT','AI_CLOUDFLARE_LOCAL_MONTHLY_LIMIT','AI_OPENAI_LOCAL_DAILY_LIMIT','AI_OPENAI_LOCAL_MONTHLY_LIMIT','AI_ANTHROPIC_LOCAL_DAILY_LIMIT','AI_ANTHROPIC_LOCAL_MONTHLY_LIMIT','AI_LOCAL_TEST_BUDGET_CENTS']
    LOOP
        INSERT INTO ruyibang_config.ottplatform_environment_write(service_name,variable_name,encryption_version,nonce,encrypted_value,updated_at)
        VALUES ('OTTPLATFORM',k,1,decode('00','hex'),decode('00','hex'),now());
    END LOOP;
    UPDATE ruyibang_config.ottplatform_environment_write SET encrypted_value=decode('03','hex'),updated_at=now()
        WHERE service_name='OTTPLATFORM' AND variable_name='AI_BRAVE_LOCAL_DAILY_LIMIT';
    FOREACH k IN ARRAY ARRAY['AI_SERVICE_ENABLED','AI_BRAVE_DAILY_LIMIT','AI_BRAVE_NO_OVERAGE_VERIFIED','AI_PAID_TEST_ENABLED','AI_PAID_RESEARCH_ENABLED','AI_OPENAI_TEST_COST_VERIFIED','AI_OPENAI_TEST_MAX_REQUEST_CENTS']
    LOOP
        BEGIN
            INSERT INTO ruyibang_config.ottplatform_environment_write(service_name,variable_name,encryption_version,nonce,encrypted_value,updated_at)
            VALUES ('OTTPLATFORM',k,1,decode('00','hex'),decode('00','hex'),now());
            RAISE EXCEPTION 'Protected key accepted: %',k;
        EXCEPTION WHEN with_check_option_violation THEN NULL;
        END;
    END LOOP;
    BEGIN
        INSERT INTO ruyibang_config.ottplatform_environment_write(service_name,variable_name,encryption_version,nonce,encrypted_value,updated_at)
        VALUES ('TOKEN_SERVICE','AI_BRAVE_LOCAL_DAILY_LIMIT',1,decode('00','hex'),decode('00','hex'),now());
        RAISE EXCEPTION 'Cross-service write accepted';
    EXCEPTION WHEN with_check_option_violation THEN NULL;
    END;
    BEGIN
        PERFORM encrypted_value FROM ruyibang_config.ottplatform_environment_write;
        RAISE EXCEPTION 'Ciphertext column readable';
    EXCEPTION WHEN insufficient_privilege THEN NULL;
    END;
    BEGIN
        PERFORM variable_name FROM ruyibang_config.environment_variable;
        RAISE EXCEPTION 'Base table readable';
    EXCEPTION WHEN insufficient_privilege THEN NULL;
    END;
END $$;
RESET ROLE;
GRANT SELECT, INSERT, UPDATE ON starcloset_retailer_click_daily TO analytics_fixture_app;
SET ROLE analytics_fixture_app;
INSERT INTO starcloset_retailer_click_daily VALUES (CURRENT_DATE,'test brand','EXACT',1);
INSERT INTO starcloset_retailer_click_daily VALUES (CURRENT_DATE,'test brand','EXACT',1)
ON CONFLICT(day,brand,match_type) DO UPDATE SET clicks=starcloset_retailer_click_daily.clicks+1;
DO $$
BEGIN
    IF (SELECT sum(clicks) FROM starcloset_retailer_click_daily)<>2 THEN
        RAISE EXCEPTION 'Aggregate upsert failed';
    END IF;
    BEGIN
        INSERT INTO starcloset_retailer_click_daily VALUES (CURRENT_DATE,'test','UNKNOWN',1);
        RAISE EXCEPTION 'Invalid match type accepted';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    BEGIN
        INSERT INTO starcloset_retailer_click_daily VALUES (CURRENT_DATE,'test','SIMILAR',-1);
        RAISE EXCEPTION 'Negative count accepted';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    BEGIN
        DELETE FROM starcloset_retailer_click_daily;
        RAISE EXCEPTION 'Application has deletion access';
    EXCEPTION WHEN insufficient_privilege THEN NULL;
    END;
END $$;
RESET ROLE;
-- Test restricted maintenance on synthetic data only.
CREATE ROLE analytics_fixture_maintenance NOLOGIN;
GRANT USAGE ON SCHEMA starcloset_maintenance TO analytics_fixture_maintenance;
GRANT EXECUTE ON FUNCTION starcloset_maintenance.prune_retailer_click_aggregates() TO analytics_fixture_maintenance;
INSERT INTO starcloset_retailer_click_daily VALUES
((CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date-90,'expired','EXACT',1),
((CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date-89,'retained','EXACT',1);
SET ROLE analytics_fixture_app;
DO $$ BEGIN
    BEGIN
        PERFORM starcloset_maintenance.prune_retailer_click_aggregates();
        RAISE EXCEPTION 'App may execute maintenance';
    EXCEPTION WHEN insufficient_privilege THEN NULL;
    END;
END $$;
RESET ROLE;
SET ROLE analytics_fixture_maintenance;
DO $$ BEGIN
    BEGIN
        DELETE FROM public.starcloset_retailer_click_daily;
        RAISE EXCEPTION 'Maintenance login may delete directly';
    EXCEPTION WHEN insufficient_privilege THEN NULL;
    END;
    IF starcloset_maintenance.prune_retailer_click_aggregates()<>1 THEN
        RAISE EXCEPTION 'Expected exactly one expired aggregate removed';
    END IF;
    IF starcloset_maintenance.prune_retailer_click_aggregates()<>0 THEN
        RAISE EXCEPTION 'Repeated cleanup is not idempotent';
    END IF;
END $$;
RESET ROLE;
DO $$ BEGIN
    IF EXISTS(SELECT 1 FROM starcloset_retailer_click_daily WHERE brand='expired')
      OR NOT EXISTS(SELECT 1 FROM starcloset_retailer_click_daily WHERE brand='retained') THEN
        RAISE EXCEPTION 'Retention boundary incorrect';
    END IF;
END $$;

-- Check the monthly testing reservation upsert and hard $5 ceiling on synthetic rows.
INSERT INTO starcloset_ai_test_budget VALUES ('2026-01-01',490);
INSERT INTO starcloset_ai_test_budget VALUES ('2026-01-01',10)
ON CONFLICT(month_start) DO UPDATE SET reserved_cents=starcloset_ai_test_budget.reserved_cents+excluded.reserved_cents
WHERE starcloset_ai_test_budget.reserved_cents<=490;
INSERT INTO starcloset_ai_test_budget VALUES ('2026-01-01',1)
ON CONFLICT(month_start) DO UPDATE SET reserved_cents=starcloset_ai_test_budget.reserved_cents+excluded.reserved_cents
WHERE starcloset_ai_test_budget.reserved_cents<=499;
DO $$ BEGIN
    IF (SELECT reserved_cents FROM starcloset_ai_test_budget WHERE month_start='2026-01-01')<>500 THEN RAISE EXCEPTION 'Budget ceiling incorrect'; END IF;
    BEGIN
        INSERT INTO starcloset_ai_test_budget VALUES ('2026-02-01',501);
        RAISE EXCEPTION 'Excess budget accepted';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
END $$;
