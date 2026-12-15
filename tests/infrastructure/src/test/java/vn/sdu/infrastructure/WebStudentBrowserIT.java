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
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingGatewayIT.*;

class WebStudentBrowserIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root")).toAbsolutePath().normalize();
    @TempDir Path directory;

    @Test
    void studentJourneyAcrossRealServices() throws Exception {
        int port;
        try (var socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        String webOrigin = "https://localhost:" + port;
        try (var stack = new FoundationCompose(directory, null, true, true, webOrigin)) {
            stack.upS3();
            String academic = stack.academicAdminToken();
            String finance = stack.financeAdminToken();
            String student = stack.studentToken();
            var active = openStudentTerm(stack, academic);
            var paidTerm = openTerm(stack, academic, 45);
            String priorRegistration = register(stack, paidTerm, student);
            awaitClosed(stack, paidTerm, academic);
            expectJson(stack.request("POST", paidTerm.path() + "/finalize-invoices", finance, "{}", Map.of()), 202);
            await(() -> "SUCCESS".equals(expectJson(stack.request("GET", paidTerm.path() + "/finalization-status",
                    finance, null, Map.of()), 200).required("status").asString()), "Billing finalization");
            var invoicePage = expectJson(stack.request("GET", paidTerm.studentInvoices(), student, null, Map.of()), 200);
            String invoice = invoicePage.required("items").required(0).required("invoiceId").asString();
            assertEquals("ISSUED", invoicePage.at("/items/0/status").asString());
            expectJson(stack.request("POST", "/api/v1/invoices/" + invoice + "/simulate-payment", finance, "{}",
                    Map.of("Idempotency-Key", UUID.randomUUID().toString())), 201);

            Path key = directory.resolve("web-key.pem");
            Path cert = directory.resolve("web-cert.pem");
            exportTls(key, cert);
            Path evidence = ROOT.resolve("logs/s4-batch-4/targeted/t084-browser");
            Files.createDirectories(evidence);
            Process web = launch(directory.resolve("vite.log"), stack, webOrigin, key, cert, evidence, active,
                    invoice, priorRegistration, true);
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
                Process browser = launch(evidence.resolve("playwright.log"), stack, webOrigin, key, cert, evidence,
                        active, invoice, priorRegistration, false);
                assertTrue(browser.waitFor(180, TimeUnit.SECONDS), "Student Playwright timed out");
                assertEquals(0, browser.exitValue(), "Student Playwright failed; inspect logs/s4-batch-4/targeted/t084-browser/playwright.log");
                String report = Files.readString(evidence.resolve("playwright.xml"));
                assertTrue(report.contains("tests=\"2\""));
                assertTrue(report.contains("failures=\"0\""));
                assertTrue(report.contains("skipped=\"0\""));
            } finally {
                web.destroy();
                if (!web.waitFor(5, TimeUnit.SECONDS)) web.destroyForcibly();
            }
        }
    }

    private StudentTerm openStudentTerm(FoundationCompose stack, String academic) throws Exception {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String term = expectJson(stack.request("POST", "/api/v1/admin/terms", academic, """
                {"code":"%s","name":"Kỳ đăng ký sinh viên","registrationOpenAt":"%s",
                 "registrationCloseAt":"%s","paymentDueAt":"%s"}
                """.formatted(UUID.randomUUID(), now.minusSeconds(30), now.plusSeconds(3600),
                now.plusSeconds(7200)), Map.of()), 201).required("termId").asString();
        var sections = new ArrayList<String>();
        for (int i = 0; i < 6; i++) {
            String course = expectJson(stack.request("POST", "/api/v1/admin/courses", academic, """
                    {"code":"%s","name":"Môn kiểm thử %d","defaultCredits":6}
                    """.formatted(UUID.randomUUID(), i + 1), Map.of()), 201).required("courseId").asString();
            int day = i == 0 || i == 4 ? 1 : i + 1;
            String start = i == 4 ? "09:00:00" : "08:00:00";
            String end = i == 4 ? "11:00:00" : "10:00:00";
            String section = expectJson(stack.request("POST", "/api/v1/admin/sections", academic, """
                    {"termId":"%s","courseId":"%s","sectionCode":"S%d","capacity":%d,"credits":6,
                     "scheduleSlots":[{"dayOfWeek":%d,"startTime":"%s","endTime":"%s"}]}
                    """.formatted(term, course, i + 1, i == 0 ? 1 : 30, day, start, end), Map.of()), 201)
                    .required("sectionId").asString();
            expectJson(stack.request("POST", "/api/v1/admin/sections/" + section + "/publish", academic,
                    "{}", Map.of()), 200);
            sections.add(section);
        }
        expectJson(stack.request("POST", "/api/v1/admin/terms/" + term + "/prepare", academic, "{}", Map.of()), 202);
        await(() -> "READY".equals(expectJson(stack.request("GET", "/api/v1/admin/terms/" + term +
                "/registration-status", academic, null, Map.of()), 200).required("registrationStatus").asString()),
                "Student term READY");
        expectJson(stack.request("POST", "/api/v1/admin/terms/" + term + "/open", academic, "{}", Map.of()), 200);
        return new StudentTerm(term, sections);
    }

    private interface Check { boolean done() throws Exception; }
    private static void await(Check check, String label) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(75);
        while (System.nanoTime() < deadline) { if (check.done()) return; Thread.sleep(250); }
        fail("Timed out: " + label);
    }

    private Process launch(Path output, FoundationCompose stack, String webOrigin, Path key, Path cert,
                           Path evidence, StudentTerm active, String invoice, String priorRegistration,
                           boolean dev) throws Exception {
        var command = new ArrayList<String>();
        if (dev) {
            command.addAll(List.of("node", "node_modules/vite/bin/vite.js", "--host", "localhost", "--port",
                    webOrigin.substring(webOrigin.lastIndexOf(':') + 1), "--strictPort"));
        } else {
            command.addAll(List.of("cmd", "/c", "npm.cmd", "run", "test:browser", "--",
                    "browser/student.spec.ts", "--workers=1"));
        }
        var builder = new ProcessBuilder(command).directory(ROOT.resolve("apps/web").toFile())
                .redirectErrorStream(true).redirectOutput(output.toFile());
        var env = builder.environment();
        env.put("VITE_OIDC_ISSUER", stack.issuer());
        env.put("VITE_API_BASE_URL", stack.origin());
        env.put("SDU_WEB_TLS_KEY", key.toString()); env.put("SDU_WEB_TLS_CERT", cert.toString());
        env.put("SDU_BROWSER_BASE_URL", webOrigin); env.put("SDU_BROWSER_GATEWAY_URL", stack.origin());
        env.put("SDU_BROWSER_CREDENTIAL_DIR", directory.resolve("migration").toString());
        env.put("SDU_BROWSER_SCREENSHOT_DIR", evidence.toString());
        env.put("SDU_BROWSER_REPORT", evidence.resolve("playwright.xml").toString());
        env.put("SDU_BROWSER_TERM_ID", active.id());
        env.put("SDU_BROWSER_SECTIONS", String.join(",", active.sections()));
        env.put("SDU_BROWSER_PAID_INVOICE_ID", invoice);
        env.put("SDU_BROWSER_PRIOR_REGISTRATION_ID", priorRegistration);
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
    private record StudentTerm(String id, List<String> sections) {}
}
