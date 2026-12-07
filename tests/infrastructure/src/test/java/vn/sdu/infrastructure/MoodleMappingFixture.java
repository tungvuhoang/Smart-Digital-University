package vn.sdu.infrastructure;

import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.UUID;
import org.springframework.boot.SpringApplication;
import tools.jackson.databind.json.JsonMapper;

public final class MoodleMappingFixture {
    private static final JsonMapper JSON = new JsonMapper();

    private MoodleMappingFixture() {}

    public static void main(String[] args) throws Exception {
        var application = Class.forName("vn.sdu.integration.IntegrationApplication");
        try (var context = SpringApplication.run(application, args)) {
            var serviceType = Class.forName("vn.sdu.integration.application.MoodleMappingService");
            var entityType = Class.forName("vn.sdu.integration.adapters.persistence.MoodleMappingStore$Entity");
            var service = context.getBean(serviceType);
            var put = serviceType.getMethod("put", entityType, UUID.class, long.class, Long.class,
                    String.class, String.class, UUID.class);
            var commands = Path.of(System.getenv("SDU_MOODLE_TEST_COMMANDS"));
            while (context.isActive()) {
                try (var pending = Files.list(commands)) {
                    for (var file : pending.filter(path -> path.toString().endsWith(".request")).toList()) {
                        var input = JSON.readTree(file.toFile());
                        var entity = Arrays.stream(entityType.getEnumConstants())
                                .filter(value -> value.toString().equals(input.required("entity").asString()))
                                .findFirst().orElseThrow();
                        String result;
                        try {
                            put.invoke(service, entity, UUID.fromString(input.required("id").asString()),
                                    input.required("externalId").asLong(),
                                    input.has("version") ? input.required("version").asLong() : null,
                                    "user:fixture-system-admin", input.required("reason").asString(),
                                    UUID.fromString(input.required("correlationId").asString()));
                            result = "VERIFIED";
                        } catch (InvocationTargetException failure) {
                            var cause = failure.getCause();
                            if (!(cause instanceof IllegalArgumentException)
                                    && !cause.getClass().getName().startsWith("vn.sdu.integration.")) throw failure;
                            result = cause.getMessage();
                        }
                        var temporary = file.resolveSibling(file.getFileName() + ".tmp");
                        Files.writeString(temporary, result);
                        Files.delete(file);
                        Files.move(temporary, file.resolveSibling(file.getFileName() + ".result"),
                                StandardCopyOption.ATOMIC_MOVE);
                    }
                }
                Thread.sleep(50);
            }
        }
    }
}
