package com.vyuhra.core.audit;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Transactional append-only audit log writer participating in the caller's business transaction.
 *
 * <p>Security boundary: PostgreSQL privileges (SELECT + INSERT only for core_app; UPDATE/DELETE/TRUNCATE revoked)
 * prevent ordinary application modifications or deletions, but do not independently guarantee authenticity
 * of audit events inserted by a compromised application process.</p>
 */
@Service
public class AuditLogService {

    private final AuditLogRepository auditLogRepository;

    public AuditLogService(AuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public AuditLogEntity recordHumanAction(
            UUID orgId,
            UUID brandId,
            UUID actorMembershipId,
            UUID actorUserId,
            String actorSubjectSnapshot,
            String action,
            String targetType,
            UUID targetId,
            UUID correlationId,
            Map<String, Object> details
    ) {
        Objects.requireNonNull(actorMembershipId, "actorMembershipId is required for human audit actions.");
        Objects.requireNonNull(actorUserId, "actorUserId is required for human audit actions.");
        return persist(orgId, brandId, actorMembershipId, actorUserId, actorSubjectSnapshot,
                action, targetType, targetId, correlationId, details);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public AuditLogEntity recordSystemAction(
            UUID orgId,
            UUID brandId,
            String systemActorSnapshot,
            String action,
            String targetType,
            UUID targetId,
            UUID correlationId,
            Map<String, Object> details
    ) {
        return persist(orgId, brandId, null, null, systemActorSnapshot,
                action, targetType, targetId, correlationId, details);
    }

    private AuditLogEntity persist(
            UUID orgId,
            UUID brandId,
            UUID actorMembershipId,
            UUID actorUserId,
            String actorSubjectSnapshot,
            String action,
            String targetType,
            UUID targetId,
            UUID correlationId,
            Map<String, Object> details
    ) {
        Objects.requireNonNull(orgId, "orgId is required.");
        Objects.requireNonNull(correlationId, "correlationId is required.");
        if (!StringUtils.hasText(actorSubjectSnapshot)) {
            throw new IllegalArgumentException("actorSubjectSnapshot must not be blank.");
        }
        if (!StringUtils.hasText(action)) {
            throw new IllegalArgumentException("action must not be blank.");
        }
        if (!StringUtils.hasText(targetType)) {
            throw new IllegalArgumentException("targetType must not be blank.");
        }

        AuditLogEntity entity = AuditLogEntity.create(
                orgId,
                brandId,
                actorMembershipId,
                actorUserId,
                actorSubjectSnapshot.trim(),
                action.trim(),
                targetType.trim(),
                targetId,
                correlationId,
                details
        );
        return auditLogRepository.saveAndFlush(entity);
    }
}
