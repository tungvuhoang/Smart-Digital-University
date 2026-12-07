package vn.sdu.infrastructure;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.testcontainers.containers.PostgreSQLContainer;

final class AccountingSimulatorFixture implements AutoCloseable {
    static final String NAMESPACE = "urn:sdu:legacy:accounting:v1";
    static final String SOAP = "http://schemas.xmlsoap.org/soap/envelope/";
    static final String USER = "integration-accounting";
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final Pattern PORT = Pattern.compile("Tomcat started on port (\\d+)");
    private final Path directory;
    private final BillingSchemaDatabase database;
    private final Path password;
    private PostgreSQLContainer<?> postgres;
    private Process simulator;
    private URI endpoint;

    AccountingSimulatorFixture(Path directory) throws Exception {
        this.directory = Files.createDirectories(directory);
        database = new BillingSchemaDatabase(directory);
        password = directory.resolve("soap-password");
        Files.writeString(password, UUID.randomUUID().toString());
    }

    void startDatabase() throws Exception {
        postgres = database.postgres();
        postgres.start();
    }

    void launch(int port) throws Exception {
        var jar = ROOT.resolve("external/legacy-accounting-soap/target/legacy-accounting-soap-0.1.0-SNAPSHOT.jar");
        if (!Files.isRegularFile(jar)) throw new AssertionError("Simulator executable JAR has not been built");
        var log = directory.resolve("simulator.log");
        var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var command = new ProcessBuilder(java, "-Xmx192m", "-jar", jar.toString(), "--server.port=" + port)
                .redirectErrorStream(true).redirectOutput(log.toFile());
        command.environment().putAll(Map.of(
                "SDU_ACCOUNTING_JDBC_URL", "jdbc:postgresql://%s:%d/legacy_accounting_db"
                        .formatted(postgres.getHost(), postgres.getMappedPort(5432)),
                "SDU_ACCOUNTING_MIGRATION_PASSWORD_FILE", directory.resolve("legacy_accounting_migration").toString(),
                "SDU_ACCOUNTING_DB_PASSWORD_FILE", directory.resolve("legacy_accounting_runtime").toString(),
                "SDU_ACCOUNTING_SOAP_USER", USER,
                "SDU_ACCOUNTING_SOAP_PASSWORD_FILE", password.toString(),
                "SDU_ACCOUNTING_BIND_ADDRESS", "127.0.0.1"));
        simulator = command.start();
        BillingInboxFixture.await("standalone Accounting simulator startup", () -> {
            String output = Files.readString(log);
            if (!simulator.isAlive()) throw new AssertionError(output);
            var matcher = PORT.matcher(output);
            if (!output.contains("Started AccountingApplication") || !matcher.find()) return false;
            endpoint = URI.create("http://127.0.0.1:" + matcher.group(1) + "/ws/accounting");
            return true;
        });
    }

    URI endpoint() {
        return endpoint;
    }

    Path passwordFile() {
        return password;
    }

    Connection connect(String role) throws Exception {
        return database.connect(postgres, "legacy_accounting_db", role);
    }

    HttpRequest request(String action, String body, boolean authorized) throws Exception {
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(15))
                .header("Content-Type", "text/xml; charset=UTF-8")
                .header("SOAPAction", "\"" + NAMESPACE + "/" + action + "\"")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (authorized) {
            String credentials = USER + ":" + Files.readString(password);
            request.header("Authorization", "Basic " +
                    Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
        }
        return request.build();
    }

    HttpResponse<String> send(String action, String body) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request(action, body, true), HttpResponse.BodyHandlers.ofString());
        }
    }

    static String envelope(String body) {
        return "<s:Envelope xmlns:s=\"" + SOAP + "\"><s:Body>" + body + "</s:Body></s:Envelope>";
    }

    static String payment(UUID paymentId, UUID invoiceId, long amount, String paidAt) {
        return envelope("""
                <SubmitPayment xmlns="%s">
                  <paymentId>%s</paymentId><invoiceId>%s</invoiceId>
                  <amountVnd>%d</amountVnd><paidAt>%s</paidAt>
                </SubmitPayment>
                """.formatted(NAMESPACE, paymentId, invoiceId, amount, paidAt));
    }

    static String status(UUID paymentId) {
        return envelope("<GetPaymentStatus xmlns=\"" + NAMESPACE + "\"><paymentId>" + paymentId
                + "</paymentId></GetPaymentStatus>");
    }

    void stop() throws Exception {
        if (simulator == null) return;
        simulator.destroy();
        if (!simulator.waitFor(10, TimeUnit.SECONDS)) {
            simulator.destroyForcibly();
            if (!simulator.waitFor(5, TimeUnit.SECONDS)) throw new AssertionError("Simulator did not stop");
        }
        simulator = null;
    }

    @Override
    public void close() throws Exception {
        try {
            stop();
        } finally {
            if (postgres != null) postgres.stop();
        }
    }
}
