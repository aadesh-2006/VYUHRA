-- V5: Enforce at most one PENDING invitation per (org_id, email_hash)
CREATE UNIQUE INDEX uq_org_invitations_pending_email
    ON core_identity.organization_invitations (org_id, email_hash)
    WHERE status = 'PENDING';
