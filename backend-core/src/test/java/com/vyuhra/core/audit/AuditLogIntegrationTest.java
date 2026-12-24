package com.vyuhra.core.audit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class AuditLogIntegrationTest {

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
    private AuditLogService auditLogService;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void v3SeedsCanonicalRolesAndCreatesOwnedAuditTableWithIndexes() throws Exception {
        try (Connection migratorConn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), "migrator_role", "migrator_local_dev");
             Statement stmt = migratorConn.createStatement()) {

            ResultSet v3 = stmt.executeQuery(
                    "SELECT installed_by, success FROM core_execution.flyway_schema_history WHERE version = '3'"
            );
            assertThat(v3.next()).isTrue();
            assertThat(v3.getString("installed_by")).isEqualTo("migrator_role");
            assertThat(v3.getBoolean("success")).isTrue();

            ResultSet roles = stmt.executeQuery(
                    "SELECT name FROM core_identity.system_roles ORDER BY name"
            );
            List<String> roleNames = new java.util.ArrayList<>();
            while (roles.next()) {
                roleNames.add(roles.getString("name"));
            }
            assertThat(roleNames).containsExactlyInAnyOrder(
                    "ORG_ADMIN", "BRAND_MANAGER", "STRATEGIST", "REVIEWER", "ANALYST", "VIEWER"
            );

            ResultSet owner = stmt.executeQuery(
                    "SELECT tableowner FROM pg_tables WHERE schemaname = 'core_execution' AND tablename = 'audit_logs'"
            );
            assertThat(owner.next()).isTrue();
            assertThat(owner.getString("tableowner")).isEqualTo("migrator_role");

            ResultSet indexes = stmt.executeQuery(
                    "SELECT indexname FROM pg_indexes WHERE schemaname = 'core_execution' AND tablename = 'audit_logs'"
            );
            List<String> idxNames = new java.util.ArrayList<>();
            while (indexes.next()) {
                idxNames.add(indexes.getString("indexname"));
            }
            assertThat(idxNames).contains("idx_audit_logs_org_created_id", "idx_audit_logs_correlation_id");
        }
    }

    @Test
    void enforcesAppendOnlyPermissionsForCoreAppAndDeniesAiRuntimeApp() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID auditId = UUID.randomUUID();
        UUID correlationId = UUID.randomUUID();

        try (Connection coreConn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), "core_app", "core_app_local_dev")) {
            insertOrg(coreConn, orgId, "audit-perm-org");

            try (PreparedStatement ins = coreConn.prepareStatement(
                    "INSERT INTO core_execution.audit_logs " +
                    "(id, org_id, brand_id, actor_membership_id, actor_user_id, actor_subject_snapshot, action, target_type, target_id, correlation_id) " +
                    "VALUES (?, ?, NULL, NULL, NULL, 'SYSTEM', 'TEST_ACTION', 'ORGANIZATION', ?, ?)"
            )) {
                ins.setObject(1, auditId);
                ins.setObject(2, orgId);
                ins.setObject(3, orgId);
                ins.setObject(4, correlationId);
                assertThat(ins.executeUpdate()).isEqualTo(1);
            }

            try (PreparedStatement sel = coreConn.prepareStatement(
                    "SELECT action FROM core_execution.audit_logs WHERE id = ?"
            )) {
                sel.setObject(1, auditId);
                ResultSet rs = sel.executeQuery();
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("action")).isEqualTo("TEST_ACTION");
            }

            try (Statement ddlOrDml = coreConn.createStatement()) {
                assertThatThrownBy(() ->
                        ddlOrDml.executeUpdate("UPDATE core_execution.audit_logs SET action = 'TAMPERED' WHERE id = '" + auditId + "'")
                ).isInstanceOf(SQLException.class).hasMessageContaining("permission denied");

                assertThatThrownBy(() ->
                        ddlOrDml.executeUpdate("DELETE FROM core_execution.audit_logs WHERE id = '" + auditId + "'")
                ).isInstanceOf(SQLException.class).hasMessageContaining("permission denied");

                assertThatThrownBy(() ->
                        ddlOrDml.execute("TRUNCATE TABLE core_execution.audit_logs")
                ).isInstanceOf(SQLException.class).hasMessageContaining("permission denied");
            }
        }

        try (Connection aiConn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), "ai_runtime_app", "ai_runtime_local_dev");
             Statement aiStmt = aiConn.createStatement()) {
            assertThatThrownBy(() -> aiStmt.executeQuery("SELECT * FROM core_execution.audit_logs"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("permission denied");

            assertThatThrownBy(() -> aiStmt.executeUpdate(
                    "INSERT INTO core_execution.audit_logs " +
                    "(id, org_id, brand_id, actor_membership_id, actor_user_id, actor_subject_snapshot, action, target_type, correlation_id) " +
                    "VALUES ('" + UUID.randomUUID() + "', '" + orgId + "', NULL, NULL, NULL, 'SYSTEM', 'AI_PROBE', 'ORGANIZATION', '" + UUID.randomUUID() + "')"
            )).isInstanceOf(SQLException.class)
                    .hasMessageContaining("permission denied");
        }
    }

    @Test
    void enforcesReferentialIntegrityNullabilityAndBrandRestriction() throws Exception {
        UUID orgA = UUID.randomUUID();
        UUID orgB = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID membershipA = UUID.randomUUID();
        UUID roleOrgAdmin = UUID.fromString("00000000-0000-4000-8000-000000000001");

        try (Connection coreConn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), "core_app", "core_app_local_dev")) {
            insertOrg(coreConn, orgA, "audit-fk-org-a-" + orgA);
            insertOrg(coreConn, orgB, "audit-fk-org-b-" + orgB);
            insertUser(coreConn, userId, "https://idp.example.com", "sub-" + userId);
            insertMembership(coreConn, membershipA, orgA, userId, roleOrgAdmin);

            // Valid human membership action succeeds
            transactionTemplate.executeWithoutResult(status ->
                    auditLogService.recordHumanAction(
                            orgA, null, membershipA, userId, "https://idp.example.com|sub-" + userId,
                            "ORG_UPDATED", "ORGANIZATION", orgA, UUID.randomUUID(), Map.of("k", "v")
                    )
            );
            // Valid human membership action with max-length (768 chars) issuer|subject snapshot succeeds
            String longSnapshot = "https://" + "a".repeat(504) + "|" + "b".repeat(255);
            transactionTemplate.executeWithoutResult(status ->
                    auditLogService.recordHumanAction(
                            orgA, null, membershipA, userId, longSnapshot,
                            "ORG_UPDATED", "ORGANIZATION", orgA, UUID.randomUUID(), Map.of("k", "v")
                    )
            );
            assertThat(auditLogRepository.findByOrgIdOrderByCreatedAtDescIdDesc(orgA))
                    .hasSize(2)
                    .anySatisfy(entry -> assertThat(entry.getActorSubjectSnapshot()).isEqualTo(longSnapshot));

            // Invalid org_id fails
            assertThatThrownBy(() ->
                    transactionTemplate.executeWithoutResult(status ->
                            auditLogService.recordSystemAction(
                                    UUID.randomUUID(), null, "SYSTEM", "BAD_ORG", "ORGANIZATION",
                                    orgA, UUID.randomUUID(), Map.of()
                            )
                    )
            ).isInstanceOf(DataIntegrityViolationException.class);

            // Membership belonging to orgA used in orgB audit log fails
            assertThatThrownBy(() ->
                    transactionTemplate.executeWithoutResult(status ->
                            auditLogService.recordHumanAction(
                                    orgB, null, membershipA, userId, "sub-" + userId,
                                    "CROSS_ORG", "ORGANIZATION", orgB, UUID.randomUUID(), Map.of()
                            )
                    )
            ).isInstanceOf(DataIntegrityViolationException.class);

            // Membership/user mismatch fails
            assertThatThrownBy(() ->
                    transactionTemplate.executeWithoutResult(status ->
                            auditLogService.recordHumanAction(
                                    orgA, null, membershipA, UUID.randomUUID(), "sub-mismatch",
                                    "MISMATCH", "ORGANIZATION", orgA, UUID.randomUUID(), Map.of()
                            )
                    )
            ).isInstanceOf(DataIntegrityViolationException.class);

            // Non-null brand_id fails temporary CHECK (brand_id IS NULL)
            assertThatThrownBy(() ->
                    transactionTemplate.executeWithoutResult(status ->
                            auditLogService.recordSystemAction(
                                    orgA, UUID.randomUUID(), "SYSTEM", "BRAND_SET", "BRAND",
                                    orgA, UUID.randomUUID(), Map.of()
                            )
                    )
            ).isInstanceOf(DataIntegrityViolationException.class);

            // Invalid actor nullability combination fails CHECK at SQL level
            try (PreparedStatement badNullability = coreConn.prepareStatement(
                    "INSERT INTO core_execution.audit_logs " +
                    "(id, org_id, brand_id, actor_membership_id, actor_user_id, actor_subject_snapshot, action, target_type, correlation_id) " +
                    "VALUES (?, ?, NULL, ?, NULL, 'bad', 'BAD_NULL', 'ORGANIZATION', ?)"
            )) {
                badNullability.setObject(1, UUID.randomUUID());
                badNullability.setObject(2, orgA);
                badNullability.setObject(3, membershipA);
                badNullability.setObject(4, UUID.randomUUID());
                assertThatThrownBy(badNullability::executeUpdate)
                        .isInstanceOf(SQLException.class)
                        .hasMessageContaining("chk_audit_logs_actor_nullability");
            }
        }
    }

    @Test
    void enforcesMandatoryTransactionAndRollsBackCallerOnAuditFailure() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID correlationId = UUID.randomUUID();

        // Calling outside a transaction fails
        assertThatThrownBy(() ->
                auditLogService.recordSystemAction(
                        orgId, null, "SYSTEM", "NO_TX", "ORGANIZATION", orgId, correlationId, Map.of()
                )
        ).isInstanceOf(IllegalTransactionStateException.class);

        // Audit failure rolls back surrounding business transaction
        UUID rolledBackOrgId = UUID.randomUUID();
        assertThatThrownBy(() ->
                transactionTemplate.executeWithoutResult(status -> {
                    jdbcTemplate.update(
                            "INSERT INTO core_identity.organizations (id, name, slug, status) VALUES (?, ?, ?, 'ACTIVE')",
                            rolledBackOrgId, "Rollback Org", "rollback-" + rolledBackOrgId
                    );
                    // Trigger CHECK (brand_id IS NULL) violation inside the same Spring transaction
                    auditLogService.recordSystemAction(
                            rolledBackOrgId, UUID.randomUUID(), "SYSTEM", "FAIL_AUDIT",
                            "ORGANIZATION", rolledBackOrgId, correlationId, Map.of()
                    );
                })
        ).isInstanceOf(DataIntegrityViolationException.class);

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM core_identity.organizations WHERE id = ?",
                Integer.class,
                rolledBackOrgId
        );
        assertThat(count).isZero();
    }

    private static void insertOrg(Connection conn, UUID id, String slug) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO core_identity.organizations (id, name, slug, status) VALUES (?, ?, ?, 'ACTIVE')"
        )) {
            ps.setObject(1, id);
            ps.setString(2, "Org " + slug);
            ps.setString(3, slug);
            ps.executeUpdate();
        }
    }

    private static void insertUser(Connection conn, UUID id, String iss, String sub) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO core_identity.users (id, external_issuer, external_subject_id, email, display_name, status) " +
                "VALUES (?, ?, ?, 'u@example.com', 'User', 'ACTIVE')"
        )) {
            ps.setObject(1, id);
            ps.setString(2, iss);
            ps.setString(3, sub);
            ps.executeUpdate();
        }
    }

    private static void insertMembership(Connection conn, UUID id, UUID orgId, UUID userId, UUID sysRoleId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO core_identity.organization_memberships (id, org_id, user_id, system_role_id, status) " +
                "VALUES (?, ?, ?, ?, 'ACTIVE')"
        )) {
            ps.setObject(1, id);
            ps.setObject(2, orgId);
            ps.setObject(3, userId);
            ps.setObject(4, sysRoleId);
            ps.executeUpdate();
        }
    }
}
