package com.vyuhra.core.organization;

import com.vyuhra.core.common.DomainException;
import com.vyuhra.core.identity.SystemRoleEntity;
import com.vyuhra.core.identity.SystemRoleRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RoleResolutionHelperTest {

    @Mock
    private SystemRoleRepository systemRoleRepository;
    @Mock
    private OrganizationRoleRepository organizationRoleRepository;
    @Mock
    private OrganizationMembershipRepository membershipRepository;

    private RoleResolutionHelper helper;

    @BeforeEach
    void setUp() {
        helper = new RoleResolutionHelper(systemRoleRepository, organizationRoleRepository, membershipRepository);
    }

    @Test
    void enforcesXorRoleSelection() {
        UUID orgId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();

        assertThatThrownBy(() -> helper.resolveSingleRole(orgId, null, null))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getHttpStatus())
                        .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));

        assertThatThrownBy(() -> helper.resolveSingleRole(orgId, roleId, roleId))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getHttpStatus())
                        .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
    }

    @Test
    void validatesSystemAndSameOrgCustomRoles() {
        UUID orgId = UUID.randomUUID();
        UUID sysRoleId = UUID.randomUUID();
        UUID orgRoleId = UUID.randomUUID();

        SystemRoleEntity sysRole = mock(SystemRoleEntity.class);
        when(sysRole.getId()).thenReturn(sysRoleId);
        when(sysRole.getName()).thenReturn("STRATEGIST");
        when(systemRoleRepository.findById(sysRoleId)).thenReturn(Optional.of(sysRole));

        RoleResolutionHelper.ResolvedRole resolvedSys = helper.resolveSingleRole(orgId, sysRoleId, null);
        assertThat(resolvedSys.systemRoleId()).isEqualTo(sysRoleId);
        assertThat(resolvedSys.orgRoleId()).isNull();

        OrganizationRoleEntity customRole = mock(OrganizationRoleEntity.class);
        when(customRole.getId()).thenReturn(orgRoleId);
        when(customRole.getName()).thenReturn("CUSTOM_LEAD");
        when(organizationRoleRepository.findByIdAndOrgId(orgRoleId, orgId)).thenReturn(Optional.of(customRole));

        RoleResolutionHelper.ResolvedRole resolvedCustom = helper.resolveSingleRole(orgId, null, orgRoleId);
        assertThat(resolvedCustom.orgRoleId()).isEqualTo(orgRoleId);
        assertThat(resolvedCustom.systemRoleId()).isNull();

        UUID foreignRoleId = UUID.randomUUID();
        when(organizationRoleRepository.findByIdAndOrgId(foreignRoleId, orgId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> helper.resolveSingleRole(orgId, null, foreignRoleId))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getHttpStatus())
                        .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
    }

    @Test
    void enforcesOrgAdminAuthorizationAndConcealsNonMembers() {
        UUID orgId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID adminRoleId = UUID.randomUUID();
        UUID viewerRoleId = UUID.randomUUID();

        when(membershipRepository.findByOrgIdAndUserIdAndStatus(orgId, userId, MembershipStatus.ACTIVE))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> helper.requireActiveOrgAdmin(orgId, userId))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND));

        OrganizationMembershipEntity viewerMembership = OrganizationMembershipEntity
                .createActiveSystemMembership(orgId, userId, viewerRoleId);
        SystemRoleEntity adminRole = mock(SystemRoleEntity.class);
        when(adminRole.getId()).thenReturn(adminRoleId);
        when(systemRoleRepository.findByName("ORG_ADMIN")).thenReturn(Optional.of(adminRole));
        when(membershipRepository.findByOrgIdAndUserIdAndStatus(orgId, userId, MembershipStatus.ACTIVE))
                .thenReturn(Optional.of(viewerMembership));

        assertThatThrownBy(() -> helper.requireActiveOrgAdmin(orgId, userId))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        OrganizationMembershipEntity adminMembership = OrganizationMembershipEntity
                .createActiveSystemMembership(orgId, actorIdOr(userId), adminRoleId);
        when(membershipRepository.findByOrgIdAndUserIdAndStatus(orgId, userId, MembershipStatus.ACTIVE))
                .thenReturn(Optional.of(adminMembership));
        assertThat(helper.requireActiveOrgAdmin(orgId, userId)).isSameAs(adminMembership);

        // Custom org role (even if named ORG_ADMIN) must never grant system ORG_ADMIN privileges
        OrganizationMembershipEntity customRoleMembership = OrganizationMembershipEntity
                .createActiveSystemMembership(orgId, userId, null);
        customRoleMembership.updateRole(null, UUID.randomUUID());
        when(membershipRepository.findByOrgIdAndUserIdAndStatus(orgId, userId, MembershipStatus.ACTIVE))
                .thenReturn(Optional.of(customRoleMembership));
        assertThatThrownBy(() -> helper.requireActiveOrgAdmin(orgId, userId))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    private static UUID actorIdOr(UUID id) {
        return id;
    }
}
