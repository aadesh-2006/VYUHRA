package com.vyuhra.core.organization;

import com.vyuhra.core.audit.AuditLogService;
import com.vyuhra.core.common.DomainException;
import com.vyuhra.core.identity.ExternalIdentity;
import com.vyuhra.core.identity.JwtSubjectResolver;
import com.vyuhra.core.identity.SystemRoleRepository;
import com.vyuhra.core.identity.UserEntity;
import com.vyuhra.core.identity.UserLookupService;
import com.vyuhra.core.identity.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MembershipAndInvitationServiceTest {

    @Mock
    private JwtSubjectResolver jwtSubjectResolver;
    @Mock
    private UserLookupService userLookupService;
    @Mock
    private UserRepository userRepository;
    @Mock
    private OrganizationRepository organizationRepository;
    @Mock
    private OrganizationMembershipRepository membershipRepository;
    @Mock
    private OrganizationInvitationRepository invitationRepository;
    @Mock
    private SystemRoleRepository systemRoleRepository;
    @Mock
    private OrganizationRoleRepository organizationRoleRepository;
    @Mock
    private RoleResolutionHelper roleResolutionHelper;
    @Mock
    private AuditLogService auditLogService;

    private MembershipService membershipService;
    private InvitationService invitationService;
    private EmailHashService emailHashService;

    @BeforeEach
    void setUp() {
        emailHashService = new EmailHashService("unit-test-hmac-secret");
        membershipService = new MembershipService(
                jwtSubjectResolver, userLookupService, userRepository, organizationRepository,
                membershipRepository, invitationRepository, systemRoleRepository,
                organizationRoleRepository, roleResolutionHelper, emailHashService, auditLogService
        );
        invitationService = new InvitationService(
                jwtSubjectResolver, userLookupService, userRepository, organizationRepository,
                membershipRepository, invitationRepository, systemRoleRepository,
                organizationRoleRepository, roleResolutionHelper, emailHashService, auditLogService
        );
    }

    @Test
    void rejectsArbitraryStatusAndMutatingRevokedMembership() {
        Jwt jwt = jwt();
        UUID orgId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        ExternalIdentity identity = new ExternalIdentity("https://idp.example.com", "sub-1");
        UserEntity actor = mock(UserEntity.class);
        when(actor.getId()).thenReturn(actorId);
        when(jwtSubjectResolver.resolve(jwt)).thenReturn(identity);
        when(organizationRepository.findByIdForUpdate(orgId)).thenReturn(Optional.of(mock(OrganizationEntity.class)));
        when(userLookupService.resolveActiveUser(identity)).thenReturn(actor);
        when(roleResolutionHelper.requireActiveOrgAdmin(orgId, actorId))
                .thenReturn(OrganizationMembershipEntity.createActiveSystemMembership(orgId, actorId, UUID.randomUUID()));

        assertThatThrownBy(() -> membershipService.updateOrRevokeMembership(
                jwt, orgId, targetId,
                new UpdateMembershipRequest(null, null, MembershipStatus.ACTIVE),
                UUID.randomUUID()))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getHttpStatus())
                        .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));

        OrganizationMembershipEntity revokedTarget = OrganizationMembershipEntity
                .createActiveSystemMembership(orgId, UUID.randomUUID(), UUID.randomUUID());
        revokedTarget.revoke();
        when(membershipRepository.findByIdAndOrgId(targetId, orgId)).thenReturn(Optional.of(revokedTarget));

        assertThatThrownBy(() -> membershipService.updateOrRevokeMembership(
                jwt, orgId, targetId,
                new UpdateMembershipRequest(null, null, MembershipStatus.REVOKED),
                UUID.randomUUID()))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getErrorCode())
                        .isEqualTo("MEMBERSHIP_REVOKED"));

        verifyNoInteractions(auditLogService);
    }

    @Test
    void protectsLastOrgAdminFromRevocationAndDemotion() {
        Jwt jwt = jwt();
        UUID orgId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID adminRoleId = UUID.randomUUID();
        UUID viewerRoleId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        ExternalIdentity identity = new ExternalIdentity("https://idp.example.com", "sub-1");

        UserEntity actor = mock(UserEntity.class);
        when(actor.getId()).thenReturn(actorId);
        when(actor.getExternalIssuer()).thenReturn("https://idp.example.com");
        when(actor.getExternalSubjectId()).thenReturn("sub-1");
        when(jwtSubjectResolver.resolve(jwt)).thenReturn(identity);
        when(organizationRepository.findByIdForUpdate(orgId)).thenReturn(Optional.of(mock(OrganizationEntity.class)));
        when(userLookupService.resolveActiveUser(identity)).thenReturn(actor);

        OrganizationMembershipEntity adminMembership = OrganizationMembershipEntity
                .createActiveSystemMembership(orgId, actorId, adminRoleId);
        when(roleResolutionHelper.requireActiveOrgAdmin(orgId, actorId)).thenReturn(adminMembership);
        when(roleResolutionHelper.requireOrgAdminRoleId()).thenReturn(adminRoleId);
        when(membershipRepository.findByIdAndOrgId(targetId, orgId)).thenReturn(Optional.of(adminMembership));
        when(membershipRepository.countByOrgIdAndSystemRoleIdAndStatus(orgId, adminRoleId, MembershipStatus.ACTIVE))
                .thenReturn(1L);

        assertThatThrownBy(() -> membershipService.updateOrRevokeMembership(
                jwt, orgId, targetId,
                new UpdateMembershipRequest(null, null, MembershipStatus.REVOKED),
                UUID.randomUUID()))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getErrorCode())
                        .isEqualTo("LAST_ORG_ADMIN_PROTECTED"));

        when(roleResolutionHelper.resolveSingleRole(orgId, viewerRoleId, null))
                .thenReturn(new RoleResolutionHelper.ResolvedRole(viewerRoleId, "VIEWER", null, null));

        assertThatThrownBy(() -> membershipService.updateOrRevokeMembership(
                jwt, orgId, targetId,
                new UpdateMembershipRequest(viewerRoleId, null, null),
                UUID.randomUUID()))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getErrorCode())
                        .isEqualTo("LAST_ORG_ADMIN_PROTECTED"));

        verifyNoInteractions(auditLogService);
    }

    @Test
    void rejectsExpiredOrAlreadyAcceptedInvitationOnAccept() {
        Jwt jwt = jwt();
        UUID orgId = UUID.randomUUID();
        UUID invitationId = UUID.randomUUID();
        ExternalIdentity identity = new ExternalIdentity("https://idp.example.com", "sub-1");
        UserEntity actor = mock(UserEntity.class);
        when(actor.getEmail()).thenReturn("invitee@example.com");

        when(jwtSubjectResolver.resolve(jwt)).thenReturn(identity);
        when(organizationRepository.findByIdForUpdate(orgId)).thenReturn(Optional.of(mock(OrganizationEntity.class)));
        when(userLookupService.resolveActiveUser(identity)).thenReturn(actor);

        OrganizationInvitationEntity acceptedInv = OrganizationInvitationEntity.createPending(
                orgId, emailHashService.hashEmail("invitee@example.com"),
                UUID.randomUUID(), null, UUID.randomUUID(), UUID.randomUUID(),
                Instant.now().plusSeconds(3600)
        );
        acceptedInv.markAccepted();
        when(invitationRepository.findByIdAndOrgId(invitationId, orgId)).thenReturn(Optional.of(acceptedInv));

        assertThatThrownBy(() -> invitationService.acceptInvitation(jwt, orgId, invitationId, UUID.randomUUID()))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getErrorCode())
                        .isEqualTo("INVITATION_NOT_PENDING"));

        OrganizationInvitationEntity expiredInv = OrganizationInvitationEntity.createPending(
                orgId, emailHashService.hashEmail("invitee@example.com"),
                UUID.randomUUID(), null, UUID.randomUUID(), UUID.randomUUID(),
                Instant.now().minusSeconds(60)
        );
        when(invitationRepository.findByIdAndOrgId(invitationId, orgId)).thenReturn(Optional.of(expiredInv));

        assertThatThrownBy(() -> invitationService.acceptInvitation(jwt, orgId, invitationId, UUID.randomUUID()))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getErrorCode())
                        .isEqualTo("INVITATION_EXPIRED"));

        verifyNoInteractions(auditLogService);
    }

    private static Jwt jwt() {
        return Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .claim("iss", "https://idp.example.com")
                .subject("sub-1")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
    }
}
