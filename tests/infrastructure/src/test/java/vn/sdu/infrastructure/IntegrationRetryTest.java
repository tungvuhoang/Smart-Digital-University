package vn.sdu.infrastructure;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class IntegrationRetryTest {
    @Test
    void preservesApprovedDelaysJitterAndRetryAfterFloor() throws Exception {
        var artifact = Path.of(System.getProperty("sdu.repository.root"),
                "integrations/camel-esb/target/camel-esb-0.1.0-SNAPSHOT.jar.original").toUri().toURL();
        try (var loader = new URLClassLoader(new URL[]{artifact}, getClass().getClassLoader())) {
            var policy = loader.loadClass("vn.sdu.integration.application.IntegrationRetry");
            var method = policy.getMethod("delay", int.class, Duration.class, double.class);
            int[] expected = {10, 30, 90, 300, 900};
            for (int n = 0; n < expected.length; n++) {
                assertEquals(Duration.ofMillis(expected[n] * 900L), method.invoke(null, n + 1, Duration.ZERO, -0.1));
                assertEquals(Duration.ofMillis(expected[n] * 1100L), method.invoke(null, n + 1, Duration.ZERO, 0.1));
            }
            assertEquals(Duration.ofSeconds(1200), method.invoke(null, 5, Duration.ofSeconds(1200), -0.1));
            var failure = assertThrows(java.lang.reflect.InvocationTargetException.class,
                    () -> method.invoke(null, 6, Duration.ZERO, 0));
            assertInstanceOf(IllegalArgumentException.class, failure.getCause());
        }
    }
}
