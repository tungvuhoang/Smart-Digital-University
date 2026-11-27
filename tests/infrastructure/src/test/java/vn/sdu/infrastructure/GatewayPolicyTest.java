package vn.sdu.infrastructure;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.FileSystemResource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayPolicyTest {
    @Test
    void noMutationRetry() throws Exception {
        Path config = Path.of(System.getProperty("sdu.repository.root"), "apps/gateway/src/main/resources");
        var sources = new YamlPropertySourceLoader().load("foundation",
                new FileSystemResource(config.resolve("application-foundation.yaml")));
        for (var source : sources) {
            var keys = ((org.springframework.core.env.EnumerablePropertySource<?>) source).getPropertyNames();
            for (String key : keys) {
                Object value = source.getProperty(key);
                assertFalse(value instanceof String text && text.matches("(?i)^\\s*retry(?:\\s*=.*)?$"));
            }
        }
        assertTrue(sources.stream().noneMatch(source ->
                source.containsProperty("spring.cloud.gateway.server.webflux.default-filters[0]")));
    }
}
