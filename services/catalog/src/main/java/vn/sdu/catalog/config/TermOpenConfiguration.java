package vn.sdu.catalog.config;

import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import vn.sdu.catalog.adapters.http.EnrollmentTermClient;
import vn.sdu.catalog.adapters.persistence.CatalogRepository;
import vn.sdu.catalog.application.CatalogOpenTerm;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "SDU_CATALOG_ENROLLMENT_BASE_URL")
class TermOpenConfiguration {
    @Bean
    EnrollmentTermClient enrollmentTermClient(@Value("${SDU_CATALOG_ENROLLMENT_BASE_URL}") String enrollment,
            @Value("${SDU_CATALOG_ISSUER}") String issuer, @Value("${SDU_CATALOG_ISSUER_CA}") Resource issuerCa,
            @Value("${SDU_CATALOG_CLIENT_SECRET_FILE}") Path secret) throws Exception {
        return new EnrollmentTermClient(enrollment, issuer, issuerCa, Files.readString(secret).strip());
    }

    @Bean
    CatalogOpenTerm catalogOpenTerm(CatalogRepository repository, EnrollmentTermClient enrollment) {
        return new CatalogOpenTerm(repository, enrollment);
    }
}
