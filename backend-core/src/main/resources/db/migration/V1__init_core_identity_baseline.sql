-- V1: Core Identity baseline schema (executed exclusively by migrator_role; Core schemas only).
-- Matches DATABASE_DESIGN.md Section 4 composite keys and role-isolation constraints.

CREATE TABLE core_identity.users (
    id                  UUID PRIMARY KEY,
    external_subject_id VARCHAR(255) NOT NULL UNIQUE,
    email               VARCHAR(320) NOT NULL,
    display_name        VARCHAR(255) NOT NULL,
    status              VARCHAR(32)  NOT NULL CHECK (status IN ('ACTIVE', 'DISABLED')),
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE core_identity.organizations (
    id         UUID PRIMARY KEY,
    name       VARCHAR(255) NOT NULL,
    slug       VARCHAR(128) NOT NULL UNIQUE,
    status     VARCHAR(32)  NOT NULL CHECK (status IN ('ACTIVE', 'SUSPENDED', 'OFFBOARDING')),
    created_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE core_identity.system_roles (
    id   UUID PRIMARY KEY,
    name VARCHAR(64) NOT NULL UNIQUE
);

CREATE TABLE core_identity.organization_roles (
    id     UUID PRIMARY KEY,
    org_id UUID        NOT NULL REFERENCES core_identity.organizations (id),
    name   VARCHAR(64) NOT NULL,
    UNIQUE (org_id, id),
    UNIQUE (org_id, name)
);

CREATE TABLE core_identity.permissions (
    id             UUID PRIMARY KEY,
    permission_key VARCHAR(128) NOT NULL UNIQUE
);

CREATE TABLE core_identity.organization_memberships (
    id             UUID PRIMARY KEY,
    org_id         UUID        NOT NULL REFERENCES core_identity.organizations (id),
    user_id        UUID        NOT NULL REFERENCES core_identity.users (id),
    system_role_id UUID        NULL REFERENCES core_identity.system_roles (id),
    org_role_id    UUID        NULL,
    status         VARCHAR(32) NOT NULL CHECK (status IN ('ACTIVE', 'INVITED', 'REVOKED')),
    created_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (org_id, id),
    UNIQUE (org_id, user_id),
    UNIQUE (org_id, id, user_id),
    CONSTRAINT chk_membership_single_role CHECK ((system_role_id IS NOT NULL) <> (org_role_id IS NOT NULL)),
    CONSTRAINT fk_membership_org_role FOREIGN KEY (org_id, org_role_id)
        REFERENCES core_identity.organization_roles (org_id, id)
);

CREATE TABLE core_identity.organization_invitations (
    id                       UUID PRIMARY KEY,
    org_id                   UUID        NOT NULL REFERENCES core_identity.organizations (id),
    email_hash               VARCHAR(128) NOT NULL,
    system_role_id           UUID        NULL REFERENCES core_identity.system_roles (id),
    org_role_id              UUID        NULL,
    invited_by_membership_id UUID        NOT NULL,
    invited_by_user_id       UUID        NOT NULL,
    expires_at               TIMESTAMPTZ NOT NULL,
    status                   VARCHAR(32) NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'REVOKED')),
    created_at               TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_invitation_single_role CHECK ((system_role_id IS NOT NULL) <> (org_role_id IS NOT NULL)),
    CONSTRAINT fk_invitation_org_role FOREIGN KEY (org_id, org_role_id)
        REFERENCES core_identity.organization_roles (org_id, id),
    CONSTRAINT fk_invitation_actor FOREIGN KEY (org_id, invited_by_membership_id, invited_by_user_id)
        REFERENCES core_identity.organization_memberships (org_id, id, user_id)
);
