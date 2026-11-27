package vn.sdu.student.adapters.persistence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

public final class StudentDataSource {
    private StudentDataSource() {}

    public static DriverManagerDataSource runtime(String jdbcUrl, Path passwordFile) throws IOException {
        var dataSource = new DriverManagerDataSource(jdbcUrl, "student_runtime", Files.readString(passwordFile).strip());
        dataSource.setDriverClassName("org.postgresql.Driver");
        return dataSource;
    }
}
