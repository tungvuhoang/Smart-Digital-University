package vn.sdu.student;

import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.TimeZone;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
import vn.sdu.student.adapters.persistence.StudentRepository;
import vn.sdu.student.adapters.seed.StudentSeedCommand;

@SpringBootApplication
public class StudentApplication {
    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        if (args.length > 0 && "seed".equals(args[0])) {
            StudentSeedCommand.main(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        if (args.length == 1 && !args[0].startsWith("-")) {
            StudentSeedCommand.main(args);
            return;
        }
        SpringApplication.run(StudentApplication.class, args);
    }

    @Bean(destroyMethod = "close")
    HikariDataSource studentDataSource(@Value("${SDU_STUDENT_JDBC_URL}") String url,
            @Value("${SDU_STUDENT_DB_PASSWORD_FILE}") Path passwordFile, MeterRegistry metrics) throws IOException {
        var pool = new HikariDataSource();
        pool.setPoolName("student-runtime");
        pool.setJdbcUrl(url);
        pool.setUsername("student_runtime");
        pool.setPassword(Files.readString(passwordFile).strip());
        pool.setMaximumPoolSize(12);
        pool.setConnectionTimeout(1_000);
        pool.setValidationTimeout(500);
        pool.setMetricRegistry(metrics);
        return pool;
    }

    @Bean
    StudentRepository studentRepository(DataSource dataSource) {
        return new StudentRepository(new JdbcTemplate(dataSource));
    }
}
