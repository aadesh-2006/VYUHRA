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
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Transactional organization membership listing, role management, and revocation service.
 */
@Service
public class MembershipService {

    static final int DEFAULT_PAGE_SIZE = 50;
    static final int MAX_PAGE_SIZE = 100;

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

    public MembershipService(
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

    @Transactional(readOnly = true)
    public MembershipPageResponse listMemberships(Jwt jwt, UUID orgId, int page, int size) {
        if (page < 1) {
            throw DomainException.validationError("page must be >= 1.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw DomainException.validationError("size must be between 1 and " + MAX_PAGE_SIZE + ".");
        }

        UserEntity actor = userLookupService.resolveActiveUser(jwt);
        roleResolutionHelper.requireActiveOrgAdmin(orgId, actor.getId());

        Page<OrganizationMembershipEntity> membershipPage =
                membershipRepository.findByOrgIdOrderByCreatedAtAscIdAsc(orgId, PageRequest.of(page - 1, size));

        List<OrganizationMembershipEntity> entities = membershipPage.getContent();
        Set<UUID> userIds = entities.stream().map(OrganizationMembershipEntity::getUserId).collect(Collectors.toSet());
        Map<UUID, UserEntity> usersById = userRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(UserEntity::getId, Function.identity()));

        Set<UUID> sysRoleIds = entities.stream()
                .map(OrganizationMembershipEntity::getSystemRoleId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, String> sysRoleNames = systemRoleRepository.findAllById(sysRoleIds).stream()
                .collect(Collectors.toMap(SystemRoleEntity::getId, SystemRoleEntity::getName));

        Set<UUID> orgRoleIds = entities.stream()
                .map(OrganizationMembershipEntity::getOrgRoleId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, String> orgRoleNames = organizationRoleRepository.findAllById(orgRoleIds).stream()
                .collect(Collectors.toMap(OrganizationRoleEntity::getId, OrganizationRoleEntity::getName));

        List<MembershipResponse> items = entities.stream()
                .map(m -> {
                    UserEntity user = usersById.get(m.getUserId());
                    return new MembershipResponse(
                            m.getId(),
                            m.getOrgId(),
                            m.getUserId(),
                            user != null ? user.getEmail() : null,
                            user != null ? user.getDisplayName() : null,
                            m.getStatus(),
                            m.getSystemRoleId(),
                            m.getSystemRoleId() != null ? sysRoleNames.get(m.getSystemRoleId()) : null,
                            m.getOrgRoleId(),
                            m.getOrgRoleId() != null ? orgRoleNames.get(m.getOrgRoleId()) : null,
                            m.getCreatedAt(),
                            m.getUpdatedAt()
                    );
                })
                .toList();

        return new MembershipPageResponse(
                items,
                page,
                size,
                membershipPage.getTotalElements(),
                membershipPage.getTotalPages()
        );
    }

    @Transactional
    public MembershipResponse updateOrRevokeMembership(
            Jwt jwt,
            UUID orgId,
            UUID membershipId,
            UpdateMembershipRequest request,
            UUID correlationId
    ) {
        Objects.requireNonNull(correlationId, "correlationId is required.");
        ExternalIdentity identity = jwtSubjectResolver.resolve(jwt);
        organizationRepository.findByIdForUpdate(orgId)
                .orElseThrow(() -> DomainException.notFound("Organization was not found."));

        UserEntity actor = userLookupService.resolveActiveUser(identity);
        OrganizationMembershipEntity actorMembership =
                roleResolutionHelper.requireActiveOrgAdmin(orgId, actor.getId());

        if (request == null) {
            throw DomainException.validationError("Membership update request must not be null.");
        }
        boolean revoking = request.status() != null;
        boolean changingRole = request.systemRoleId() != null || request.orgRoleId() != null;
        if (!revoking && !changingRole) {
            throw DomainException.validationError(
                    "Request must specify a role change or status=REVOKED."
            );
        }
        if (revoking && request.status() != MembershipStatus.REVOKED) {
            throw DomainException.validationError(
                    "Only status=REVOKED is permitted; revoked memberships must be re-invited."
            );
        }
        if (revoking && changingRole) {
            throw DomainException.validationError(
                    "Cannot combine revocation and role change in a single request."
            );
        }

        OrganizationMembershipEntity target = membershipRepository.findByIdAndOrgId(membershipId, orgId)
                .orElseThrow(() -> DomainException.notFound("Membership was not found."));

        if (target.getStatus() == MembershipStatus.REVOKED) {
            throw DomainException.conflict("MEMBERSHIP_REVOKED",
                    "Revoked memberships cannot be modified; re-invite the user instead.");
        }

        UUID orgAdminRoleId = roleResolutionHelper.requireOrgAdminRoleId();
        String actorSnapshot = actor.getExternalIssuer() + "|" + actor.getExternalSubjectId();

        if (revoking) {
            MembershipStatus previousStatus = target.getStatus();
            if (previousStatus == MembershipStatus.ACTIVE && orgAdminRoleId.equals(target.getSystemRoleId())) {
                long adminCount = membershipRepository.countByOrgIdAndSystemRoleIdAndStatus(
                        orgId, orgAdminRoleId, MembershipStatus.ACTIVE
                );
                if (adminCount <= 1) {
                    throw DomainException.conflict("LAST_ORG_ADMIN_PROTECTED",
                            "Cannot revoke the last active ORG_ADMIN in the organization.");
                }
            }

            if (previousStatus == MembershipStatus.INVITED) {
                UserEntity targetUser = userRepository.findById(target.getUserId())
                        .orElseThrow(() -> new IllegalStateException("User missing for membership."));
                String emailHash = emailHashService.hashEmail(targetUser.getEmail());
                List<OrganizationInvitationEntity> pendingInvitations = invitationRepository
                        .findByOrgIdAndEmailHashAndStatusOrderByCreatedAtDesc(
                                orgId, emailHash, InvitationStatus.PENDING
                        );
                for (OrganizationInvitationEntity pending : pendingInvitations) {
                    pending.markRevoked();
                    invitationRepository.saveAndFlush(pending);
                }
            }

            target.revoke();
            target = membershipRepository.saveAndFlush(target);

            auditLogService.recordHumanAction(
                    orgId,
                    null,
                    actorMembership.getId(),
                    actor.getId(),
                    actorSnapshot,
                    "MEMBERSHIP_REVOKED",
                    "ORGANIZATION_MEMBERSHIP",
                    target.getId(),
                    correlationId,
                    Map.of("previous_status", previousStatus.name())
            );
        } else {
            if (target.getStatus() != MembershipStatus.ACTIVE) {
                throw DomainException.conflict("MEMBERSHIP_NOT_ACTIVE",
                        "Only ACTIVE memberships can change roles.");
            }
            RoleResolutionHelper.ResolvedRole newRole = roleResolutionHelper.resolveSingleRole(
                    orgId, request.systemRoleId(), request.orgRoleId()
            );

            boolean wasOrgAdmin = orgAdminRoleId.equals(target.getSystemRoleId());
            boolean willBeOrgAdmin = orgAdminRoleId.equals(newRole.systemRoleId());
            if (wasOrgAdmin && !willBeOrgAdmin) {
                long adminCount = membershipRepository.countByOrgIdAndSystemRoleIdAndStatus(
                        orgId, orgAdminRoleId, MembershipStatus.ACTIVE
                );
                if (adminCount <= 1) {
                    throw DomainException.conflict("LAST_ORG_ADMIN_PROTECTED",
                            "Cannot demote the last active ORG_ADMIN in the organization.");
                }
            }

            target.updateRole(newRole.systemRoleId(), newRole.orgRoleId());
            target = membershipRepository.saveAndFlush(target);

            UUID roleIdForAudit = newRole.systemRoleId() != null ? newRole.systemRoleId() : newRole.orgRoleId();
            String roleScope = newRole.systemRoleId() != null ? "SYSTEM" : "ORGANIZATION";
            auditLogService.recordHumanAction(
                    orgId,
                    null,
                    actorMembership.getId(),
                    actor.getId(),
                    actorSnapshot,
                    "MEMBERSHIP_ROLE_UPDATED",
                    "ORGANIZATION_MEMBERSHIP",
                    target.getId(),
                    correlationId,
                    Map.of("role_id", roleIdForAudit.toString(), "role_scope", roleScope)
            );
        }

        UserEntity targetUser = userRepository.findById(target.getUserId()).orElse(null);
        String sysRoleName = target.getSystemRoleId() == null ? null :
                systemRoleRepository.findById(target.getSystemRoleId())
                        .map(SystemRoleEntity::getName).orElse(null);
        String orgRoleName = target.getOrgRoleId() == null ? null :
                organizationRoleRepository.findByIdAndOrgId(target.getOrgRoleId(), orgId)
                        .map(OrganizationRoleEntity::getName).orElse(null);

        return new MembershipResponse(
                target.getId(),
                target.getOrgId(),
                target.getUserId(),
                targetUser != null ? targetUser.getEmail() : null,
                targetUser != null ? targetUser.getDisplayName() : null,
                target.getStatus(),
                target.getSystemRoleId(),
                sysRoleName,
                target.getOrgRoleId(),
                orgRoleName,
                target.getCreatedAt(),
                target.getUpdatedAt()
        );
    }
}
