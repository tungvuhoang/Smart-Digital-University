package vn.sdu.student;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.TimeZone;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import vn.sdu.student.adapters.persistence.StudentDataSource;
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

    @Bean
    DriverManagerDataSource studentDataSource(@Value("${SDU_STUDENT_JDBC_URL}") String url,
            @Value("${SDU_STUDENT_DB_PASSWORD_FILE}") Path passwordFile) throws IOException {
        return StudentDataSource.runtime(url, passwordFile);
    }

    @Bean
    StudentRepository studentRepository(DriverManagerDataSource dataSource) {
        return new StudentRepository(new JdbcTemplate(dataSource));
    }
}
