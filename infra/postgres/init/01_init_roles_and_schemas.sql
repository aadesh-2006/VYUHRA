-- VYUHRA Phase 1.2 PostgreSQL Bootstrap: Roles, Schemas, and Least-Privilege Grants
-- Executed by database bootstrap/superuser only.
-- Local-dev role passwords match .env.example; production environments must provision secrets via KMS/Secrets Manager.

REVOKE CREATE ON SCHEMA public FROM PUBLIC;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'migrator_role') THEN
        CREATE ROLE migrator_role LOGIN PASSWORD 'migrator_local_dev' NOSUPERUSER NOCREATEDB NOCREATEROLE;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'core_app') THEN
        CREATE ROLE core_app LOGIN PASSWORD 'core_app_local_dev' NOSUPERUSER NOCREATEDB NOCREATEROLE;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ai_runtime_app') THEN
        CREATE ROLE ai_runtime_app LOGIN PASSWORD 'ai_runtime_local_dev' NOSUPERUSER NOCREATEDB NOCREATEROLE;
    END IF;
END
$$;

-- Core-owned schemas (owned exclusively by migrator_role; managed by Core Flyway)
CREATE SCHEMA IF NOT EXISTS core_identity AUTHORIZATION migrator_role;
CREATE SCHEMA IF NOT EXISTS core_brand AUTHORIZATION migrator_role;
CREATE SCHEMA IF NOT EXISTS core_integrations AUTHORIZATION migrator_role;
CREATE SCHEMA IF NOT EXISTS core_intelligence AUTHORIZATION migrator_role;
CREATE SCHEMA IF NOT EXISTS core_campaigns AUTHORIZATION migrator_role;
CREATE SCHEMA IF NOT EXISTS core_execution AUTHORIZATION migrator_role;

-- Isolated AI Runtime schema (owned by migrator_role; provisioned separately from Core Flyway)
CREATE SCHEMA IF NOT EXISTS ai_runtime AUTHORIZATION migrator_role;

-- Lock down schema access from PUBLIC
REVOKE ALL ON SCHEMA core_identity, core_brand, core_integrations, core_intelligence, core_campaigns, core_execution, ai_runtime FROM PUBLIC;

-- Core runtime role: USAGE + DML-only via default privileges (no schema ownership or DDL)
GRANT USAGE ON SCHEMA core_identity, core_brand, core_integrations, core_intelligence, core_campaigns, core_execution TO core_app;

ALTER DEFAULT PRIVILEGES FOR ROLE migrator_role IN SCHEMA core_identity, core_brand, core_integrations, core_intelligence, core_campaigns, core_execution
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO core_app;

ALTER DEFAULT PRIVILEGES FOR ROLE migrator_role IN SCHEMA core_identity, core_brand, core_integrations, core_intelligence, core_campaigns, core_execution
    GRANT USAGE, SELECT ON SEQUENCES TO core_app;

-- AI Runtime role: USAGE + DML-only on ai_runtime ONLY; zero privileges on any core_* schema
GRANT USAGE ON SCHEMA ai_runtime TO ai_runtime_app;

ALTER DEFAULT PRIVILEGES FOR ROLE migrator_role IN SCHEMA ai_runtime
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO ai_runtime_app;

ALTER DEFAULT PRIVILEGES FOR ROLE migrator_role IN SCHEMA ai_runtime
    GRANT USAGE, SELECT ON SEQUENCES TO ai_runtime_app;
