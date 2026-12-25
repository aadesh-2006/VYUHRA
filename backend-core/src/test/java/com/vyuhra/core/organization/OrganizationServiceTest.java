package com.vyuhra.core.organization;

import com.vyuhra.core.audit.AuditLogEntity;
import com.vyuhra.core.audit.AuditLogService;
import com.vyuhra.core.common.DomainException;
import com.vyuhra.core.identity.SystemRoleEntity;
import com.vyuhra.core.identity.SystemRoleRepository;
import com.vyuhra.core.identity.UserEntity;
import com.vyuhra.core.identity.UserLookupService;
import com.vyuhra.core.identity.UserStatus;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrganizationServiceTest {

    @Mock
    private UserLookupService userLookupService;
    @Mock
    private OrganizationRepository organizationRepository;
    @Mock
    private OrganizationMembershipRepository membershipRepository;
    @Mock
    private SystemRoleRepository systemRoleRepository;
    @Mock
    private AuditLogService auditLogService;

    private OrganizationService service;

    @BeforeEach
    void setUp() {
        service = new OrganizationService(
                userLookupService,
                organizationRepository,
                membershipRepository,
                systemRoleRepository,
                auditLogService
        );
    }

    @Test
    void createsOrganizationActiveOrgAdminMembershipAndAuditLog() {
        Jwt jwt = jwt();
        UUID userId = UUID.randomUUID();
        UUID roleId = UUID.fromString("00000000-0000-4000-8000-000000000001");
        UUID correlationId = UUID.randomUUID();

        UserEntity actor = activeUser(userId, "https://idp.example.com", "sub-123");
        SystemRoleEntity role = systemRole(roleId);

        when(userLookupService.resolveActiveUser(jwt)).thenReturn(actor);
        when(systemRoleRepository.findByName("ORG_ADMIN")).thenReturn(Optional.of(role));
        when(organizationRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(membershipRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(auditLogService.recordHumanAction(
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any()
        )).thenReturn(mock(AuditLogEntity.class));

        OrganizationResponse response = service.createOrganization(
                jwt, new CreateOrganizationRequest("  Luminary Brands  ", null), correlationId);

        assertThat(response.id()).isNotNull();
        assertThat(response.name()).isEqualTo("Luminary Brands");
        assertThat(response.slug()).isEqualTo("luminary-brands");
        assertThat(response.status()).isEqualTo(OrganizationStatus.ACTIVE);

        ArgumentCaptor<OrganizationMembershipEntity> membershipCaptor =
                ArgumentCaptor.forClass(OrganizationMembershipEntity.class);
        verify(membershipRepository).saveAndFlush(membershipCaptor.capture());
        OrganizationMembershipEntity savedMembership = membershipCaptor.getValue();
        assertThat(savedMembership.getOrgId()).isEqualTo(response.id());
        assertThat(savedMembership.getUserId()).isEqualTo(userId);
        assertThat(savedMembership.getSystemRoleId()).isEqualTo(roleId);
        assertThat(savedMembership.getOrgRoleId()).isNull();
        assertThat(savedMembership.getStatus()).isEqualTo(MembershipStatus.ACTIVE);

        verify(auditLogService).recordHumanAction(
                eq(response.id()),
                eq(null),
                eq(savedMembership.getId()),
                eq(userId),
                eq("https://idp.example.com|sub-123"),
                eq("ORG_CREATED"),
                eq("ORGANIZATION"),
                eq(response.id()),
                eq(correlationId),
                eq(Map.of("slug", "luminary-brands"))
        );
    }

    @Test
    void rejectsUnknownOrDisabledUserBeforeAnyWrites() {
        Jwt jwt = jwt();
        when(userLookupService.resolveActiveUser(jwt)).thenThrow(DomainException.userNotProvisioned());

        assertThatThrownBy(() -> service.createOrganization(
                jwt, new CreateOrganizationRequest("Acme", "acme"), UUID.randomUUID()))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getErrorCode()).isEqualTo("USER_NOT_PROVISIONED"));

        verifyNoInteractions(organizationRepository, membershipRepository, auditLogService);

        doThrow(DomainException.userDisabled()).when(userLookupService).resolveActiveUser(jwt);
        assertThatThrownBy(() -> service.createOrganization(
                jwt, new CreateOrganizationRequest("Acme", "acme"), UUID.randomUUID()))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getErrorCode()).isEqualTo("USER_DISABLED"));

        verifyNoInteractions(organizationRepository, membershipRepository, auditLogService);
    }

    @Test
    void translatesOnlySlugUniqueConstraintToOrgSlugConflict() {
        Jwt jwt = jwt();
        UserEntity actor = mock(UserEntity.class);
        SystemRoleEntity role = mock(SystemRoleEntity.class);

        when(userLookupService.resolveActiveUser(jwt)).thenReturn(actor);
        when(systemRoleRepository.findByName("ORG_ADMIN")).thenReturn(Optional.of(role));

        ConstraintViolationException slugCve = new ConstraintViolationException(
                "duplicate key", new SQLException("23505"), "organizations_slug_key");
        when(organizationRepository.saveAndFlush(any()))
                .thenThrow(new DataIntegrityViolationException("slug conflict", slugCve));

        assertThatThrownBy(() -> service.createOrganization(
                jwt, new CreateOrganizationRequest("Acme", "acme"), UUID.randomUUID()))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> {
                    DomainException de = (DomainException) ex;
                    assertThat(de.getHttpStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(de.getErrorCode()).isEqualTo("ORG_SLUG_CONFLICT");
                });

        verifyNoInteractions(membershipRepository, auditLogService);
    }

    @Test
    void doesNotTranslateUnrelatedIntegrityFailureToSlugConflict() {
        Jwt jwt = jwt();
        UserEntity actor = mock(UserEntity.class);
        SystemRoleEntity role = mock(SystemRoleEntity.class);

        when(userLookupService.resolveActiveUser(jwt)).thenReturn(actor);
        when(systemRoleRepository.findByName("ORG_ADMIN")).thenReturn(Optional.of(role));

        ConstraintViolationException otherCve = new ConstraintViolationException(
                "other constraint", new SQLException("23503"), "some_other_constraint");
        when(organizationRepository.saveAndFlush(any()))
                .thenThrow(new DataIntegrityViolationException("unrelated", otherCve));

        assertThatThrownBy(() -> service.createOrganization(
                jwt, new CreateOrganizationRequest("Acme", "acme"), UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void retrievesOrganizationForActiveMemberIncludingSuspendedAndOffboarding() {
        Jwt jwt = jwt();
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        UserEntity actor = activeUser(userId);

        when(userLookupService.resolveActiveUser(jwt)).thenReturn(actor);
        when(membershipRepository.findByOrgIdAndUserIdAndStatus(orgId, userId, MembershipStatus.ACTIVE))
                .thenReturn(Optional.of(OrganizationMembershipEntity.createActiveSystemMembership(
                        orgId, userId, UUID.randomUUID())));

        for (OrganizationStatus status : new OrganizationStatus[]{
                OrganizationStatus.ACTIVE, OrganizationStatus.SUSPENDED, OrganizationStatus.OFFBOARDING
        }) {
            OrganizationEntity org = OrganizationEntity.createActive("Acme", "acme");
            ReflectionTestUtils.setField(org, "id", orgId);
            ReflectionTestUtils.setField(org, "status", status);
            when(organizationRepository.findById(orgId)).thenReturn(Optional.of(org));

            OrganizationResponse response = service.getOrganization(jwt, orgId);
            assertThat(response.id()).isEqualTo(orgId);
            assertThat(response.status()).isEqualTo(status);
        }
    }

    @Test
    void rejectsRetrievalWhenActiveMembershipIsMissing() {
        Jwt jwt = jwt();
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        UserEntity actor = activeUser(userId);

        when(userLookupService.resolveActiveUser(jwt)).thenReturn(actor);
        when(membershipRepository.findByOrgIdAndUserIdAndStatus(orgId, userId, MembershipStatus.ACTIVE))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getOrganization(jwt, orgId))
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> {
                    DomainException de = (DomainException) ex;
                    assertThat(de.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(de.getErrorCode()).isEqualTo("NOT_FOUND");
                });
        verifyNoInteractions(organizationRepository);
    }

    private static Jwt jwt() {
        return Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .claim("iss", "https://idp.example.com")
                .subject("sub-123")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
    }

    private static UserEntity activeUser(UUID id) {
        UserEntity user = mock(UserEntity.class);
        when(user.getId()).thenReturn(id);
        return user;
    }

    private static UserEntity activeUser(UUID id, String issuer, String sub) {
        UserEntity user = activeUser(id);
        when(user.getExternalIssuer()).thenReturn(issuer);
        when(user.getExternalSubjectId()).thenReturn(sub);
        return user;
    }

    private static SystemRoleEntity systemRole(UUID id) {
        SystemRoleEntity role = mock(SystemRoleEntity.class);
        when(role.getId()).thenReturn(id);
        return role;
    }
}
