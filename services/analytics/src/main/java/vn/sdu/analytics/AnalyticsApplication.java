package vn.sdu.analytics;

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
import vn.sdu.analytics.adapters.messaging.AnalyticsArchiveVerifier;

@SpringBootApplication
public class AnalyticsApplication {
    public static void main(String[] arguments) throws IOException {
        if (arguments.length > 0 && ("verify-archive".equals(arguments[0]) || "replay-archive".equals(arguments[0]))) {
            AnalyticsArchiveVerifier.run(arguments);
            return;
        }
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(AnalyticsApplication.class, arguments);
    }

    @Bean
    DriverManagerDataSource analyticsDataSource(@Value("${SDU_ANALYTICS_JDBC_URL}") String url,
                                                @Value("${SDU_ANALYTICS_DB_PASSWORD_FILE}") Path passwordFile)
            throws IOException {
        var source = new DriverManagerDataSource(url, "analytics_runtime", Files.readString(passwordFile).strip());
        source.setDriverClassName("org.postgresql.Driver");
        return source;
    }

    @Bean
    JdbcTemplate analyticsJdbc(DriverManagerDataSource source) {
        return new JdbcTemplate(source);
    }

    @Bean
    JdbcTransactionManager analyticsTransactions(DriverManagerDataSource source) {
        return new JdbcTransactionManager(source);
    }
}
