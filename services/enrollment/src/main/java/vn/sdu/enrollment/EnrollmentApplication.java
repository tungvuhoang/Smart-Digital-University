package vn.sdu.enrollment;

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
import vn.sdu.enrollment.adapters.persistence.RegistrationJdbc;

@SpringBootApplication
public class EnrollmentApplication {
    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(EnrollmentApplication.class, args);
    }

    @Bean
    DriverManagerDataSource enrollmentDataSource(@Value("${SDU_ENROLLMENT_JDBC_URL}") String url,
            @Value("${SDU_ENROLLMENT_DB_PASSWORD_FILE}") Path secret) throws IOException {
        var dataSource = new DriverManagerDataSource(url, "enrollment_runtime", Files.readString(secret).strip());
        dataSource.setDriverClassName("org.postgresql.Driver");
        return dataSource;
    }

    @Bean
    JdbcTemplate enrollmentJdbc(DriverManagerDataSource dataSource) {
        return new RegistrationJdbc(dataSource);
    }

    @Bean
    JdbcTransactionManager enrollmentTransactions(DriverManagerDataSource dataSource) {
        return new JdbcTransactionManager(dataSource);
    }
}
