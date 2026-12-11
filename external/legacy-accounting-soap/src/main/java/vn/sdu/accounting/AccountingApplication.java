package vn.sdu.accounting;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.TimeZone;
import javax.xml.namespace.QName;
import org.apache.cxf.Bus;
import org.apache.cxf.bus.spring.SpringBus;
import org.apache.cxf.jaxws.EndpointImpl;
import org.apache.cxf.transport.servlet.CXFServlet;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import sdu.legacy.accounting.v1.LegacyAccountingService;

@SpringBootApplication
public class AccountingApplication {
    static final String NAMESPACE = "urn:sdu:legacy:accounting:v1";

    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(AccountingApplication.class, args);
    }

    @Bean(initMethod = "migrate")
    @ConditionalOnProperty(name = "SDU_ACCOUNTING_MIGRATION_PASSWORD_FILE")
    Flyway accountingMigrations(Environment config) throws IOException {
        return Flyway.configure().dataSource(config.getRequiredProperty("SDU_ACCOUNTING_JDBC_URL"),
                        "legacy_accounting_migration", secret(config, "SDU_ACCOUNTING_MIGRATION_PASSWORD_FILE"))
                .validateMigrationNaming(true).failOnMissingLocations(true).cleanDisabled(true).load();
    }

    @Bean(destroyMethod = "close")
    HikariDataSource dataSource(Environment config, ObjectProvider<Flyway> migrations) throws IOException {
        migrations.getIfAvailable();
        var pool = new HikariDataSource();
        pool.setJdbcUrl(config.getRequiredProperty("SDU_ACCOUNTING_JDBC_URL"));
        pool.setUsername("legacy_accounting_runtime");
        pool.setPassword(secret(config, "SDU_ACCOUNTING_DB_PASSWORD_FILE"));
        pool.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        pool.setMaximumPoolSize(4);
        return pool;
    }

    @Bean(name = Bus.DEFAULT_BUS_ID, destroyMethod = "shutdown")
    SpringBus cxfBus() {
        return new SpringBus();
    }

    @Bean
    ServletRegistrationBean<CXFServlet> accountingServlet() {
        return new ServletRegistrationBean<>(new CXFServlet(), "/ws/*");
    }

    @Bean(destroyMethod = "stop")
    EndpointImpl publishedAccountingEndpoint(Bus bus, AccountingEndpoint service) throws Exception {
        var endpoint = new EndpointImpl(bus, service);
        endpoint.setWsdlLocation(LegacyAccountingService.WSDL_LOCATION.toExternalForm());
        endpoint.setServiceName(LegacyAccountingService.SERVICE);
        endpoint.setEndpointName(new QName(NAMESPACE, "LegacyAccountingSoapPort"));
        endpoint.getInInterceptors().add(new AccountingRequestValidation());
        endpoint.getProperties().put("schema-validation-enabled", "OUT");
        endpoint.publish("/accounting");
        return endpoint;
    }

    @Bean
    FilterRegistrationBean<Filter> accountingAuthentication(Environment config) throws IOException {
        String user = config.getRequiredProperty("SDU_ACCOUNTING_SOAP_USER");
        if (user.isBlank() || user.contains(":")) throw new IllegalArgumentException("Invalid Accounting SOAP user");
        byte[] expected = (user + ":" + secret(config, "SDU_ACCOUNTING_SOAP_PASSWORD_FILE"))
                .getBytes(StandardCharsets.UTF_8);
        Filter filter = (request, response, chain) -> {
            var http = (HttpServletRequest) request;
            if (authenticated(http.getHeader("Authorization"), expected)) {
                chain.doFilter(request, response);
                return;
            }
            var rejected = (HttpServletResponse) response;
            rejected.setHeader("WWW-Authenticate", "Basic realm=\"Accounting\"");
            rejected.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        };
        return new FilterRegistrationBean<>(filter, accountingServlet());
    }

    private static boolean authenticated(String header, byte[] expected) {
        if (header == null || !header.regionMatches(true, 0, "Basic ", 0, 6)) return false;
        try {
            return MessageDigest.isEqual(expected, Base64.getDecoder().decode(header.substring(6)));
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    private static String secret(Environment config, String name) throws IOException {
        String value = Files.readString(Path.of(config.getRequiredProperty(name))).stripTrailing();
        if (value.isBlank()) throw new IllegalArgumentException(name + " must contain a secret");
        return value;
    }
}
