package vn.sdu.student.adapters.seed;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.student.adapters.persistence.StudentDataSource;
import vn.sdu.student.adapters.persistence.StudentRepository;
import vn.sdu.student.application.StudentSeed;
import vn.sdu.student.application.StudentSeed.Actor;
import vn.sdu.student.application.StudentSeed.Profile;
import vn.sdu.student.domain.Student.Status;

public final class StudentSeedCommand {
    private static final System.Logger LOGGER = System.getLogger(StudentSeedCommand.class.getName());
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private final StudentSeed seed;
    private final String issuer;

    public StudentSeedCommand(StudentSeed seed, String issuer) {
        this.seed = seed;
        this.issuer = issuer;
    }

    public int load(Path manifest, UUID correlationId) throws IOException {
        var realm = JSON.readTree(Files.readString(manifest));
        if (!"sdu".equals(realm.required("realm").asString()) || !realm.required("users").isArray()) {
            throw new IllegalArgumentException("Invalid SDU seed manifest");
        }
        var profiles = realm.required("users").valueStream()
                .filter(user -> user.required("realmRoles").valueStream()
                        .anyMatch(role -> "STUDENT".equals(role.asString())))
                .map(this::profile).toList();
        int changed = 0;
        for (var profile : profiles) {
            if (seed.apply(profile, correlationId)) {
                changed++;
            }
        }
        return changed;
    }

    private Profile profile(JsonNode user) {
        var attributes = user.required("attributes");
        var id = UUID.fromString(attributes.required("sdu.fixture.studentId").required(0).asString());
        var subject = user.required("id").asString();
        var status = Status.valueOf(attributes.required("sdu.fixture.status").required(0).asString());
        var fullName = user.required("firstName").asString() + " " + user.required("lastName").asString();
        return new Profile(id, issuer, subject, user.required("username").asString(), fullName,
                user.required("email").asString(), status);
    }

    public static void main(String[] arguments) {
        var correlationId = UUID.randomUUID();
        try {
            if (arguments.length != 1) {
                throw new IllegalArgumentException("Expected one SDU manifest path");
            }
            var dataSource = StudentDataSource.runtime(environment("SDU_STUDENT_JDBC_URL"),
                    Path.of(environment("SDU_STUDENT_DB_PASSWORD_FILE")));
            var repository = new StudentRepository(new JdbcTemplate(dataSource));
            var actor = new Actor(environment("SDU_STUDENT_SEED_ACTOR_ISSUER"),
                    environment("SDU_STUDENT_SEED_ACTOR_SUBJECT"));
            var seed = new StudentSeed(repository, new JdbcTransactionManager(dataSource), actor);
            var command = new StudentSeedCommand(seed, environment("SDU_STUDENT_ISSUER"));
            var changed = command.load(Path.of(arguments[0]), correlationId);
            LOGGER.log(System.Logger.Level.INFO, "operation=student_seed correlationId={0} changed={1}",
                    correlationId, changed);
        } catch (IOException | RuntimeException failure) {
            LOGGER.log(System.Logger.Level.ERROR, "operation=student_seed correlationId={0} result=FAILED type={1}",
                    correlationId, failure.getClass().getSimpleName());
            System.exit(1);
        }
    }

    private static String environment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing configuration " + name);
        }
        return value;
    }
}
