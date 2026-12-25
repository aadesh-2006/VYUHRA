package com.vyuhra.core.organization;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * JPA entity mapped to core_identity.organization_invitations.
 * Stores only keyed HMAC-SHA-256 email_hash, never raw email addresses.
 */
@Entity
@Table(schema = "core_identity", name = "organization_invitations")
public class OrganizationInvitationEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "org_id", nullable = false, updatable = false)
    private UUID orgId;

    @Column(name = "email_hash", nullable = false, updatable = false, length = 128)
    private String emailHash;

    @Column(name = "system_role_id", updatable = false)
    private UUID systemRoleId;

    @Column(name = "org_role_id", updatable = false)
    private UUID orgRoleId;

    @Column(name = "invited_by_membership_id", nullable = false, updatable = false)
    private UUID invitedByMembershipId;

    @Column(name = "invited_by_user_id", nullable = false, updatable = false)
    private UUID invitedByUserId;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private InvitationStatus status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected OrganizationInvitationEntity() {
    }

    public static OrganizationInvitationEntity createPending(
            UUID orgId,
            String emailHash,
            UUID systemRoleId,
            UUID orgRoleId,
            UUID invitedByMembershipId,
            UUID invitedByUserId,
            Instant expiresAt
    ) {
        OrganizationInvitationEntity entity = new OrganizationInvitationEntity();
        entity.id = UUID.randomUUID();
        entity.orgId = orgId;
        entity.emailHash = emailHash;
        entity.systemRoleId = systemRoleId;
        entity.orgRoleId = orgRoleId;
        entity.invitedByMembershipId = invitedByMembershipId;
        entity.invitedByUserId = invitedByUserId;
        entity.expiresAt = expiresAt;
        entity.status = InvitationStatus.PENDING;
        entity.createdAt = Instant.now();
        return entity;
    }

    public void markAccepted() {
        this.status = InvitationStatus.ACCEPTED;
    }

    public void markExpired() {
        this.status = InvitationStatus.EXPIRED;
    }

    public void markRevoked() {
        this.status = InvitationStatus.REVOKED;
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrgId() {
        return orgId;
    }

    public String getEmailHash() {
        return emailHash;
    }

    public UUID getSystemRoleId() {
        return systemRoleId;
    }

    public UUID getOrgRoleId() {
        return orgRoleId;
    }

    public UUID getInvitedByMembershipId() {
        return invitedByMembershipId;
    }

    public UUID getInvitedByUserId() {
        return invitedByUserId;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public InvitationStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
