package vn.sdu.infrastructure;

import org.apache.camel.CamelContext;
import org.apache.cxf.BusFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformCompatibilityTest {
    @Test
    void springBootCloudCamelAndCxfStartTogether() {
        try (var context = new SpringApplicationBuilder(VerificationConfiguration.class)
                .web(WebApplicationType.REACTIVE)
                .properties("server.address=127.0.0.1", "server.port=0",
                        "spring.main.banner-mode=off")
                .run()) {
            assertTrue(context.containsBean("compositeCompatibilityVerifier"));
            assertTrue(context.getBean(CamelContext.class).getStatus().isStarted());

            var bus = BusFactory.newInstance().createBus();
            try {
                assertNotNull(bus.getExtension(org.apache.cxf.transport.DestinationFactoryManager.class));
            } finally {
                bus.shutdown(true);
            }
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class VerificationConfiguration {
    }
}
