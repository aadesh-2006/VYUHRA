package com.vyuhra.core.organization;

import com.vyuhra.core.audit.AuditLogService;
import com.vyuhra.core.common.DomainException;
import com.vyuhra.core.identity.SystemRoleEntity;
import com.vyuhra.core.identity.SystemRoleRepository;
import com.vyuhra.core.identity.UserEntity;
import com.vyuhra.core.identity.UserLookupService;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Transactional organization lifecycle and tenant-scoped retrieval service.
 */
@Service
public class OrganizationService {

    static final String ORG_ADMIN_ROLE_NAME = "ORG_ADMIN";
    static final String SLUG_UNIQUE_CONSTRAINT = "organizations_slug_key";

    private final UserLookupService userLookupService;
    private final OrganizationRepository organizationRepository;
    private final OrganizationMembershipRepository membershipRepository;
    private final SystemRoleRepository systemRoleRepository;
    private final AuditLogService auditLogService;

    public OrganizationService(
            UserLookupService userLookupService,
            OrganizationRepository organizationRepository,
            OrganizationMembershipRepository membershipRepository,
            SystemRoleRepository systemRoleRepository,
            AuditLogService auditLogService
    ) {
        this.userLookupService = userLookupService;
        this.organizationRepository = organizationRepository;
        this.membershipRepository = membershipRepository;
        this.systemRoleRepository = systemRoleRepository;
        this.auditLogService = auditLogService;
    }

    @Transactional
    public OrganizationResponse createOrganization(
            Jwt jwt,
            CreateOrganizationRequest request,
            UUID correlationId
    ) {
        Objects.requireNonNull(correlationId, "correlationId is required.");
        UserEntity actor = userLookupService.resolveActiveUser(jwt);

        if (request == null || request.name() == null || request.name().isBlank()) {
            throw DomainException.validationError("Organization name must not be blank.");
        }
        String normalizedName = request.name().trim();
        if (normalizedName.length() > 255) {
            throw DomainException.validationError("Organization name must not exceed 255 characters.");
        }
        String normalizedSlug = SlugNormalizer.resolveAndValidate(normalizedName, request.slug());

        SystemRoleEntity orgAdminRole = systemRoleRepository.findByName(ORG_ADMIN_ROLE_NAME)
                .orElseThrow(() -> new IllegalStateException("Canonical system role ORG_ADMIN is missing."));

        OrganizationEntity org = OrganizationEntity.createActive(normalizedName, normalizedSlug);
        try {
            org = organizationRepository.saveAndFlush(org);
        } catch (DataIntegrityViolationException ex) {
            if (isSlugUniqueViolation(ex)) {
                throw DomainException.conflict("ORG_SLUG_CONFLICT",
                        "An organization with this slug already exists.");
            }
            throw ex;
        }

        OrganizationMembershipEntity membership = OrganizationMembershipEntity.createActiveSystemMembership(
                org.getId(),
                actor.getId(),
                orgAdminRole.getId()
        );
        membership = membershipRepository.saveAndFlush(membership);

        String actorSnapshot = actor.getExternalIssuer() + "|" + actor.getExternalSubjectId();
        auditLogService.recordHumanAction(
                org.getId(),
                null,
                membership.getId(),
                actor.getId(),
                actorSnapshot,
                "ORG_CREATED",
                "ORGANIZATION",
                org.getId(),
                correlationId,
                Map.of("slug", org.getSlug())
        );

        return OrganizationResponse.from(org);
    }

    @Transactional(readOnly = true)
    public OrganizationResponse getOrganization(Jwt jwt, UUID orgId) {
        UserEntity actor = userLookupService.resolveActiveUser(jwt);
        membershipRepository.findByOrgIdAndUserIdAndStatus(orgId, actor.getId(), MembershipStatus.ACTIVE)
                .orElseThrow(() -> DomainException.notFound("Organization was not found."));

        OrganizationEntity org = organizationRepository.findById(orgId)
                .orElseThrow(() -> DomainException.notFound("Organization was not found."));
        return OrganizationResponse.from(org);
    }

    private static boolean isSlugUniqueViolation(DataIntegrityViolationException ex) {
        Throwable current = ex;
        while (current != null) {
            if (current instanceof ConstraintViolationException cve
                    && SLUG_UNIQUE_CONSTRAINT.equalsIgnoreCase(cve.getConstraintName())) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
