package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReferenceIdempotencyIT {
    private static final String CANONICAL_REQUEST = """
            {"body":{},"method":"POST","path":"/test-resource"}
            """.strip();

    @ParameterizedTest
    @ValueSource(strings = {"catalog", "enrollment"})
    void referenceMigrationRequiresCompleteClaims(String service) throws Exception {
        Path migration = Path.of(System.getProperty("sdu.repository.root"),
                "reference-migrations", service, "V1__initial_schema.sql");
        try (PostgreSQLContainer<?> postgres =
                new PostgreSQLContainer<>(DockerImageName.parse("postgres:16.11"))) {
            postgres.start();
            try (Connection connection = DriverManager.getConnection(
                         postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 Statement statement = connection.createStatement()) {
                statement.execute(Files.readString(migration));
                connection.setAutoCommit(false);

                UUID resourceId = UUID.randomUUID();
                String requestHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(CANONICAL_REQUEST.getBytes(StandardCharsets.UTF_8)));
                insertClaim(connection, requestHash);
                try (var incomplete = connection.prepareStatement("UPDATE idempotency_requests SET resource_id = ?")) {
                    incomplete.setObject(1, resourceId);
                    assertEquals(1, incomplete.executeUpdate());
                }
                assertEquals("23514", assertThrows(SQLException.class, connection::commit).getSQLState());
                connection.rollback();

                insertClaim(connection, requestHash);
                statement.execute("""
                        UPDATE idempotency_requests SET response_status = 201, response_body = '{}'
                        """);
                assertEquals("23514", assertThrows(SQLException.class, connection::commit).getSQLState());
                connection.rollback();

                insertClaim(connection, requestHash);
                try (var finalizeClaim = connection.prepareStatement("""
                        UPDATE idempotency_requests
                        SET resource_id = ?, response_status = 201, response_body = '{"created":true}',
                            response_headers = '{"ETag":"version-1"}'
                        """)) {
                    finalizeClaim.setObject(1, resourceId);
                    assertEquals(1, finalizeClaim.executeUpdate());
                }
                connection.commit();

                try (ResultSet result = statement.executeQuery("""
                        SELECT resource_id, response_status, response_body->>'created',
                               response_headers->>'ETag', request_hash
                        FROM idempotency_requests
                        """)) {
                    assertTrue(result.next());
                    assertEquals(resourceId, result.getObject(1, UUID.class));
                    assertEquals(201, result.getInt(2));
                    assertEquals("true", result.getString(3));
                    assertEquals("version-1", result.getString(4));
                    assertEquals(requestHash, result.getString(5));
                }
            }
        }
    }

    private static void insertClaim(Connection connection, String requestHash) throws SQLException {
        try (var claim = connection.prepareStatement("""
                INSERT INTO idempotency_requests
                    (request_id, principal_issuer, principal_subject, http_method, resource_path,
                     idempotency_key, request_hash)
                VALUES (gen_random_uuid(), 'test-issuer', 'test-subject', 'POST',
                        '/test-resource', 'test-key', ?)
                """)) {
            claim.setString(1, requestHash);
            assertEquals(1, claim.executeUpdate());
        }
    }
}
