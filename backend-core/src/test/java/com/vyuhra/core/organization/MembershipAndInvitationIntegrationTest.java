package com.vyuhra.core.organization;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class MembershipAndInvitationIntegrationTest {

    private static final String ISSUER = "https://idp.example.com";
    private static final UUID ORG_ADMIN_ROLE_ID =
            UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID VIEWER_ROLE_ID =
            UUID.fromString("00000000-0000-4000-8000-000000000006");

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:0.8.0-pg16").asCompatibleSubstituteFor("postgres")
    )
            .withDatabaseName("vyuhra")
            .withUsername("vyuhra_admin")
            .withPassword("vyuhra_admin_local_dev")
            .withCopyFileToContainer(
                    MountableFile.forHostPath("../infra/postgres/init/01_init_roles_and_schemas.sql"),
                    "/docker-entrypoint-initdb.d/01_init_roles_and_schemas.sql"
            );

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "core_app");
        registry.add("spring.datasource.password", () -> "core_app_local_dev");
        registry.add("spring.flyway.user", () -> "migrator_role");
        registry.add("spring.flyway.password", () -> "migrator_local_dev");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EmailHashService emailHashService;

    @Test
    void invitationLifecycleDiscoveryAcceptanceAndRevokedReuse() throws Exception {
        UUID adminId = UUID.randomUUID();
        UUID inviteeId = UUID.randomUUID();
        UUID otherUserId = UUID.randomUUID();
        UUID disabledId = UUID.randomUUID();

        String adminSub = "admin-" + adminId;
        String inviteeSub = "invitee-" + inviteeId;
        String otherSub = "other-" + otherUserId;
        String inviteeEmail = "invitee-" + inviteeId + "@example.com";

        insertUser(adminId, ISSUER, adminSub, "admin-" + adminId + "@example.com", "ACTIVE");
        insertUser(inviteeId, ISSUER, inviteeSub, inviteeEmail, "ACTIVE");
        insertUser(otherIdOr(otherUserId), ISSUER, otherSub, "other-" + otherUserId + "@example.com", "ACTIVE");
        insertUser(disabledId, ISSUER, "disabled-" + disabledId, "disabled-" + disabledId + "@example.com", "DISABLED");

        UUID orgId = createOrg(adminSub, "Org Lifecycle " + adminId);

        // Reject unprovisioned & disabled invitees
        mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgId)
                        .with(oidcJwt(adminSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"missing@example.com\",\"system_role_id\":\"" + VIEWER_ROLE_ID + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("INVITEE_NOT_PROVISIONED"));

        mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgId)
                        .with(oidcJwt(adminSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"disabled-" + disabledId + "@example.com\",\"system_role_id\":\"" + VIEWER_ROLE_ID + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("INVITEE_DISABLED"));

        // Create invitation (with uppercase email to verify normalization)
        MvcResult invRes = mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgId)
                        .with(oidcJwt(adminSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + inviteeEmail.toUpperCase() + "\",\"system_role_id\":\"" + VIEWER_ROLE_ID + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.system_role_name").value("VIEWER"))
                .andExpect(jsonPath("$.email_hash").doesNotExist())
                .andReturn();

        JsonNode invJson = objectMapper.readTree(invRes.getResponse().getContentAsString());
        UUID invitationId = UUID.fromString(invJson.get("id").asText());
        Instant expiresAt = Instant.parse(invJson.get("expires_at").asText());
        assertThat(expiresAt).isAfter(Instant.now().plus(6, ChronoUnit.DAYS));

        // Duplicate pending invitation rejected
        mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgId)
                        .with(oidcJwt(adminSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + inviteeEmail + "\",\"system_role_id\":\"" + VIEWER_ROLE_ID + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("INVITATION_ALREADY_PENDING"));

        // Discovery isolation: invitee sees it, other user does not
        mockMvc.perform(get("/api/v1/me/invitations").with(oidcJwt(inviteeSub)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(invitationId.toString()))
                .andExpect(jsonPath("$[0].email_hash").doesNotExist());

        mockMvc.perform(get("/api/v1/me/invitations").with(oidcJwt(otherSub)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        // Wrong user cannot accept invitation (returns 404, no tenant leakage)
        mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations/{inv_id}/accept", orgId, invitationId)
                        .with(oidcJwt(otherSub)))
                .andExpect(status().isNotFound());

        // Correct invitee accepts invitation
        MvcResult acceptRes = mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations/{inv_id}/accept", orgId, invitationId)
                        .with(oidcJwt(inviteeSub)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.system_role_name").value("VIEWER"))
                .andReturn();
        UUID inviteeMembershipId = UUID.fromString(
                objectMapper.readTree(acceptRes.getResponse().getContentAsString()).get("id").asText()
        );

        // Duplicate acceptance rejected
        mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations/{inv_id}/accept", orgId, invitationId)
                        .with(oidcJwt(inviteeSub)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("INVITATION_NOT_PENDING"));

        // Active membership cannot be re-invited
        mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgId)
                        .with(oidcJwt(adminSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + inviteeEmail + "\",\"system_role_id\":\"" + VIEWER_ROLE_ID + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("MEMBERSHIP_ALREADY_ACTIVE"));

        // Revoke membership, then re-invite -> reuses the same membership row
        mockMvc.perform(patch("/api/v1/orgs/{org_id}/memberships/{m_id}", orgId, inviteeMembershipId)
                        .with(oidcJwt(adminSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"REVOKED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));

        mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgId)
                        .with(oidcJwt(adminSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + inviteeEmail + "\",\"system_role_id\":\"" + VIEWER_ROLE_ID + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"));

        assertThat(countMembershipsInOrgForUser(orgId, inviteeId)).isEqualTo(1);
    }

    @Test
    void validatesSameOrgCustomRoleRejectsForeignOrgRoleAndHandlesExpiredAndRevokedInvitations() throws Exception {
        UUID adminId = UUID.randomUUID();
        UUID inviteeId = UUID.randomUUID();
        String adminSub = "admin-cr-" + adminId;
        String inviteeSub = "invitee-cr-" + inviteeId;
        String inviteeEmail = "invitee-cr-" + inviteeId + "@example.com";

        insertUser(adminId, ISSUER, adminSub, "admin-cr-" + adminId + "@example.com", "ACTIVE");
        insertUser(inviteeId, ISSUER, inviteeSub, inviteeEmail, "ACTIVE");

        UUID orgA = createOrg(adminSub, "Org A " + adminId);
        UUID orgB = createOrg(adminSub, "Org B " + adminId);
        UUID roleA = insertOrgRole(orgA, "CUSTOM_A");
        UUID roleB = insertOrgRole(orgB, "CUSTOM_B");

        // Cross-org custom role rejected
        mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgA)
                        .with(oidcJwt(adminSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + inviteeEmail + "\",\"org_role_id\":\"" + roleB + "\"}"))
                .andExpect(status().isUnprocessableEntity());

        // Same-org custom role succeeds
        MvcResult customInvRes = mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgA)
                        .with(oidcJwt(adminSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + inviteeEmail + "\",\"org_role_id\":\"" + roleA + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.org_role_name").value("CUSTOM_A"))
                .andReturn();
        UUID customInvId = UUID.fromString(
                objectMapper.readTree(customInvRes.getResponse().getContentAsString()).get("id").asText()
        );

        // Expire invitation directly in DB -> discovery hides it & accept rejects 409 INVITATION_EXPIRED
        setInvitationExpiresAt(customInvId, Instant.now().minusSeconds(60));
        mockMvc.perform(get("/api/v1/me/invitations").with(oidcJwt(inviteeSub)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations/{inv_id}/accept", orgA, customInvId)
                        .with(oidcJwt(inviteeSub)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("INVITATION_EXPIRED"));

        // Re-invite (auto-expires old PENDING row), then revoke INVITED membership -> pending invitation becomes REVOKED
        MvcResult reinviteRes = mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgA)
                        .with(oidcJwt(adminSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + inviteeEmail + "\",\"org_role_id\":\"" + roleA + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID activeInvId = UUID.fromString(
                objectMapper.readTree(reinviteRes.getResponse().getContentAsString()).get("id").asText()
        );
        assertThat(getInvitationStatus(customInvId)).isEqualTo("EXPIRED");
        assertThat(getInvitationStatus(activeInvId)).isEqualTo("PENDING");
        UUID invitedMembershipId = findMembershipId(orgA, inviteeId);

        mockMvc.perform(patch("/api/v1/orgs/{org_id}/memberships/{m_id}", orgA, invitedMembershipId)
                        .with(oidcJwt(adminSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"REVOKED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));

        assertThat(getInvitationStatus(activeInvId)).isEqualTo("REVOKED");
    }

    @Test
    void enforcesLastOrgAdminProtectionAndConcurrentAdminAndDuplicateInvitationSerialization() throws Exception {
        UUID admin1Id = UUID.randomUUID();
        UUID admin2Id = UUID.randomUUID();
        UUID inviteeId = UUID.randomUUID();
        String admin1Sub = "admin1-" + admin1Id;
        String admin2Sub = "admin2-" + admin2Id;
        String inviteeSub = "inv-" + inviteeId;
        String inviteeEmail = "inv-" + inviteeId + "@example.com";

        insertUser(admin1Id, ISSUER, admin1Sub, "admin1-" + admin1Id + "@example.com", "ACTIVE");
        insertUser(admin2Id, ISSUER, admin2Sub, "admin2-" + admin2Id + "@example.com", "ACTIVE");
        insertUser(inviteeId, ISSUER, inviteeSub, inviteeEmail, "ACTIVE");

        UUID orgId = createOrg(admin1Sub, "Org Concurrency " + admin1Id);
        UUID admin1MembershipId = findMembershipId(orgId, admin1Id);

        // Single ORG_ADMIN cannot be revoked or demoted
        mockMvc.perform(patch("/api/v1/orgs/{org_id}/memberships/{m_id}", orgId, admin1MembershipId)
                        .with(oidcJwt(admin1Sub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"REVOKED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("LAST_ORG_ADMIN_PROTECTED"));

        mockMvc.perform(patch("/api/v1/orgs/{org_id}/memberships/{m_id}", orgId, admin1MembershipId)
                        .with(oidcJwt(admin1Sub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"system_role_id\":\"" + VIEWER_ROLE_ID + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("LAST_ORG_ADMIN_PROTECTED"));

        // Invite and accept admin2 as ORG_ADMIN
        MvcResult invAdmin2 = mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgId)
                        .with(oidcJwt(admin1Sub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"admin2-" + admin2Id + "@example.com\",\"system_role_id\":\"" + ORG_ADMIN_ROLE_ID + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID admin2InvId = UUID.fromString(
                objectMapper.readTree(invAdmin2.getResponse().getContentAsString()).get("id").asText()
        );
        mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations/{inv_id}/accept", orgId, admin2InvId)
                        .with(oidcJwt(admin2Sub)))
                .andExpect(status().isOk());
        UUID admin2MembershipId = findMembershipId(orgId, admin2Id);

        // Concurrent admin mutations: admin1 revokes admin2 while admin2 demotes admin1 -> 1 succeeds (200), 1 conflicts (409)
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            Callable<Integer> revokeAdmin1 = () -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(patch("/api/v1/orgs/{org_id}/memberships/{m_id}", orgId, admin1MembershipId)
                                .with(oidcJwt(admin1Sub))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"status\":\"REVOKED\"}"))
                        .andReturn().getResponse().getStatus();
            };
            Callable<Integer> demoteAdmin2 = () -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(patch("/api/v1/orgs/{org_id}/memberships/{m_id}", orgId, admin2MembershipId)
                                .with(oidcJwt(admin2Sub))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"system_role_id\":\"" + VIEWER_ROLE_ID + "\"}"))
                        .andReturn().getResponse().getStatus();
            };

            Future<Integer> f1 = pool.submit(revokeAdmin1);
            Future<Integer> f2 = pool.submit(demoteAdmin2);
            ready.await();
            start.countDown();

            List<Integer> statuses = List.of(f1.get(), f2.get());
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
            assertThat(countActiveOrgAdmins(orgId)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        // Concurrent duplicate invitations: ensure the remaining active admin invites invitee twice concurrently
        String remainingAdminSub = isMembershipActiveOrgAdmin(admin1MembershipId) ? admin1Sub : admin2Sub;
        ExecutorService invPool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            Callable<Integer> inv1 = () -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgId)
                                .with(oidcJwt(remainingAdminSub))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"email\":\"" + inviteeEmail + "\",\"system_role_id\":\"" + VIEWER_ROLE_ID + "\"}"))
                        .andReturn().getResponse().getStatus();
            };
            Callable<Integer> inv2 = () -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgId)
                                .with(oidcJwt(remainingAdminSub))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"email\":\"" + inviteeEmail + "\",\"system_role_id\":\"" + VIEWER_ROLE_ID + "\"}"))
                        .andReturn().getResponse().getStatus();
            };
            Future<Integer> r1 = invPool.submit(inv1);
            Future<Integer> r2 = invPool.submit(inv2);
            ready.await();
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            statuses.add(r1.get());
            statuses.add(r2.get());
            assertThat(statuses).containsExactlyInAnyOrder(201, 409);
            String inviteeEmailHash = emailHashService.hashEmail(inviteeEmail);
            assertThat(countPendingInvitations(orgId, inviteeEmailHash)).isEqualTo(1);
            assertThat(countInvitations(orgId, inviteeEmailHash)).isEqualTo(1);
            assertThat(countMembershipsInOrgForUser(orgId, inviteeId)).isEqualTo(1);
            assertThat(getMembershipStatus(orgId, inviteeId)).isEqualTo("INVITED");
        } finally {
            invPool.shutdownNow();
        }
    }

    @Test
    void auditFailureRollsBackInvitationAndMembershipMutations() throws Exception {
        UUID adminId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        String adminSub = "admin-rb-" + adminId;
        String memberSub = "member-rb-" + memberId;
        String memberEmail = "member-rb-" + memberId + "@example.com";

        insertUser(adminId, ISSUER, adminSub, "admin-rb-" + adminId + "@example.com", "ACTIVE");
        insertUser(memberId, ISSUER, memberSub, memberEmail, "ACTIVE");
        UUID orgId = createOrg(adminSub, "Org Rollback " + adminId);

        // 1. Audit failure rolls back invitation creation
        withFailingAuditTrigger(() -> {
            mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgId)
                            .with(oidcJwt(adminSub))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"" + memberEmail + "\",\"system_role_id\":\"" + VIEWER_ROLE_ID + "\"}"))
                    .andExpect(status().isInternalServerError());
            assertThat(countMembershipsInOrgForUser(orgId, memberId)).isZero();
        });

        // Create valid invitation for subsequent rollback checks
        MvcResult invRes = mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgId)
                        .with(oidcJwt(adminSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + memberEmail + "\",\"system_role_id\":\"" + VIEWER_ROLE_ID + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID invId = UUID.fromString(
                objectMapper.readTree(invRes.getResponse().getContentAsString()).get("id").asText()
        );

        // 2. Audit failure rolls back invitation acceptance
        withFailingAuditTrigger(() -> {
            mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations/{inv_id}/accept", orgId, invId)
                            .with(oidcJwt(memberSub)))
                    .andExpect(status().isInternalServerError());
            assertThat(getInvitationStatus(invId)).isEqualTo("PENDING");
            assertThat(getMembershipStatus(orgId, memberId)).isEqualTo("INVITED");
        });

        // Accept normally
        mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations/{inv_id}/accept", orgId, invId)
                        .with(oidcJwt(memberSub)))
                .andExpect(status().isOk());
        UUID membershipId = findMembershipId(orgId, memberId);

        // 3. Audit failure rolls back role update
        withFailingAuditTrigger(() -> {
            mockMvc.perform(patch("/api/v1/orgs/{org_id}/memberships/{m_id}", orgId, membershipId)
                            .with(oidcJwt(adminSub))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"system_role_id\":\"" + ORG_ADMIN_ROLE_ID + "\"}"))
                    .andExpect(status().isInternalServerError());
            assertThat(getMembershipSystemRoleId(membershipId)).isEqualTo(VIEWER_ROLE_ID);
        });

        // 4. Audit failure rolls back revocation
        withFailingAuditTrigger(() -> {
            mockMvc.perform(patch("/api/v1/orgs/{org_id}/memberships/{m_id}", orgId, membershipId)
                            .with(oidcJwt(adminSub))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"status\":\"REVOKED\"}"))
                    .andExpect(status().isInternalServerError());
            assertThat(getMembershipStatus(orgId, memberId)).isEqualTo("ACTIVE");
        });
    }

    @Test
    void enforcesListingPaginationAndAuthorizationWithoutTenantLeakage() throws Exception {
        UUID adminId = UUID.randomUUID();
        UUID viewerId = UUID.randomUUID();
        UUID outsiderId = UUID.randomUUID();
        String adminSub = "admin-auth-" + adminId;
        String viewerSub = "viewer-auth-" + viewerId;
        String outsiderSub = "outsider-auth-" + outsiderId;

        insertUser(adminId, ISSUER, adminSub, "admin-auth-" + adminId + "@example.com", "ACTIVE");
        insertUser(viewerId, ISSUER, viewerSub, "viewer-auth-" + viewerId + "@example.com", "ACTIVE");
        insertUser(outsiderId, ISSUER, outsiderSub, "outsider-auth-" + outsiderId + "@example.com", "ACTIVE");

        UUID orgId = createOrg(adminSub, "Org Auth " + adminId);
        UUID adminMembershipId = findMembershipId(orgId, adminId);

        // Invite and accept viewer
        MvcResult invRes = mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgId)
                        .with(oidcJwt(adminSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"viewer-auth-" + viewerId + "@example.com\",\"system_role_id\":\"" + VIEWER_ROLE_ID + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID invId = UUID.fromString(
                objectMapper.readTree(invRes.getResponse().getContentAsString()).get("id").asText()
        );
        mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations/{inv_id}/accept", orgId, invId)
                        .with(oidcJwt(viewerSub)))
                .andExpect(status().isOk());

        // Admin lists memberships with deterministic ordering & bounded pagination
        mockMvc.perform(get("/api/v1/orgs/{org_id}/memberships?page=1&size=1", orgId)
                        .with(oidcJwt(adminSub)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.total_elements").value(2))
                .andExpect(jsonPath("$.total_pages").value(2))
                .andExpect(jsonPath("$.items[0].external_issuer").doesNotExist())
                .andExpect(jsonPath("$.items[0].external_subject_id").doesNotExist());

        mockMvc.perform(get("/api/v1/orgs/{org_id}/memberships?page=1&size=101", orgId)
                        .with(oidcJwt(adminSub)))
                .andExpect(status().isUnprocessableEntity());

        // Non-admin active member gets 403 FORBIDDEN on list and mutate
        mockMvc.perform(get("/api/v1/orgs/{org_id}/memberships", orgId).with(oidcJwt(viewerSub)))
                .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/v1/orgs/{org_id}/memberships/{m_id}", orgId, adminMembershipId)
                        .with(oidcJwt(viewerSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"REVOKED\"}"))
                .andExpect(status().isForbidden());

        // Non-member gets 404 NOT_FOUND (no existence leakage)
        mockMvc.perform(get("/api/v1/orgs/{org_id}/memberships", orgId).with(oidcJwt(outsiderSub)))
                .andExpect(status().isNotFound());
        mockMvc.perform(patch("/api/v1/orgs/{org_id}/memberships/{m_id}", orgId, adminMembershipId)
                        .with(oidcJwt(outsiderSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"REVOKED\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsAmbiguousDuplicateNormalizedEmailAccounts() throws Exception {
        UUID adminId = UUID.randomUUID();
        UUID dup1Id = UUID.randomUUID();
        UUID dup2Id = UUID.randomUUID();
        String adminSub = "admin-amb-" + adminId;
        String sharedEmail = "Shared.User-" + adminId + "@Example.com";

        insertUser(adminId, ISSUER, adminSub, "admin-amb-" + adminId + "@example.com", "ACTIVE");
        insertUser(dup1Id, "https://idp-1.example.com", "dup-1-" + dup1Id, sharedEmail, "ACTIVE");
        insertUser(dup2Id, "https://idp-2.example.com", "dup-2-" + dup2Id, sharedEmail.toLowerCase(), "ACTIVE");

        UUID orgId = createOrg(adminSub, "Org Ambiguity " + adminId);

        mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgId)
                        .with(oidcJwt(adminSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + sharedEmail.toLowerCase() + "\",\"system_role_id\":\"" + VIEWER_ROLE_ID + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("INVITEE_EMAIL_AMBIGUOUS"));

        assertThat(countMembershipsInOrgForUser(orgId, dup1Id)).isZero();
        assertThat(countMembershipsInOrgForUser(orgId, dup2Id)).isZero();
    }

    @Test
    void matchesProvisionedEmailWithStoredLeadingAndTrailingWhitespace() throws Exception {
        UUID adminId = UUID.randomUUID();
        UUID inviteeId = UUID.randomUUID();
        String adminSub = "admin-ws-" + adminId;
        String inviteeSub = "invitee-ws-" + inviteeId;
        String storedEmail = "  Whitespace-" + inviteeId + "@Example.COM  ";
        String requestEmail = "whitespace-" + inviteeId + "@example.com";

        insertUser(adminId, ISSUER, adminSub, "admin-ws-" + adminId + "@example.com", "ACTIVE");
        insertUser(inviteeId, ISSUER, inviteeSub, storedEmail, "ACTIVE");

        UUID orgId = createOrg(adminSub, "Org Whitespace " + adminId);

        MvcResult invRes = mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations", orgId)
                        .with(oidcJwt(adminSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + requestEmail + "\",\"system_role_id\":\"" + VIEWER_ROLE_ID + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn();
        UUID invitationId = UUID.fromString(
                objectMapper.readTree(invRes.getResponse().getContentAsString()).get("id").asText()
        );

        mockMvc.perform(get("/api/v1/me/invitations").with(oidcJwt(inviteeSub)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(invitationId.toString()));

        mockMvc.perform(post("/api/v1/orgs/{org_id}/invitations/{inv_id}/accept", orgId, invitationId)
                        .with(oidcJwt(inviteeSub)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    private UUID createOrg(String subject, String name) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/orgs")
                        .with(oidcJwt(subject))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private static UUID otherIdOr(UUID id) {
        return id;
    }

    private static JwtRequestPostProcessor oidcJwt(String subject) {
        return jwt().jwt(j -> j.claim("iss", ISSUER).subject(subject));
    }

    private Connection coreConnection() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), "core_app", "core_app_local_dev");
    }

    private Connection migratorConnection() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), "migrator_role", "migrator_local_dev");
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private void withFailingAuditTrigger(ThrowingRunnable action) throws Exception {
        try (Connection migrator = migratorConnection(); Statement stmt = migrator.createStatement()) {
            stmt.execute(
                    "CREATE OR REPLACE FUNCTION core_execution.fail_audit_13c() RETURNS trigger AS $$ " +
                    "BEGIN RAISE EXCEPTION 'simulated audit db failure'; END; $$ LANGUAGE plpgsql;"
            );
            stmt.execute(
                    "CREATE TRIGGER trg_fail_audit_13c BEFORE INSERT ON core_execution.audit_logs " +
                    "FOR EACH ROW EXECUTE FUNCTION core_execution.fail_audit_13c();"
            );
            action.run();
        } finally {
            try (Connection migrator = migratorConnection(); Statement stmt = migrator.createStatement()) {
                stmt.execute("DROP TRIGGER IF EXISTS trg_fail_audit_13c ON core_execution.audit_logs;");
                stmt.execute("DROP FUNCTION IF EXISTS core_execution.fail_audit_13c();");
            }
        }
    }

    private void insertUser(UUID id, String issuer, String subject, String email, String status) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO core_identity.users " +
                     "(id, external_issuer, external_subject_id, email, display_name, status) " +
                     "VALUES (?, ?, ?, ?, ?, ?)"
             )) {
            ps.setObject(1, id);
            ps.setString(2, issuer);
            ps.setString(3, subject);
            ps.setString(4, email);
            ps.setString(5, "User " + id);
            ps.setString(6, status);
            ps.executeUpdate();
        }
    }

    private UUID insertOrgRole(UUID orgId, String name) throws Exception {
        UUID roleId = UUID.randomUUID();
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO core_identity.organization_roles (id, org_id, name) VALUES (?, ?, ?)"
             )) {
            ps.setObject(1, roleId);
            ps.setObject(2, orgId);
            ps.setString(3, name);
            ps.executeUpdate();
        }
        return roleId;
    }

    private void setInvitationExpiresAt(UUID invId, Instant expiresAt) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE core_identity.organization_invitations SET expires_at = ? WHERE id = ?"
             )) {
            ps.setTimestamp(1, Timestamp.from(expiresAt));
            ps.setObject(2, invId);
            ps.executeUpdate();
        }
    }

    private UUID findMembershipId(UUID orgId, UUID userId) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT id FROM core_identity.organization_memberships WHERE org_id = ? AND user_id = ?"
             )) {
            ps.setObject(1, orgId);
            ps.setObject(2, userId);
            ResultSet rs = ps.executeQuery();
            rs.next();
            return rs.getObject(1, UUID.class);
        }
    }

    private String getInvitationStatus(UUID invId) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT status FROM core_identity.organization_invitations WHERE id = ?"
             )) {
            ps.setObject(1, invId);
            ResultSet rs = ps.executeQuery();
            rs.next();
            return rs.getString(1);
        }
    }

    private String getMembershipStatus(UUID orgId, UUID userId) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT status FROM core_identity.organization_memberships WHERE org_id = ? AND user_id = ?"
             )) {
            ps.setObject(1, orgId);
            ps.setObject(2, userId);
            ResultSet rs = ps.executeQuery();
            rs.next();
            return rs.getString(1);
        }
    }

    private UUID getMembershipSystemRoleId(UUID membershipId) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT system_role_id FROM core_identity.organization_memberships WHERE id = ?"
             )) {
            ps.setObject(1, membershipId);
            ResultSet rs = ps.executeQuery();
            rs.next();
            return rs.getObject(1, UUID.class);
        }
    }

    private int countPendingInvitations(UUID orgId, String emailHash) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT COUNT(*) FROM core_identity.organization_invitations " +
                     "WHERE org_id = ? AND email_hash = ? AND status = 'PENDING'"
             )) {
            ps.setObject(1, orgId);
            ps.setString(2, emailHash);
            ResultSet rs = ps.executeQuery();
            rs.next();
            return rs.getInt(1);
        }
    }

    private int countInvitations(UUID orgId, String emailHash) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT COUNT(*) FROM core_identity.organization_invitations " +
                     "WHERE org_id = ? AND email_hash = ?"
             )) {
            ps.setObject(1, orgId);
            ps.setString(2, emailHash);
            ResultSet rs = ps.executeQuery();
            rs.next();
            return rs.getInt(1);
        }
    }

    private int countMembershipsInOrgForUser(UUID orgId, UUID userId) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT COUNT(*) FROM core_identity.organization_memberships WHERE org_id = ? AND user_id = ?"
             )) {
            ps.setObject(1, orgId);
            ps.setObject(2, userId);
            ResultSet rs = ps.executeQuery();
            rs.next();
            return rs.getInt(1);
        }
    }

    private int countActiveOrgAdmins(UUID orgId) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT COUNT(*) FROM core_identity.organization_memberships " +
                     "WHERE org_id = ? AND system_role_id = ? AND status = 'ACTIVE'"
             )) {
            ps.setObject(1, orgId);
            ps.setObject(2, ORG_ADMIN_ROLE_ID);
            ResultSet rs = ps.executeQuery();
            rs.next();
            return rs.getInt(1);
        }
    }

    private boolean isMembershipActiveOrgAdmin(UUID membershipId) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT COUNT(*) FROM core_identity.organization_memberships " +
                     "WHERE id = ? AND system_role_id = ? AND status = 'ACTIVE'"
             )) {
            ps.setObject(1, membershipId);
            ps.setObject(2, ORG_ADMIN_ROLE_ID);
            ResultSet rs = ps.executeQuery();
            rs.next();
            return rs.getInt(1) == 1;
        }
    }
}
