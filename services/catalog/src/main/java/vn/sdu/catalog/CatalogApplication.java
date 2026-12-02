package vn.sdu.catalog;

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
import vn.sdu.catalog.adapters.persistence.CatalogRepository;
import vn.sdu.catalog.application.CatalogDraftCommands;

@SpringBootApplication
public class CatalogApplication {
    public static void main(String[] arguments) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(CatalogApplication.class, arguments);
    }

    @Bean
    DriverManagerDataSource catalogDataSource(@Value("${SDU_CATALOG_JDBC_URL}") String jdbcUrl,
                                               @Value("${SDU_CATALOG_DB_PASSWORD_FILE}") Path passwordFile)
            throws IOException {
        var dataSource = new DriverManagerDataSource(jdbcUrl, "catalog_runtime", Files.readString(passwordFile).strip());
        dataSource.setDriverClassName("org.postgresql.Driver");
        return dataSource;
    }

    @Bean
    CatalogDraftCommands catalogDraftCommands(DriverManagerDataSource dataSource) {
        return new CatalogDraftCommands(new CatalogRepository(new JdbcTemplate(dataSource)),
                new JdbcTransactionManager(dataSource));
    }
}
