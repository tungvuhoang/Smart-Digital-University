package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.flywaydb.core.Flyway;

/** Runs the pinned Flyway in the isolated Compose bootstrap container. */
public final class S1Flyway {
    private S1Flyway() {}

    public static void main(String[] arguments) throws Exception {
        boolean validateOnly = arguments.length == 2 && "validate".equals(arguments[1]);
        if ((arguments.length != 1 && !validateOnly) || !Set.of("student", "catalog", "enrollment", "billing",
                "analytics", "integration", "legacy_accounting").contains(arguments[0])) {
            throw new IllegalArgumentException("Expected a supported database owner and optional validate mode");
        }
        String owner = arguments[0];
        var flyway = Flyway.configure().dataSource("jdbc:postgresql://postgres:5432/" + owner + "_db", owner + "_migration",
                        Files.readString(Path.of("/s1-migration-password")).strip())
                .locations("filesystem:/s1-migrations").load();
        if (!validateOnly) flyway.migrate();
        flyway.validate();
    }
}
