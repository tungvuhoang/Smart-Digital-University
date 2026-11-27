package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SeedManifestTest {
    private static final Path REALM = Path.of(System.getProperty("sdu.repository.root"),
            "infra/keycloak/sdu-realm.json");

    @Test
    void uniqueIdentities() throws Exception {
        var fixtures = students();
        assertEquals(101, fixtures.size());
        assertEquals(101, fixtures.stream().map(StudentFixture::username).distinct().count());
        assertEquals(101, fixtures.stream().map(StudentFixture::subject).distinct().count());
        assertEquals(101, fixtures.stream().map(StudentFixture::studentId).distinct().count());
        assertEquals(100, fixtures.stream().filter(item -> item.status().equals("ACTIVE")).count());
        assertEquals(1, fixtures.stream().filter(item -> item.status().equals("INACTIVE")).count());
        assertEquals(UUID.fromString("11000000-0000-4000-8000-000000000001"),
                fixtures.stream().filter(item -> item.username().equals("sdu-test-student"))
                        .findFirst().orElseThrow().subject());
    }

    static List<StudentFixture> students() throws Exception {
        var realm = new JsonMapper().readTree(Files.readString(REALM));
        assertEquals("sdu", realm.required("realm").asString());
        return realm.required("users").valueStream()
                .filter(user -> user.required("realmRoles").valueStream().anyMatch(role -> role.asString().equals("STUDENT")))
                .map(user -> {
                    assertTrue(user.required("enabled").asBoolean());
                    var attributes = user.required("attributes");
                    return new StudentFixture(user.required("username").asString(),
                            UUID.fromString(user.required("id").asString()),
                            UUID.fromString(attributes.required("sdu.fixture.studentId").required(0).asString()),
                            attributes.required("sdu.fixture.status").required(0).asString());
                }).toList();
    }

    record StudentFixture(String username, UUID subject, UUID studentId, String status) {}
}
