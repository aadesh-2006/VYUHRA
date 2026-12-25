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
 * JPA entity mapped to core_identity.organization_memberships.
 * Enforces XOR role assignment (system_role_id vs org_role_id) in PostgreSQL.
 */
@Entity
@Table(schema = "core_identity", name = "organization_memberships")
public class OrganizationMembershipEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "org_id", nullable = false, updatable = false)
    private UUID orgId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "system_role_id")
    private UUID systemRoleId;

    @Column(name = "org_role_id")
    private UUID orgRoleId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private MembershipStatus status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected OrganizationMembershipEntity() {
    }

    public static OrganizationMembershipEntity createActiveSystemMembership(
            UUID orgId,
            UUID userId,
            UUID systemRoleId
    ) {
        Instant now = Instant.now();
        OrganizationMembershipEntity entity = new OrganizationMembershipEntity();
        entity.id = UUID.randomUUID();
        entity.orgId = orgId;
        entity.userId = userId;
        entity.systemRoleId = systemRoleId;
        entity.orgRoleId = null;
        entity.status = MembershipStatus.ACTIVE;
        entity.createdAt = now;
        entity.updatedAt = now;
        return entity;
    }

    public static OrganizationMembershipEntity createInvitedSystemOrOrgMembership(
            UUID orgId,
            UUID userId,
            UUID systemRoleId,
            UUID orgRoleId
    ) {
        Instant now = Instant.now();
        OrganizationMembershipEntity entity = new OrganizationMembershipEntity();
        entity.id = UUID.randomUUID();
        entity.orgId = orgId;
        entity.userId = userId;
        entity.systemRoleId = systemRoleId;
        entity.orgRoleId = orgRoleId;
        entity.status = MembershipStatus.INVITED;
        entity.createdAt = now;
        entity.updatedAt = now;
        return entity;
    }

    public void reInvite(UUID systemRoleId, UUID orgRoleId) {
        this.systemRoleId = systemRoleId;
        this.orgRoleId = orgRoleId;
        this.status = MembershipStatus.INVITED;
        this.updatedAt = Instant.now();
    }

    public void acceptInvitation(UUID systemRoleId, UUID orgRoleId) {
        this.systemRoleId = systemRoleId;
        this.orgRoleId = orgRoleId;
        this.status = MembershipStatus.ACTIVE;
        this.updatedAt = Instant.now();
    }

    public void updateRole(UUID systemRoleId, UUID orgRoleId) {
        this.systemRoleId = systemRoleId;
        this.orgRoleId = orgRoleId;
        this.updatedAt = Instant.now();
    }

    public void revoke() {
        this.status = MembershipStatus.REVOKED;
        this.updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrgId() {
        return orgId;
    }

    public UUID getUserId() {
        return userId;
    }

    public UUID getSystemRoleId() {
        return systemRoleId;
    }

    public UUID getOrgRoleId() {
        return orgRoleId;
    }

    public MembershipStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
