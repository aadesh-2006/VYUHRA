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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class OrganizationIntegrationTest {

    private static final UUID ORG_ADMIN_ROLE_ID =
            UUID.fromString("00000000-0000-4000-8000-000000000001");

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

    @Test
    void createsOrganizationOrgAdminMembershipAndAuditLogAtomically() throws Exception {
        UUID userId = UUID.randomUUID();
        String issuer = "https://idp.example.com";
        String subject = "sub-create-" + userId;
        UUID correlationId = UUID.randomUUID();
        insertUser(userId, issuer, subject, "ACTIVE");

        MvcResult result = mockMvc.perform(post("/api/v1/orgs")
                        .with(oidcJwt(issuer, subject))
                        .header("X-Correlation-Id", correlationId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": "Luminary Brands Group"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Luminary Brands Group"))
                .andExpect(jsonPath("$.slug").value("luminary-brands-group"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.created_at").isNotEmpty())
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        UUID orgId = UUID.fromString(json.get("id").asText());

        try (Connection conn = coreConnection()) {
            UUID membershipId;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT id, system_role_id, org_role_id, status " +
                    "FROM core_identity.organization_memberships WHERE org_id = ? AND user_id = ?"
            )) {
                ps.setObject(1, orgId);
                ps.setObject(2, userId);
                ResultSet rs = ps.executeQuery();
                assertThat(rs.next()).isTrue();
                membershipId = rs.getObject("id", UUID.class);
                assertThat(rs.getObject("system_role_id", UUID.class)).isEqualTo(ORG_ADMIN_ROLE_ID);
                assertThat(rs.getObject("org_role_id")).isNull();
                assertThat(rs.getString("status")).isEqualTo("ACTIVE");
            }

            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT brand_id, actor_membership_id, actor_user_id, actor_subject_snapshot, " +
                    "action, target_type, target_id, correlation_id, details_jsonb->>'slug' AS slug " +
                    "FROM core_execution.audit_logs WHERE org_id = ?"
            )) {
                ps.setObject(1, orgId);
                ResultSet rs = ps.executeQuery();
                assertThat(rs.next()).isTrue();
                assertThat(rs.getObject("brand_id")).isNull();
                assertThat(rs.getObject("actor_membership_id", UUID.class)).isEqualTo(membershipId);
                assertThat(rs.getObject("actor_user_id", UUID.class)).isEqualTo(userId);
                assertThat(rs.getString("actor_subject_snapshot")).isEqualTo(issuer + "|" + subject);
                assertThat(rs.getString("action")).isEqualTo("ORG_CREATED");
                assertThat(rs.getString("target_type")).isEqualTo("ORGANIZATION");
                assertThat(rs.getObject("target_id", UUID.class)).isEqualTo(orgId);
                assertThat(rs.getObject("correlation_id", UUID.class)).isEqualTo(correlationId);
                assertThat(rs.getString("slug")).isEqualTo("luminary-brands-group");
            }
        }
    }

    @Test
    void enforcesIssuerSubjectIsolationAndRejectsUnknownOrDisabledUsersWithZeroWrites() throws Exception {
        String sharedSub = "shared-sub-" + UUID.randomUUID();
        UUID userA = UUID.randomUUID();
        UUID userB = UUID.randomUUID();
        UUID disabledUser = UUID.randomUUID();

        insertUser(userA, "https://idp-a.example.com", sharedSub, "ACTIVE");
        insertUser(userB, "https://idp-b.example.com", sharedSub, "ACTIVE");
        insertUser(disabledUser, "https://idp-a.example.com", "disabled-" + disabledUser, "DISABLED");

        String slugA = "org-a-" + UUID.randomUUID();
        String slugB = "org-b-" + UUID.randomUUID();

        mockMvc.perform(post("/api/v1/orgs")
                        .with(oidcJwt("https://idp-a.example.com", sharedSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Org A\",\"slug\":\"" + slugA + "\"}"))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/orgs")
                        .with(oidcJwt("https://idp-b.example.com", sharedSub))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Org B\",\"slug\":\"" + slugB + "\"}"))
                .andExpect(status().isCreated());

        String unknownSlug = "unknown-org-" + UUID.randomUUID();
        mockMvc.perform(post("/api/v1/orgs")
                        .with(oidcJwt("https://idp-a.example.com", "unprovisioned-sub"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Unknown\",\"slug\":\"" + unknownSlug + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("USER_NOT_PROVISIONED"));

        String disabledSlug = "disabled-org-" + UUID.randomUUID();
        mockMvc.perform(post("/api/v1/orgs")
                        .with(oidcJwt("https://idp-a.example.com", "disabled-" + disabledUser))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Disabled\",\"slug\":\"" + disabledSlug + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("USER_DISABLED"));

        assertThat(countOrganizationsBySlug(unknownSlug)).isZero();
        assertThat(countOrganizationsBySlug(disabledSlug)).isZero();
    }

    @Test
    void duplicateSlugReturns409WithoutExtraRows() throws Exception {
        UUID userId = UUID.randomUUID();
        String issuer = "https://idp.example.com";
        String subject = "sub-dup-" + userId;
        insertUser(userId, issuer, subject, "ACTIVE");

        String slug = "dup-slug-" + UUID.randomUUID();
        MvcResult first = mockMvc.perform(post("/api/v1/orgs")
                        .with(oidcJwt(issuer, subject))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Dup Org\",\"slug\":\"" + slug + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID orgId = UUID.fromString(
                objectMapper.readTree(first.getResponse().getContentAsString()).get("id").asText()
        );

        mockMvc.perform(post("/api/v1/orgs")
                        .with(oidcJwt(issuer, subject))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Dup Org 2\",\"slug\":\"" + slug + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ORG_SLUG_CONFLICT"));

        assertThat(countOrganizationsBySlug(slug)).isEqualTo(1);
        assertThat(countMembershipsForUser(userId)).isEqualTo(1);
        assertThat(countAuditLogsForOrg(orgId)).isEqualTo(1);
    }

    @Test
    void concurrentDuplicateSlugCreationAllowsOneAndRejectsOne() throws Exception {
        UUID user1 = UUID.randomUUID();
        UUID user2 = UUID.randomUUID();
        String issuer = "https://idp.example.com";
        insertUser(user1, issuer, "conc-1-" + user1, "ACTIVE");
        insertUser(user2, issuer, "conc-2-" + user2, "ACTIVE");

        String slug = "concurrent-slug-" + UUID.randomUUID();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        try {
            Callable<Integer> task1 = () -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(post("/api/v1/orgs")
                                .with(oidcJwt(issuer, "conc-1-" + user1))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\":\"Concurrent 1\",\"slug\":\"" + slug + "\"}"))
                        .andReturn().getResponse().getStatus();
            };
            Callable<Integer> task2 = () -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(post("/api/v1/orgs")
                                .with(oidcJwt(issuer, "conc-2-" + user2))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\":\"Concurrent 2\",\"slug\":\"" + slug + "\"}"))
                        .andReturn().getResponse().getStatus();
            };

            Future<Integer> f1 = pool.submit(task1);
            Future<Integer> f2 = pool.submit(task2);
            ready.await();
            start.countDown();

            List<Integer> statuses = new ArrayList<>();
            statuses.add(f1.get());
            statuses.add(f2.get());

            assertThat(statuses).containsExactlyInAnyOrder(201, 409);
            assertThat(countOrganizationsBySlug(slug)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void auditFailureAndMembershipFailureRollBackEntireCreationTransaction() throws Exception {
        UUID userId = UUID.randomUUID();
        String issuer = "https://idp.example.com";
        String subject = "sub-rb-" + userId;
        insertUser(userId, issuer, subject, "ACTIVE");

        String auditFailSlug = "audit-fail-" + UUID.randomUUID();
        try (Connection migrator = migratorConnection(); Statement stmt = migrator.createStatement()) {
            stmt.execute(
                    "CREATE OR REPLACE FUNCTION core_execution.fail_audit_for_test() RETURNS trigger AS $$ " +
                    "BEGIN RAISE EXCEPTION 'simulated audit db failure'; END; $$ LANGUAGE plpgsql;"
            );
            stmt.execute(
                    "CREATE TRIGGER trg_fail_audit_for_test BEFORE INSERT ON core_execution.audit_logs " +
                    "FOR EACH ROW EXECUTE FUNCTION core_execution.fail_audit_for_test();"
            );
            mockMvc.perform(post("/api/v1/orgs")
                            .with(oidcJwt(issuer, subject))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"Audit Fail\",\"slug\":\"" + auditFailSlug + "\"}"))
                    .andExpect(status().isInternalServerError());

            assertThat(countOrganizationsBySlug(auditFailSlug)).isZero();
            assertThat(countMembershipsForUser(userId)).isZero();
        } finally {
            try (Connection migrator = migratorConnection(); Statement stmt = migrator.createStatement()) {
                stmt.execute("DROP TRIGGER IF EXISTS trg_fail_audit_for_test ON core_execution.audit_logs;");
                stmt.execute("DROP FUNCTION IF EXISTS core_execution.fail_audit_for_test();");
            }
        }

        String membershipFailSlug = "membership-fail-" + UUID.randomUUID();
        try (Connection migrator = migratorConnection(); Statement stmt = migrator.createStatement()) {
            stmt.execute(
                    "CREATE OR REPLACE FUNCTION core_identity.fail_membership_for_test() RETURNS trigger AS $$ " +
                    "BEGIN RAISE EXCEPTION 'simulated membership db failure'; END; $$ LANGUAGE plpgsql;"
            );
            stmt.execute(
                    "CREATE TRIGGER trg_fail_membership_for_test BEFORE INSERT ON core_identity.organization_memberships " +
                    "FOR EACH ROW EXECUTE FUNCTION core_identity.fail_membership_for_test();"
            );
            mockMvc.perform(post("/api/v1/orgs")
                            .with(oidcJwt(issuer, subject))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"Membership Fail\",\"slug\":\"" + membershipFailSlug + "\"}"))
                    .andExpect(status().isInternalServerError());

            assertThat(countOrganizationsBySlug(membershipFailSlug)).isZero();
        } finally {
            try (Connection migrator = migratorConnection(); Statement stmt = migrator.createStatement()) {
                stmt.execute("DROP TRIGGER IF EXISTS trg_fail_membership_for_test ON core_identity.organization_memberships;");
                stmt.execute("DROP FUNCTION IF EXISTS core_identity.fail_membership_for_test();");
            }
        }
    }

    @Test
    void retrievalEnforcesActiveMembershipConcealsExistenceAndSupportsSuspendedAndOffboarding() throws Exception {
        String issuer = "https://idp.example.com";
        UUID activeMember = UUID.randomUUID();
        UUID nonMember = UUID.randomUUID();
        UUID invitedUser = UUID.randomUUID();
        UUID revokedUser = UUID.randomUUID();

        insertUser(activeMember, issuer, "active-" + activeMember, "ACTIVE");
        insertUser(nonMember, issuer, "nonmember-" + nonMember, "ACTIVE");
        insertUser(invitedUser, issuer, "invited-" + invitedUser, "ACTIVE");
        insertUser(revokedUser, issuer, "revoked-" + revokedUser, "ACTIVE");

        MvcResult createRes = mockMvc.perform(post("/api/v1/orgs")
                        .with(oidcJwt(issuer, "active-" + activeMember))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Readable Org\",\"slug\":\"readable-" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        UUID orgId = UUID.fromString(
                objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asText()
        );

        insertMembership(orgId, invitedUser, "INVITED");
        insertMembership(orgId, revokedUser, "REVOKED");

        // Active member retrieves ACTIVE org
        mockMvc.perform(get("/api/v1/orgs/{org_id}", orgId)
                        .with(oidcJwt(issuer, "active-" + activeMember)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(orgId.toString()))
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        // Active member can read SUSPENDED and OFFBOARDING org metadata
        updateOrgStatus(orgId, "SUSPENDED");
        mockMvc.perform(get("/api/v1/orgs/{org_id}", orgId)
                        .with(oidcJwt(issuer, "active-" + activeMember)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUSPENDED"));

        updateOrgStatus(orgId, "OFFBOARDING");
        mockMvc.perform(get("/api/v1/orgs/{org_id}", orgId)
                        .with(oidcJwt(issuer, "active-" + activeMember)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OFFBOARDING"));

        // Non-member, INVITED, REVOKED, and nonexistent orgId produce indistinguishable 404
        String nonMemberBody = mockMvc.perform(get("/api/v1/orgs/{org_id}", orgId)
                        .with(oidcJwt(issuer, "nonmember-" + nonMember)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"))
                .andReturn().getResponse().getContentAsString();

        mockMvc.perform(get("/api/v1/orgs/{org_id}", orgId)
                        .with(oidcJwt(issuer, "invited-" + invitedUser)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));

        mockMvc.perform(get("/api/v1/orgs/{org_id}", orgId)
                        .with(oidcJwt(issuer, "revoked-" + revokedUser)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));

        String missingBody = mockMvc.perform(get("/api/v1/orgs/{org_id}", UUID.randomUUID())
                        .with(oidcJwt(issuer, "active-" + activeMember)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"))
                .andReturn().getResponse().getContentAsString();

        assertThat(objectMapper.readTree(nonMemberBody).get("error").get("message").asText())
                .isEqualTo(objectMapper.readTree(missingBody).get("error").get("message").asText());
    }

    @Test
    void rejectsMalformedUuidPathAndInvalidPayloads() throws Exception {
        UUID userId = UUID.randomUUID();
        String issuer = "https://idp.example.com";
        String subject = "sub-val-" + userId;
        insertUser(userId, issuer, subject, "ACTIVE");

        mockMvc.perform(get("/api/v1/orgs/not-a-uuid")
                        .with(oidcJwt(issuer, subject)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));

        mockMvc.perform(post("/api/v1/orgs")
                        .with(oidcJwt(issuer, subject))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"   \"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/v1/orgs")
                        .with(oidcJwt(issuer, subject))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Valid\",\"slug\":\"bad_slug!\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }

    private static JwtRequestPostProcessor oidcJwt(String issuer, String subject) {
        return jwt().jwt(j -> j.claim("iss", issuer).subject(subject));
    }

    private Connection coreConnection() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), "core_app", "core_app_local_dev");
    }

    private Connection migratorConnection() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), "migrator_role", "migrator_local_dev");
    }

    private int countMembershipsForUser(UUID userId) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT COUNT(*) FROM core_identity.organization_memberships WHERE user_id = ?"
             )) {
            ps.setObject(1, userId);
            ResultSet rs = ps.executeQuery();
            rs.next();
            return rs.getInt(1);
        }
    }

    private int countAuditLogsForOrg(UUID orgId) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT COUNT(*) FROM core_execution.audit_logs WHERE org_id = ?"
             )) {
            ps.setObject(1, orgId);
            ResultSet rs = ps.executeQuery();
            rs.next();
            return rs.getInt(1);
        }
    }

    private void insertUser(UUID id, String issuer, String subject, String status) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO core_identity.users " +
                     "(id, external_issuer, external_subject_id, email, display_name, status) " +
                     "VALUES (?, ?, ?, ?, ?, ?)"
             )) {
            ps.setObject(1, id);
            ps.setString(2, issuer);
            ps.setString(3, subject);
            ps.setString(4, id + "@example.com");
            ps.setString(5, "User " + id);
            ps.setString(6, status);
            ps.executeUpdate();
        }
    }

    private void insertMembership(UUID orgId, UUID userId, String status) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO core_identity.organization_memberships " +
                     "(id, org_id, user_id, system_role_id, org_role_id, status) " +
                     "VALUES (?, ?, ?, ?, NULL, ?)"
             )) {
            ps.setObject(1, UUID.randomUUID());
            ps.setObject(2, orgId);
            ps.setObject(3, userId);
            ps.setObject(4, ORG_ADMIN_ROLE_ID);
            ps.setString(5, status);
            ps.executeUpdate();
        }
    }

    private void updateOrgStatus(UUID orgId, String status) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE core_identity.organizations SET status = ? WHERE id = ?"
             )) {
            ps.setString(1, status);
            ps.setObject(2, orgId);
            ps.executeUpdate();
        }
    }

    private int countOrganizationsBySlug(String slug) throws Exception {
        try (Connection conn = coreConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT COUNT(*) FROM core_identity.organizations WHERE slug = ?"
             )) {
            ps.setString(1, slug);
            ResultSet rs = ps.executeQuery();
            rs.next();
            return rs.getInt(1);
        }
    }
}
