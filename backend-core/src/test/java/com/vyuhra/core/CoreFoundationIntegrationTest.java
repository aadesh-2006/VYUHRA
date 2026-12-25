package com.vyuhra.core;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class CoreFoundationIntegrationTest {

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

    @Test
    void flywayMigrationsExecutedAsMigratorRoleOnCoreSchemasOnly() throws Exception {
        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), "migrator_role", "migrator_local_dev");
             Statement stmt = conn.createStatement()) {

            ResultSet rs = stmt.executeQuery(
                    "SELECT installed_by, success FROM core_execution.flyway_schema_history WHERE version = '1'"
            );
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString("installed_by")).isEqualTo("migrator_role");
            assertThat(rs.getBoolean("success")).isTrue();

            ResultSet ownerRs = stmt.executeQuery(
                    "SELECT tableowner FROM pg_tables WHERE schemaname = 'core_identity' AND tablename = 'users'"
            );
            assertThat(ownerRs.next()).isTrue();
            assertThat(ownerRs.getString("tableowner")).isEqualTo("migrator_role");

            ResultSet aiTables = stmt.executeQuery(
                    "SELECT COUNT(*) FROM pg_tables WHERE schemaname = 'ai_runtime'"
            );
            assertThat(aiTables.next()).isTrue();
            assertThat(aiTables.getInt(1)).isZero();
        }
    }

    @Test
    void coreAppHasDmlOnlyAndNoSchemaOwnershipOrDdlPrivileges() throws Exception {
        UUID userId = UUID.randomUUID();
        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), "core_app", "core_app_local_dev")) {

            try (PreparedStatement insert = conn.prepareStatement(
                    "INSERT INTO core_identity.users (id, external_issuer, external_subject_id, email, display_name, status) " +
                    "VALUES (?, ?, ?, ?, ?, 'ACTIVE')"
            )) {
                insert.setObject(1, userId);
                insert.setString(2, "https://idp.example.com");
                insert.setString(3, "oidc|" + userId);
                insert.setString(4, "marketer@example.com");
                insert.setString(5, "Marketer");
                assertThat(insert.executeUpdate()).isEqualTo(1);
            }

            try (PreparedStatement select = conn.prepareStatement(
                    "SELECT email FROM core_identity.users WHERE id = ?"
            )) {
                select.setObject(1, userId);
                ResultSet rs = select.executeQuery();
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("email")).isEqualTo("marketer@example.com");
            }

            try (PreparedStatement delete = conn.prepareStatement(
                    "DELETE FROM core_identity.users WHERE id = ?"
            )) {
                delete.setObject(1, userId);
                assertThat(delete.executeUpdate()).isEqualTo(1);
            }

            try (Statement ddlStmt = conn.createStatement()) {
                assertThatThrownBy(() ->
                        ddlStmt.execute("CREATE TABLE core_identity.unauthorized_ddl (id UUID PRIMARY KEY)")
                )
                        .isInstanceOf(SQLException.class)
                        .hasMessageContaining("permission denied");
            }
        }
    }

    @Test
    void aiRuntimeAppHasZeroAccessToCoreSchemasAndDmlOnlyOnAiRuntime() throws Exception {
        try (Connection migratorConn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), "migrator_role", "migrator_local_dev");
             Statement migratorStmt = migratorConn.createStatement()) {
            migratorStmt.execute("CREATE TABLE IF NOT EXISTS ai_runtime.test_probe (id UUID PRIMARY KEY)");
        }

        try (Connection aiConn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), "ai_runtime_app", "ai_runtime_local_dev");
             Statement aiStmt = aiConn.createStatement()) {

            assertThatThrownBy(() -> aiStmt.executeQuery("SELECT * FROM core_identity.users"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("permission denied");

            assertThatThrownBy(() -> aiStmt.executeQuery("SELECT * FROM core_execution.flyway_schema_history"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("permission denied");

            assertThatThrownBy(() -> aiStmt.execute("CREATE TABLE ai_runtime.unauthorized_ddl (id UUID PRIMARY KEY)"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("permission denied");

            UUID probeId = UUID.randomUUID();
            assertThat(aiStmt.executeUpdate(
                    "INSERT INTO ai_runtime.test_probe (id) VALUES ('" + probeId + "')"
            )).isEqualTo(1);
            assertThat(aiStmt.executeUpdate(
                    "DELETE FROM ai_runtime.test_probe WHERE id = '" + probeId + "'"
            )).isEqualTo(1);
        }
    }

    @Test
    void unauthenticatedProtectedRouteReturnsDocumentedErrorEnvelope() throws Exception {
        String correlationId = UUID.randomUUID().toString();
        mockMvc.perform(get("/api/v1/orgs")
                        .header("X-Correlation-Id", correlationId))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-Correlation-Id", correlationId))
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.error.http_status").value(401))
                .andExpect(jsonPath("$.error.correlation_id").value(correlationId))
                .andExpect(jsonPath("$.error.retryable").value(false))
                .andExpect(jsonPath("$.error.details").isArray())
                .andExpect(jsonPath("$.error.context").isMap());
    }

    @Test
    void authenticatedJwtPassesSecurityBoundaryWithoutExternalIdp() throws Exception {
        mockMvc.perform(get("/api/v1/nonexistent-security-probe").with(jwt()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.error.http_status").value(404));
    }

    @Test
    void livenessAndReadinessReportUpWhenPostgresIsAvailable() throws Exception {
        mockMvc.perform(get("/actuator/health/liveness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        mockMvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }
}
