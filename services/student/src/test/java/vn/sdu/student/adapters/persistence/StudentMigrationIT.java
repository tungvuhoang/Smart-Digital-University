package vn.sdu.student.adapters.persistence;

import java.nio.file.Files;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.sdu.student.domain.Student;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudentMigrationIT extends StudentPostgresFixture {
    private static final String ISSUER = "https://issuer.example/realms/sdu";

    @Test
    void migrateCleanAndValidate() throws Exception {
        flyway.validate();
        assertEquals(0, flyway.migrate().migrationsExecuted);
        var migration = ROOT.resolve("services/student/src/main/resources/db/migration/V1__initial_schema.sql");
        assertEquals(-1, Files.mismatch(ROOT.resolve("reference-migrations/student/V1__initial_schema.sql"), migration));
        assertEquals("student_runtime", runtime.queryForObject("SELECT current_user", String.class));
        assertSqlState("42501", () -> runtime.execute("CREATE TABLE public.runtime_probe (id int)"));
        assertSqlState("42501", () -> runtime.update("DELETE FROM students WHERE student_id = ?", UUID.randomUUID()));
        String subject = UUID.randomUUID().toString();
        UUID id = insertStudent(subject, "ACTIVE");
        var repository = new StudentRepository(runtime);
        var expected = new Student(id, ISSUER, subject, id.toString(), "Student Fixture",
                "student@example.test", Student.Status.ACTIVE, 1);
        assertEquals(expected, repository.findById(id).orElseThrow());
        assertEquals(expected, repository.findByIdentity(ISSUER, subject).orElseThrow());
        assertTrue(repository.findByIdentity(ISSUER + "/other", subject).isEmpty());
    }

    @Test
    void duplicateIssuerSubjectRejected() {
        String subject = UUID.randomUUID().toString();
        insertStudent(subject, "ACTIVE");
        assertSqlState("23505", () -> insertStudent(subject, "ACTIVE"));
    }

    @Test
    void invalidStatusRejected() {
        assertSqlState("23514", () -> insertStudent(UUID.randomUUID().toString(), "UNKNOWN"));
    }

    @Test
    void identityImmutable() {
        UUID id = insertStudent(UUID.randomUUID().toString(), "ACTIVE");
        assertSqlState("23514", () -> runtime.update("UPDATE students SET student_id = ? WHERE student_id = ?",
                UUID.randomUUID(), id));
        assertSqlState("23514", () -> runtime.update("UPDATE students SET keycloak_issuer = ? WHERE student_id = ?",
                ISSUER + "/other", id));
        assertSqlState("23514", () -> runtime.update("UPDATE students SET keycloak_sub = ? WHERE student_id = ?",
                UUID.randomUUID().toString(), id));
    }

    private static UUID insertStudent(String subject, String status) {
        UUID id = UUID.randomUUID();
        runtime.update("""
                INSERT INTO students (student_id, keycloak_issuer, keycloak_sub, code, full_name, email, status, version)
                VALUES (?, ?, ?, ?, ?, ?, ?, 1)
                """, id, ISSUER, subject, id.toString(), "Student Fixture", "student@example.test", status);
        return id;
    }

    private static void assertSqlState(String expected, Runnable command) {
        var failure = assertThrows(org.springframework.dao.DataAccessException.class, command::run);
        assertTrue(failure.getMostSpecificCause() instanceof SQLException);
        assertEquals(expected, ((SQLException) failure.getMostSpecificCause()).getSQLState());
    }
}
