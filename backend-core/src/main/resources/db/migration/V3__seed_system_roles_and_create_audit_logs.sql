-- V3: Seed canonical system roles and create append-only core_execution.audit_logs
-- Executed exclusively by migrator_role. V1 and V2 remain untouched.

INSERT INTO core_identity.system_roles (id, name)
VALUES
    ('00000000-0000-4000-8000-000000000001', 'ORG_ADMIN'),
    ('00000000-0000-4000-8000-000000000002', 'BRAND_MANAGER'),
    ('00000000-0000-4000-8000-000000000003', 'STRATEGIST'),
    ('00000000-0000-4000-8000-000000000004', 'REVIEWER'),
    ('00000000-0000-4000-8000-000000000005', 'ANALYST'),
    ('00000000-0000-4000-8000-000000000006', 'VIEWER')
ON CONFLICT (name) DO NOTHING;

-- Audit log table (DATABASE_DESIGN.md Section 2, Section 4, Section 17).
-- Note: Phase 1.4 will drop chk_audit_logs_org_scope_only and add the composite
-- FOREIGN KEY (org_id, brand_id) REFERENCES core_brand.brands (org_id, id).
CREATE TABLE core_execution.audit_logs (
    id                     UUID         PRIMARY KEY,
    org_id                 UUID         NOT NULL REFERENCES core_identity.organizations (id),
    brand_id               UUID         NULL,
    actor_membership_id    UUID         NULL,
    actor_user_id          UUID         NULL,
    actor_subject_snapshot VARCHAR(255) NOT NULL,
    action                 VARCHAR(128) NOT NULL,
    target_type            VARCHAR(64)  NOT NULL,
    target_id              UUID         NULL,
    correlation_id         UUID         NOT NULL,
    details_jsonb          JSONB        NOT NULL DEFAULT '{}'::jsonb,
    created_at             TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_audit_logs_org_scope_only CHECK (brand_id IS NULL),
    CONSTRAINT chk_audit_logs_actor_nullability CHECK ((actor_membership_id IS NULL) = (actor_user_id IS NULL)),
    CONSTRAINT fk_audit_logs_actor_membership FOREIGN KEY (org_id, actor_membership_id, actor_user_id)
        REFERENCES core_identity.organization_memberships (org_id, id, user_id)
);

-- Keyset cursor pagination index (API_CONTRACTS.md Section 6 & 8N) and trace lookup
CREATE INDEX idx_audit_logs_org_created_id
    ON core_execution.audit_logs (org_id, created_at DESC, id DESC);

CREATE INDEX idx_audit_logs_correlation_id
    ON core_execution.audit_logs (correlation_id);

-- Enforce append-only privileges at the PostgreSQL level:
-- Clear any inherited/default privileges first, then grant SELECT + INSERT only to core_app.
-- Security note: This prevents ordinary application UPDATE/DELETE/TRUNCATE by core_app,
-- but does not independently authenticate events inserted by a compromised application process.
REVOKE ALL ON TABLE core_execution.audit_logs FROM PUBLIC;
REVOKE ALL ON TABLE core_execution.audit_logs FROM core_app;
REVOKE ALL ON TABLE core_execution.audit_logs FROM ai_runtime_app;
GRANT SELECT, INSERT ON TABLE core_execution.audit_logs TO core_app;
