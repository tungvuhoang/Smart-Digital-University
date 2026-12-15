package vn.sdu.infrastructure;

import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingGatewayIT.*;

class WebAnalyticsBrowserIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root")).toAbsolutePath().normalize();
    private static final JsonMapper JSON = new JsonMapper();
    @TempDir Path directory;

    @Test
    void analyticsBrowserReadsRealMessagingProjectionWithAT141AndExactMoney() throws Exception {
        int port;
        try (var socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        String webOrigin = "https://localhost:" + port;
        try (var stack = new FoundationCompose(directory, null, true, false, webOrigin, true)) {
            stack.upAnalytics();
            stack.upS1();
            stack.prepareBrokerProbe();
            String academic = stack.academicAdminToken();
            var term = openTerm(stack, academic, 90);
            Instant future = Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.SECONDS);
            String unobserved = expectJson(stack.request("POST", "/api/v1/admin/terms", academic, """
                    {"code":"%s","name":"Unobserved analytics term","registrationOpenAt":"%s",
                     "registrationCloseAt":"%s","paymentDueAt":"%s"}
                    """.formatted(UUID.randomUUID(), future, future.plusSeconds(3600), future.plusSeconds(7200)),
                    Map.of()), 201).required("termId").asString();
            BillingInboxFixture.await("Analytics observes opened term", () -> "1".equals(stack.ownerSql("analytics",
                    "SELECT count(*) FROM term_projection WHERE term_id='" + term.id() + "'")));
            var failed = IntegrationProjectionIT.state(AnalyticsInboxIT.event("integration-status-changed-v1"),
                    4, 1, "FAILED", "IDEMPOTENCY_CONFLICT");
            failed.withObject("/data").put("termId", term.id());
            var success = IntegrationProjectionIT.state(failed, 5, 1, "SUCCESS", null);
            publish(stack, "university.integration.status-changed.v1", failed);
            publish(stack, "university.integration.status-changed.v1", success);
            BillingInboxFixture.await("AT-141 resolved alert", () -> "1".equals(stack.ownerSql("analytics",
                    "SELECT count(*) FROM alerts WHERE rule_code='INTEGRATION_FAILURE' AND status='RESOLVED'")));
            var stale = failed.deepCopy().put("eventId", UUID.randomUUID().toString());
            publish(stack, "university.integration.status-changed.v1", stale);
            BillingInboxFixture.await("AT-141 stale receipt", () -> "IGNORED_STALE".equals(stack.ownerSql("analytics",
                    "SELECT outcome FROM inbox_events WHERE event_id='" + stale.required("eventId").asString() + "'")));
            stack.ownerSql("analytics", """
                    INSERT INTO analytics_baseline(cut_at,inventory_digest,actor,audit_reference,topology,reconciliation)
                    VALUES(statement_timestamp(),repeat('a',64),'browser-fixture','AT-141',
                    '{"fixture":true}','{"fixture":true}');
                    UPDATE analytics_operational_sample SET observed_at=statement_timestamp(), valid=true,
                        ready_depth=0,unacked_depth=0,last_verified_empty_at=statement_timestamp();
                    """);
            Path key = directory.resolve("web-key.pem"); Path cert = directory.resolve("web-cert.pem");
            exportTls(key, cert);
            Path evidence = ROOT.resolve("logs/s4-batch-6/t088-browser");
            Files.createDirectories(evidence);
            Process web = launch(evidence.resolve("vite.log"), stack, webOrigin, key, cert, evidence,
                    term.id(), unobserved, true, null);
            try {
                boolean ready = false;
                for (int i = 0; i < 40; i++) {
                    var probe = new ProcessBuilder("curl", "--silent", "--insecure", "--output", "NUL",
                            "--write-out", "%{http_code}", webOrigin).start();
                    String result = new String(probe.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                    probe.waitFor(3, TimeUnit.SECONDS);
                    if ("200".equals(result)) { ready = true; break; }
                    Thread.sleep(500);
                }
                assertTrue(ready, "Vite HTTPS did not start");
                browser(stack, webOrigin, key, cert, evidence, term.id(), unobserved, "analytics-fresh.spec.ts", 4);
                stack.ownerSql("analytics", "INSERT INTO analytics_recovery_gap(reason_code) "
                        + "VALUES ('BINDINGS_MISMATCH')");
                browser(stack, webOrigin, key, cert, evidence, term.id(), unobserved, "analytics-stale.spec.ts", 1);
                awaitClosed(stack, term, academic);
                String closure = stack.ownerSql("enrollment", "SELECT closure_id FROM enrollment_terms WHERE term_id='" + term.id() + "'");
                String policy = stack.ownerSql("billing", "SELECT fee_policy_id FROM term_fee_policies WHERE term_id='" + term.id() + "'");
                invoice(stack, term.id(), closure, policy, 24);
                invoice(stack, term.id(), closure, policy, 1);
                BillingInboxFixture.await("D-08 exact amount", () -> "9382499223688525".equals(stack.ownerSql("analytics",
                        "SELECT sum(amount_vnd)::text FROM invoice_projection WHERE term_id='" + term.id() + "'")));
                stack.ownerSql("analytics", "UPDATE analytics_operational_sample SET observed_at=statement_timestamp(), "
                        + "last_verified_empty_at=statement_timestamp(), ready_depth=0, unacked_depth=0");
                browser(stack, webOrigin, key, cert, evidence, term.id(), unobserved, "analytics-finance.spec.ts", 1);
            } finally {
                web.destroy(); if (!web.waitFor(5, TimeUnit.SECONDS)) web.destroyForcibly();
            }
        }
    }

    private static void invoice(FoundationCompose stack, String term, String closure, String policy, int credits)
            throws Exception {
        var event = AnalyticsInboxIT.event("invoice-issued-v1").put("eventId", UUID.randomUUID().toString())
                .put("aggregateId", UUID.randomUUID().toString());
        String issuedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        event.put("occurredAt", issuedAt);
        event.withObject("/data").put("invoiceId", event.required("aggregateId").asString())
                .put("studentId", UUID.randomUUID().toString()).put("termId", term).put("closureId", closure)
                .put("feePolicyId", policy).put("dueAt", Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.SECONDS).toString())
                .put("issuedAt", issuedAt).put("totalCredits", credits)
                .put("amountVnd", Math.multiplyExact(375299968947541L, credits));
        publish(stack, "university.billing.invoice-issued.v1", event);
    }

    private static void publish(FoundationCompose stack, String route, ObjectNode event)
            throws Exception {
        var publication = JSON.createObjectNode().put("routing_key", route).put("payload", event.toString())
                .put("payload_encoding", "string");
        publication.putObject("properties").put("delivery_mode", 2).put("content_type", "application/json")
                .put("content_encoding", "UTF-8").put("type", event.required("eventType").asString())
                .put("message_id", event.required("eventId").asString())
                .put("correlation_id", event.required("correlationId").asString());
        assertTrue(JSON.readTree(stack.brokerPost("/api/exchanges/sdu/sdu.domain.events.v1/publish",
                publication.toString())).required("routed").asBoolean());
    }

    private void browser(FoundationCompose stack, String webOrigin, Path key, Path cert, Path evidence,
                         String term, String unobserved, String spec, int tests) throws Exception {
        Process browser = launch(evidence.resolve(spec + ".log"), stack, webOrigin, key, cert, evidence,
                term, unobserved, false, spec);
        assertTrue(browser.waitFor(180, TimeUnit.SECONDS), spec + " timed out");
        assertEquals(0, browser.exitValue(), spec + " failed; inspect Batch 6 browser log");
        String report = Files.readString(evidence.resolve(spec + ".xml"));
        assertTrue(report.contains("tests=\"" + tests + "\""));
        assertTrue(report.contains("failures=\"0\""));
        assertTrue(report.contains("skipped=\"0\""));
    }

    private Process launch(Path output, FoundationCompose stack, String webOrigin, Path key, Path cert,
                           Path evidence, String term, String unobserved, boolean dev, String spec) throws Exception {
        var command = new ArrayList<String>();
        if (dev) command.addAll(List.of("node", "node_modules/vite/bin/vite.js", "--host", "localhost", "--port",
                webOrigin.substring(webOrigin.lastIndexOf(':') + 1), "--strictPort"));
        else command.addAll(List.of("cmd", "/c", "npm.cmd", "run", "test:browser", "--",
                "browser/" + spec, "--workers=1"));
        var builder = new ProcessBuilder(command).directory(ROOT.resolve("apps/web").toFile())
                .redirectErrorStream(true).redirectOutput(output.toFile());
        var env = builder.environment();
        env.put("VITE_OIDC_ISSUER", stack.issuer()); env.put("VITE_API_BASE_URL", stack.origin());
        env.put("SDU_WEB_TLS_KEY", key.toString()); env.put("SDU_WEB_TLS_CERT", cert.toString());
        env.put("SDU_BROWSER_BASE_URL", webOrigin); env.put("SDU_BROWSER_GATEWAY_URL", stack.origin());
        env.put("SDU_BROWSER_CREDENTIAL_DIR", directory.resolve("migration").toString());
        env.put("SDU_BROWSER_SCREENSHOT_DIR", evidence.toString());
        env.put("SDU_BROWSER_REPORT", evidence.resolve((spec == null ? "none" : spec) + ".xml").toString());
        env.put("SDU_BROWSER_ANALYTICS_TERM_ID", term); env.put("SDU_BROWSER_UNOBSERVED_TERM_ID", unobserved);
        return builder.start();
    }

    private void exportTls(Path key, Path cert) throws Exception {
        char[] password = Files.readString(directory.resolve("runtime/KC_HTTPS_KEY_STORE_PASSWORD")).toCharArray();
        var store = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(directory.resolve("tls/https.p12"))) { store.load(input, password); }
        var privateKey = (PrivateKey) store.getKey("sdu", password);
        Files.writeString(key, pem("PRIVATE KEY", privateKey.getEncoded()));
        Files.writeString(cert, pem("CERTIFICATE", store.getCertificate("sdu").getEncoded()));
    }
    private static String pem(String label, byte[] bytes) {
        return "-----BEGIN " + label + "-----\n" + Base64.getMimeEncoder(64, new byte[]{'\n'})
                .encodeToString(bytes) + "\n-----END " + label + "-----\n";
    }
}
