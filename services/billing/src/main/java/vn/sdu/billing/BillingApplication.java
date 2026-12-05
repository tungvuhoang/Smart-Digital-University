package vn.sdu.billing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TimeZone;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import vn.sdu.billing.adapters.messaging.PaymentRecordedOutbox;
import vn.sdu.billing.adapters.persistence.FeePolicyRepository;
import vn.sdu.billing.adapters.persistence.BillingInboxRepository;
import vn.sdu.billing.adapters.persistence.FinalizationRepository;
import vn.sdu.billing.adapters.persistence.PaymentRepository;
import vn.sdu.billing.application.FeePolicyCommands;
import vn.sdu.billing.application.FinalizationRequests;
import vn.sdu.billing.application.PaymentCommands;

@SpringBootApplication
public class BillingApplication {
    public static void main(String[] arguments) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(BillingApplication.class, arguments);
    }

    @Bean
    DriverManagerDataSource billingDataSource(@Value("${SDU_BILLING_JDBC_URL}") String jdbcUrl,
                                               @Value("${SDU_BILLING_DB_PASSWORD_FILE}") Path passwordFile)
            throws IOException {
        var dataSource = new DriverManagerDataSource(jdbcUrl, "billing_runtime", Files.readString(passwordFile).strip());
        dataSource.setDriverClassName("org.postgresql.Driver");
        return dataSource;
    }

    @Bean
    FeePolicyCommands feePolicyCommands(DriverManagerDataSource dataSource) {
        return new FeePolicyCommands(new FeePolicyRepository(new JdbcTemplate(dataSource)),
                new JdbcTransactionManager(dataSource));
    }

    @Bean
    FinalizationRequests finalizationRequests(DriverManagerDataSource dataSource) {
        var jdbc = new JdbcTemplate(dataSource);
        return new FinalizationRequests(new FinalizationRepository(jdbc), new BillingInboxRepository(jdbc),
                new FeePolicyRepository(jdbc), new JdbcTransactionManager(dataSource));
    }

    @Bean
    PaymentCommands paymentCommands(DriverManagerDataSource dataSource) {
        var jdbc = new JdbcTemplate(dataSource);
        return new PaymentCommands(new PaymentRepository(jdbc), new PaymentRecordedOutbox(jdbc),
                new FeePolicyRepository(jdbc), new JdbcTransactionManager(dataSource));
    }
}
