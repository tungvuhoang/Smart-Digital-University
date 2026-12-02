package vn.sdu.catalog.config;

import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.annotation.EnableScheduling;
import vn.sdu.catalog.adapters.http.BillingFeePolicyClient;
import vn.sdu.catalog.adapters.persistence.CatalogRepository;
import vn.sdu.catalog.application.PreparationWorker;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "SDU_CATALOG_PREPARATION_WORKER_ENABLED", havingValue = "true")
class PreparationWorkerConfiguration {
    @Bean
    BillingFeePolicyClient billingFeePolicyClient(@Value("${SDU_CATALOG_BILLING_BASE_URL}") String billingAddress,
            @Value("${SDU_CATALOG_ISSUER}") String issuer, @Value("${SDU_CATALOG_ISSUER_CA}") Resource issuerCa,
            @Value("${SDU_CATALOG_CLIENT_SECRET_FILE}") Path secretFile) throws Exception {
        return new BillingFeePolicyClient(billingAddress, issuer, issuerCa, Files.readString(secretFile).strip());
    }

    @Bean
    PreparationWorker preparationWorker(CatalogRepository repository, BillingFeePolicyClient billing,
            JdbcTransactionManager transactions,
            @Value("${SDU_CATALOG_PREPARATION_WORKER_ISSUER:urn:sdu:catalog}") String issuer,
            @Value("${SDU_CATALOG_PREPARATION_WORKER_SUBJECT:catalog-preparation-worker}") String subject) {
        return new PreparationWorker(repository, billing, transactions, issuer, subject);
    }
}
