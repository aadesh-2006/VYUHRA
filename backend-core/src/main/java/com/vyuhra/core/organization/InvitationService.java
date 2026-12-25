package com.vyuhra.core.organization;

import com.vyuhra.core.audit.AuditLogService;
import com.vyuhra.core.common.DomainException;
import com.vyuhra.core.identity.ExternalIdentity;
import com.vyuhra.core.identity.JwtSubjectResolver;
import com.vyuhra.core.identity.SystemRoleEntity;
import com.vyuhra.core.identity.SystemRoleRepository;
import com.vyuhra.core.identity.UserEntity;
import com.vyuhra.core.identity.UserLookupService;
import com.vyuhra.core.identity.UserRepository;
import com.vyuhra.core.identity.UserStatus;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Transactional organization invitation creation, discovery, and acceptance service.
 * Note: Notification/email delivery is outside Phase 1.3C scope.
 */
@Service
public class InvitationService {

    static final int INVITATION_EXPIRY_DAYS = 7;
    static final String PENDING_INVITATION_UNIQUE_INDEX = "uq_org_invitations_pending_email";

    private final JwtSubjectResolver jwtSubjectResolver;
    private final UserLookupService userLookupService;
    private final UserRepository userRepository;
    private final OrganizationRepository organizationRepository;
    private final OrganizationMembershipRepository membershipRepository;
    private final OrganizationInvitationRepository invitationRepository;
    private final SystemRoleRepository systemRoleRepository;
    private final OrganizationRoleRepository organizationRoleRepository;
    private final RoleResolutionHelper roleResolutionHelper;
    private final EmailHashService emailHashService;
    private final AuditLogService auditLogService;

    public InvitationService(
            JwtSubjectResolver jwtSubjectResolver,
            UserLookupService userLookupService,
            UserRepository userRepository,
            OrganizationRepository organizationRepository,
            OrganizationMembershipRepository membershipRepository,
            OrganizationInvitationRepository invitationRepository,
            SystemRoleRepository systemRoleRepository,
            OrganizationRoleRepository organizationRoleRepository,
            RoleResolutionHelper roleResolutionHelper,
            EmailHashService emailHashService,
            AuditLogService auditLogService
    ) {
        this.jwtSubjectResolver = jwtSubjectResolver;
        this.userLookupService = userLookupService;
        this.userRepository = userRepository;
        this.organizationRepository = organizationRepository;
        this.membershipRepository = membershipRepository;
        this.invitationRepository = invitationRepository;
        this.systemRoleRepository = systemRoleRepository;
        this.organizationRoleRepository = organizationRoleRepository;
        this.roleResolutionHelper = roleResolutionHelper;
        this.emailHashService = emailHashService;
        this.auditLogService = auditLogService;
    }

    @Transactional
    public InvitationResponse createInvitation(
            Jwt jwt,
            UUID orgId,
            CreateInvitationRequest request,
            UUID correlationId
    ) {
        Objects.requireNonNull(correlationId, "correlationId is required.");
        ExternalIdentity identity = jwtSubjectResolver.resolve(jwt);
        OrganizationEntity org = organizationRepository.findByIdForUpdate(orgId)
                .orElseThrow(() -> DomainException.notFound("Organization was not found."));

        UserEntity actor = userLookupService.resolveActiveUser(identity);
        OrganizationMembershipEntity actorMembership =
                roleResolutionHelper.requireActiveOrgAdmin(orgId, actor.getId());

        if (request == null) {
            throw DomainException.validationError("Invitation request must not be null.");
        }
        String normalizedEmail = emailHashService.normalizeEmail(request.email());
        RoleResolutionHelper.ResolvedRole role = roleResolutionHelper.resolveSingleRole(
                orgId, request.systemRoleId(), request.orgRoleId()
        );

        List<UserEntity> matches = userRepository.findAllByNormalizedEmail(normalizedEmail);
        if (matches.isEmpty()) {
            throw new DomainException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVITEE_NOT_PROVISIONED",
                    "Only existing provisioned users may be invited."
            );
        }
        List<UserEntity> activeMatches = matches.stream()
                .filter(u -> u.getStatus() == UserStatus.ACTIVE)
                .toList();
        if (activeMatches.isEmpty()) {
            throw new DomainException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVITEE_DISABLED",
                    "Disabled users cannot be invited."
            );
        }
        if (activeMatches.size() > 1) {
            throw DomainException.conflict(
                    "INVITEE_EMAIL_AMBIGUOUS",
                    "Multiple active provisioned users match this email."
            );
        }
        UserEntity invitee = activeMatches.getFirst();

        String emailHash = emailHashService.hashEmail(normalizedEmail);
        Instant now = Instant.now();

        List<OrganizationInvitationEntity> existingPending =
                invitationRepository.findByOrgIdAndEmailHashAndStatusOrderByCreatedAtDesc(
                        orgId, emailHash, InvitationStatus.PENDING
                );
        for (OrganizationInvitationEntity pending : existingPending) {
            if (pending.getExpiresAt().isAfter(now)) {
                throw DomainException.conflict("INVITATION_ALREADY_PENDING",
                        "An active pending invitation already exists for this user.");
            }
            pending.markExpired();
            invitationRepository.saveAndFlush(pending);
        }

        Optional<OrganizationMembershipEntity> existingMembership =
                membershipRepository.findByOrgIdAndUserId(orgId, invitee.getId());
        OrganizationMembershipEntity targetMembership;
        if (existingMembership.isPresent()) {
            targetMembership = existingMembership.get();
            if (targetMembership.getStatus() == MembershipStatus.ACTIVE) {
                throw DomainException.conflict("MEMBERSHIP_ALREADY_ACTIVE",
                        "User is already an active member of this organization.");
            }
            targetMembership.reInvite(role.systemRoleId(), role.orgRoleId());
            targetMembership = membershipRepository.saveAndFlush(targetMembership);
        } else {
            targetMembership = OrganizationMembershipEntity.createInvitedSystemOrOrgMembership(
                    orgId, invitee.getId(), role.systemRoleId(), role.orgRoleId()
            );
            targetMembership = membershipRepository.saveAndFlush(targetMembership);
        }

        Instant expiresAt = now.plus(INVITATION_EXPIRY_DAYS, ChronoUnit.DAYS);
        OrganizationInvitationEntity invitation = OrganizationInvitationEntity.createPending(
                orgId,
                emailHash,
                role.systemRoleId(),
                role.orgRoleId(),
                actorMembership.getId(),
                actor.getId(),
                expiresAt
        );
        try {
            invitation = invitationRepository.saveAndFlush(invitation);
        } catch (DataIntegrityViolationException ex) {
            if (isPendingInvitationUniqueViolation(ex)) {
                throw DomainException.conflict("INVITATION_ALREADY_PENDING",
                        "An active pending invitation already exists for this user.");
            }
            throw ex;
        }

        String actorSnapshot = actor.getExternalIssuer() + "|" + actor.getExternalSubjectId();
        UUID roleIdForAudit = role.systemRoleId() != null ? role.systemRoleId() : role.orgRoleId();
        String roleScope = role.systemRoleId() != null ? "SYSTEM" : "ORGANIZATION";
        auditLogService.recordHumanAction(
                orgId,
                null,
                actorMembership.getId(),
                actor.getId(),
                actorSnapshot,
                "INVITATION_CREATED",
                "ORGANIZATION_INVITATION",
                invitation.getId(),
                correlationId,
                Map.of(
                        "membership_id", targetMembership.getId().toString(),
                        "role_id", roleIdForAudit.toString(),
                        "role_scope", roleScope
                )
        );

        return new InvitationResponse(
                invitation.getId(),
                org.getId(),
                org.getName(),
                org.getSlug(),
                role.systemRoleId(),
                role.systemRoleName(),
                role.orgRoleId(),
                role.orgRoleName(),
                invitation.getStatus(),
                invitation.getExpiresAt(),
                invitation.getCreatedAt()
        );
    }

    @Transactional(readOnly = true)
    public List<InvitationResponse> listMyInvitations(Jwt jwt) {
        UserEntity actor = userLookupService.resolveActiveUser(jwt);
        String emailHash = emailHashService.hashEmail(actor.getEmail());
        Instant now = Instant.now();

        List<OrganizationInvitationEntity> invitations = invitationRepository
                .findByEmailHashAndStatusAndExpiresAtAfterOrderByCreatedAtDescIdDesc(
                        emailHash, InvitationStatus.PENDING, now
                );

        return invitations.stream()
                .map(inv -> {
                    OrganizationEntity org = organizationRepository.findById(inv.getOrgId())
                            .orElseThrow(() -> new IllegalStateException("Organization missing for invitation."));
                    String sysRoleName = inv.getSystemRoleId() == null ? null :
                            systemRoleRepository.findById(inv.getSystemRoleId())
                                    .map(SystemRoleEntity::getName).orElse(null);
                    String orgRoleName = inv.getOrgRoleId() == null ? null :
                            organizationRoleRepository.findByIdAndOrgId(inv.getOrgRoleId(), inv.getOrgId())
                                    .map(OrganizationRoleEntity::getName).orElse(null);
                    return new InvitationResponse(
                            inv.getId(),
                            org.getId(),
                            org.getName(),
                            org.getSlug(),
                            inv.getSystemRoleId(),
                            sysRoleName,
                            inv.getOrgRoleId(),
                            orgRoleName,
                            inv.getStatus(),
                            inv.getExpiresAt(),
                            inv.getCreatedAt()
                    );
                })
                .toList();
    }

    @Transactional
    public MembershipResponse acceptInvitation(
            Jwt jwt,
            UUID orgId,
            UUID invitationId,
            UUID correlationId
    ) {
        Objects.requireNonNull(correlationId, "correlationId is required.");
        ExternalIdentity identity = jwtSubjectResolver.resolve(jwt);
        organizationRepository.findByIdForUpdate(orgId)
                .orElseThrow(() -> DomainException.notFound("Invitation was not found."));

        UserEntity actor = userLookupService.resolveActiveUser(identity);
        OrganizationInvitationEntity invitation = invitationRepository.findByIdAndOrgId(invitationId, orgId)
                .orElseThrow(() -> DomainException.notFound("Invitation was not found."));

        if (!emailHashService.matches(actor.getEmail(), invitation.getEmailHash())) {
            throw DomainException.notFound("Invitation was not found.");
        }

        if (invitation.getStatus() != InvitationStatus.PENDING) {
            throw DomainException.conflict("INVITATION_NOT_PENDING",
                    "Invitation is no longer pending.");
        }

        Instant now = Instant.now();
        if (!invitation.getExpiresAt().isAfter(now)) {
            throw DomainException.conflict("INVITATION_EXPIRED",
                    "Invitation has expired.");
        }

        OrganizationMembershipEntity membership = membershipRepository.findByOrgIdAndUserId(orgId, actor.getId())
                .orElseThrow(() -> DomainException.conflict("MEMBERSHIP_STATE_CONFLICT",
                        "Corresponding membership record was not found."));
        if (membership.getStatus() != MembershipStatus.INVITED) {
            throw DomainException.conflict("MEMBERSHIP_STATE_CONFLICT",
                    "Membership is not in INVITED state.");
        }

        membership.acceptInvitation(invitation.getSystemRoleId(), invitation.getOrgRoleId());
        membership = membershipRepository.saveAndFlush(membership);

        invitation.markAccepted();
        invitationRepository.saveAndFlush(invitation);

        String actorSnapshot = actor.getExternalIssuer() + "|" + actor.getExternalSubjectId();
        auditLogService.recordHumanAction(
                orgId,
                null,
                membership.getId(),
                actor.getId(),
                actorSnapshot,
                "INVITATION_ACCEPTED",
                "ORGANIZATION_INVITATION",
                invitation.getId(),
                correlationId,
                Map.of("membership_id", membership.getId().toString())
        );

        String sysRoleName = membership.getSystemRoleId() == null ? null :
                systemRoleRepository.findById(membership.getSystemRoleId())
                        .map(SystemRoleEntity::getName).orElse(null);
        String orgRoleName = membership.getOrgRoleId() == null ? null :
                organizationRoleRepository.findByIdAndOrgId(membership.getOrgRoleId(), orgId)
                        .map(OrganizationRoleEntity::getName).orElse(null);

        return new MembershipResponse(
                membership.getId(),
                membership.getOrgId(),
                membership.getUserId(),
                actor.getEmail(),
                actor.getDisplayName(),
                membership.getStatus(),
                membership.getSystemRoleId(),
                sysRoleName,
                membership.getOrgRoleId(),
                orgRoleName,
                membership.getCreatedAt(),
                membership.getUpdatedAt()
        );
    }

    private static boolean isPendingInvitationUniqueViolation(DataIntegrityViolationException ex) {
        Throwable current = ex;
        while (current != null) {
            if (current instanceof ConstraintViolationException cve
                    && PENDING_INVITATION_UNIQUE_INDEX.equalsIgnoreCase(cve.getConstraintName())) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
