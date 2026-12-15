package vn.sdu.enrollment;

import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TimeZone;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import vn.sdu.enrollment.adapters.persistence.RegistrationJdbc;

@SpringBootApplication
public class EnrollmentApplication {
    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(EnrollmentApplication.class, args);
    }

    @Bean(destroyMethod = "close")
    HikariDataSource enrollmentDataSource(@Value("${SDU_ENROLLMENT_JDBC_URL}") String url,
            @Value("${SDU_ENROLLMENT_DB_PASSWORD_FILE}") Path secret, MeterRegistry metrics) throws IOException {
        var pool = new HikariDataSource();
        pool.setPoolName("enrollment-runtime");
        pool.setJdbcUrl(url);
        pool.setUsername("enrollment_runtime");
        pool.setPassword(Files.readString(secret).strip());
        pool.setMaximumPoolSize(24);
        pool.setConnectionTimeout(1_000);
        pool.setValidationTimeout(500);
        pool.setMetricRegistry(metrics);
        return pool;
    }

    @Bean
    JdbcTemplate enrollmentJdbc(DataSource dataSource) {
        return new RegistrationJdbc(dataSource);
    }

    @Bean
    JdbcTransactionManager enrollmentTransactions(DataSource dataSource) {
        return new JdbcTransactionManager(dataSource);
    }
}
