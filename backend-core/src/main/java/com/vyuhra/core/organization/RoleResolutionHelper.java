package com.vyuhra.core.organization;

import com.vyuhra.core.common.DomainException;
import com.vyuhra.core.identity.SystemRoleEntity;
import com.vyuhra.core.identity.SystemRoleRepository;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Shared role validation and actor-admin verification for organization membership operations.
 */
@Component
class RoleResolutionHelper {

    private final SystemRoleRepository systemRoleRepository;
    private final OrganizationRoleRepository organizationRoleRepository;
    private final OrganizationMembershipRepository membershipRepository;

    RoleResolutionHelper(
            SystemRoleRepository systemRoleRepository,
            OrganizationRoleRepository organizationRoleRepository,
            OrganizationMembershipRepository membershipRepository
    ) {
        this.systemRoleRepository = systemRoleRepository;
        this.organizationRoleRepository = organizationRoleRepository;
        this.membershipRepository = membershipRepository;
    }

    UUID requireOrgAdminRoleId() {
        return systemRoleRepository.findByName(OrganizationService.ORG_ADMIN_ROLE_NAME)
                .map(SystemRoleEntity::getId)
                .orElseThrow(() -> new IllegalStateException("Canonical system role ORG_ADMIN is missing."));
    }

    OrganizationMembershipEntity requireActiveOrgAdmin(UUID orgId, UUID userId) {
        OrganizationMembershipEntity membership = membershipRepository
                .findByOrgIdAndUserIdAndStatus(orgId, userId, MembershipStatus.ACTIVE)
                .orElseThrow(() -> DomainException.notFound("Organization was not found."));

        UUID orgAdminRoleId = requireOrgAdminRoleId();
        if (!orgAdminRoleId.equals(membership.getSystemRoleId())) {
            throw DomainException.forbidden("Only active ORG_ADMIN members can perform this action.");
        }
        return membership;
    }

    ResolvedRole resolveSingleRole(UUID orgId, UUID systemRoleId, UUID orgRoleId) {
        boolean hasSystemRole = systemRoleId != null;
        boolean hasOrgRole = orgRoleId != null;
        if (hasSystemRole == hasOrgRole) {
            throw DomainException.validationError(
                    "Exactly one of system_role_id or org_role_id must be provided."
            );
        }
        if (hasSystemRole) {
            SystemRoleEntity role = systemRoleRepository.findById(systemRoleId)
                    .orElseThrow(() -> DomainException.validationError("Invalid system_role_id."));
            return new ResolvedRole(role.getId(), role.getName(), null, null);
        }
        OrganizationRoleEntity orgRole = organizationRoleRepository.findByIdAndOrgId(orgRoleId, orgId)
                .orElseThrow(() -> DomainException.validationError(
                        "Invalid org_role_id for this organization."
                ));
        return new ResolvedRole(null, null, orgRole.getId(), orgRole.getName());
    }

    record ResolvedRole(UUID systemRoleId, String systemRoleName, UUID orgRoleId, String orgRoleName) {
    }
}
