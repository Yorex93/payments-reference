-- Which providers staff have stopped, and who changed it. The latest row of a provider decides.
CREATE TABLE IF NOT EXISTS provider_switches (
    provider_code STRING(64) NOT NULL,
    changed_at TIMESTAMP NOT NULL OPTIONS (allow_commit_timestamp = true),
    stopped BOOL NOT NULL,
    actor STRING(128) NOT NULL,
    reason STRING(256) NOT NULL,
) PRIMARY KEY (provider_code, changed_at DESC);
