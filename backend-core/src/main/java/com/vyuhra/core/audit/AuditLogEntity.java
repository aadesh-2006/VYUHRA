package com.vyuhra.core.audit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Immutable JPA entity mapped to core_execution.audit_logs.
 * Internal persistence entity — never exposed directly as a public API contract.
 */
@Entity
@Table(schema = "core_execution", name = "audit_logs")
public class AuditLogEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "org_id", nullable = false, updatable = false)
    private UUID orgId;

    @Column(name = "brand_id", updatable = false)
    private UUID brandId;

    @Column(name = "actor_membership_id", updatable = false)
    private UUID actorMembershipId;

    @Column(name = "actor_user_id", updatable = false)
    private UUID actorUserId;

    @Column(name = "actor_subject_snapshot", nullable = false, updatable = false, length = 1024)
    private String actorSubjectSnapshot;

    @Column(name = "action", nullable = false, updatable = false, length = 128)
    private String action;

    @Column(name = "target_type", nullable = false, updatable = false, length = 64)
    private String targetType;

    @Column(name = "target_id", updatable = false)
    private UUID targetId;

    @Column(name = "correlation_id", nullable = false, updatable = false)
    private UUID correlationId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "details_jsonb", nullable = false, updatable = false, columnDefinition = "jsonb")
    private Map<String, Object> detailsJsonb;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AuditLogEntity() {
    }

    static AuditLogEntity create(
            UUID orgId,
            UUID brandId,
            UUID actorMembershipId,
            UUID actorUserId,
            String actorSubjectSnapshot,
            String action,
            String targetType,
            UUID targetId,
            UUID correlationId,
            Map<String, Object> detailsJsonb
    ) {
        AuditLogEntity entity = new AuditLogEntity();
        entity.id = UUID.randomUUID();
        entity.orgId = orgId;
        entity.brandId = brandId;
        entity.actorMembershipId = actorMembershipId;
        entity.actorUserId = actorUserId;
        entity.actorSubjectSnapshot = actorSubjectSnapshot;
        entity.action = action;
        entity.targetType = targetType;
        entity.targetId = targetId;
        entity.correlationId = correlationId;
        entity.detailsJsonb = detailsJsonb == null ? Map.of() : Map.copyOf(detailsJsonb);
        entity.createdAt = Instant.now();
        return entity;
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrgId() {
        return orgId;
    }

    public UUID getBrandId() {
        return brandId;
    }

    public UUID getActorMembershipId() {
        return actorMembershipId;
    }

    public UUID getActorUserId() {
        return actorUserId;
    }

    public String getActorSubjectSnapshot() {
        return actorSubjectSnapshot;
    }

    public String getAction() {
        return action;
    }

    public String getTargetType() {
        return targetType;
    }

    public UUID getTargetId() {
        return targetId;
    }

    public UUID getCorrelationId() {
        return correlationId;
    }

    public Map<String, Object> getDetailsJsonb() {
        return detailsJsonb;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
