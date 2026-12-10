-- Synthetic database only. Never run against production.
CREATE SCHEMA ruyibang_config;
CREATE TABLE ruyibang_config.environment_variable (
    service_name text NOT NULL,
    variable_name text NOT NULL,
    encryption_version int NOT NULL,
    nonce bytea NOT NULL,
    encrypted_value bytea NOT NULL,
    updated_at timestamptz NOT NULL,
    PRIMARY KEY(service_name,variable_name)
);
CREATE VIEW ruyibang_config.ottplatform_environment_write AS
SELECT service_name,variable_name,encryption_version,nonce,encrypted_value,updated_at
FROM ruyibang_config.environment_variable
WHERE service_name='OTTPLATFORM' AND variable_name IN ('CONTENT_COUNTRY','OPENAI_API_KEY','GEMINI_API_KEY','GROQ_API_KEY','OPENROUTER_API_KEY','ANTHROPIC_API_KEY','BRAVE_SEARCH_API_KEY','CLOUDFLARE_API_TOKEN','CLOUDFLARE_ACCOUNT_ID','TMDB_AUTH_TOKEN','STAR_CLOSET_SEARCH_CONSOLE_CLIENT_ID','STAR_CLOSET_SEARCH_CONSOLE_CLIENT_SECRET','STAR_CLOSET_SEARCH_CONSOLE_REFRESH_TOKEN','SPRING_AI_OPENAI_CHAT_OPTIONS_MODEL','SPRING_AI_OPENAI_CHAT_OPTIONS_MAX_TOKENS','SPRING_AI_OPENAI_CHAT_OPTIONS_TEMPERATURE','SPRING_AI_OPENAI_CHAT_OPTIONS_STREAM','TMDB_URL','STARCLOSET_STORAGE_ACCESS_KEY','STARCLOSET_STORAGE_SECRET_KEY','STARCLOSET_STORAGE_BUCKET','STARCLOSET_STORAGE_REGION')
WITH LOCAL CHECK OPTION;
CREATE ROLE ruyibang_config_ott_runtime NOLOGIN;
GRANT USAGE ON SCHEMA ruyibang_config TO ruyibang_config_ott_runtime;
GRANT SELECT(service_name,variable_name,updated_at),
    INSERT(service_name,variable_name,encryption_version,nonce,encrypted_value,updated_at),
    UPDATE(nonce,encrypted_value,encryption_version,updated_at)
ON ruyibang_config.ottplatform_environment_write TO ruyibang_config_ott_runtime;
INSERT INTO ruyibang_config.environment_variable VALUES
('OTTPLATFORM','CONTENT_COUNTRY',1,decode('00','hex'),decode('01','hex'),TIMESTAMPTZ '2026-01-01 00:00:00Z'),
('TOKEN_SERVICE','SECURITY_TOKEN',1,decode('00','hex'),decode('02','hex'),TIMESTAMPTZ '2026-01-01 00:00:00Z');
CREATE ROLE analytics_fixture_app NOLOGIN;
