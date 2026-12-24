package com.vyuhra.core.identity;

import com.vyuhra.core.common.DomainException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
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
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class UserIdentityPersistenceIntegrationTest {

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
    private UserLookupService userLookupService;

    @Test
    void v2MigrationExecutedAsMigratorRoleAndEnforcesCompositeIssuerSubjectUniqueness() throws Exception {
        try (Connection migratorConn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), "migrator_role", "migrator_local_dev");
             Statement stmt = migratorConn.createStatement()) {
            ResultSet rs = stmt.executeQuery(
                    "SELECT installed_by, success FROM core_execution.flyway_schema_history WHERE version = '2'"
            );
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString("installed_by")).isEqualTo("migrator_role");
            assertThat(rs.getBoolean("success")).isTrue();
        }

        UUID userA = UUID.randomUUID();
        UUID userB = UUID.randomUUID();
        String sharedSub = "shared-sub-" + UUID.randomUUID();

        try (Connection coreConn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), "core_app", "core_app_local_dev")) {
            insertUser(coreConn, userA, "https://idp-a.example.com", sharedSub, "a@example.com", "User A", "ACTIVE");
            insertUser(coreConn, userB, "https://idp-b.example.com", sharedSub, "b@example.com", "User B", "ACTIVE");

            // Duplicate (external_issuer, external_subject_id) must be rejected
            assertThatThrownBy(() ->
                    insertUser(coreConn, UUID.randomUUID(), "https://idp-a.example.com", sharedSub,
                            "dup@example.com", "Dup", "ACTIVE")
            )
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("uq_users_external_identity");
        }

        UserEntity resolvedA = userLookupService.resolveActiveUser(jwt("https://idp-a.example.com", sharedSub));
        UserEntity resolvedB = userLookupService.resolveActiveUser(jwt("https://idp-b.example.com", sharedSub));

        assertThat(resolvedA.getId()).isEqualTo(userA);
        assertThat(resolvedB.getId()).isEqualTo(userB);
        assertThat(resolvedA.getId()).isNotEqualTo(resolvedB.getId());
    }

    @Test
    void rejectsDisabledAndUnknownUsersAgainstPostgres() throws Exception {
        UUID disabledId = UUID.randomUUID();
        String disabledSub = "disabled-sub-" + UUID.randomUUID();

        try (Connection coreConn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), "core_app", "core_app_local_dev")) {
            insertUser(coreConn, disabledId, "https://idp-a.example.com", disabledSub,
                    "disabled@example.com", "Disabled User", "DISABLED");
        }

        assertThatThrownBy(() ->
                userLookupService.resolveActiveUser(jwt("https://idp-a.example.com", disabledSub))
        )
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getErrorCode()).isEqualTo("USER_DISABLED"));

        assertThatThrownBy(() ->
                userLookupService.resolveActiveUser(jwt("https://idp-a.example.com", "unknown-" + UUID.randomUUID()))
        )
                .isInstanceOf(DomainException.class)
                .satisfies(ex -> assertThat(((DomainException) ex).getErrorCode()).isEqualTo("USER_NOT_PROVISIONED"));
    }

    private static void insertUser(
            Connection conn,
            UUID id,
            String issuer,
            String subject,
            String email,
            String displayName,
            String status
    ) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO core_identity.users (id, external_issuer, external_subject_id, email, display_name, status) " +
                "VALUES (?, ?, ?, ?, ?, ?)"
        )) {
            ps.setObject(1, id);
            ps.setString(2, issuer);
            ps.setString(3, subject);
            ps.setString(4, email);
            ps.setString(5, displayName);
            ps.setString(6, status);
            ps.executeUpdate();
        }
    }

    private static Jwt jwt(String iss, String sub) {
        return new Jwt(
                "token",
                Instant.now(),
                Instant.now().plusSeconds(300),
                Map.of("alg", "RS256"),
                Map.of("iss", iss, "sub", sub)
        );
    }
}
