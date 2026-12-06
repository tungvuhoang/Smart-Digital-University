package vn.sdu.integration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TimeZone;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;

@SpringBootApplication
public class IntegrationApplication {
    public static void main(String[] arguments) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(IntegrationApplication.class, arguments);
    }

    @Bean
    DataSource integrationDataSource(@Value("${SDU_INTEGRATION_JDBC_URL}") String url,
                                     @Value("${SDU_INTEGRATION_DB_PASSWORD_FILE}") Path passwordFile)
            throws IOException {
        var dataSource = new DriverManagerDataSource(url, "integration_runtime",
                Files.readString(passwordFile).strip());
        dataSource.setDriverClassName("org.postgresql.Driver");
        return dataSource;
    }

    @Bean
    JdbcTemplate integrationJdbc(DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean
    JdbcTransactionManager integrationTransactions(DataSource dataSource) {
        return new JdbcTransactionManager(dataSource);
    }
}
