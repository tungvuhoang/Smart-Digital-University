package vn.sdu.infrastructure;

import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.BillingGatewayIT.*;

class WebSystemBrowserIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root")).toAbsolutePath().normalize();
    @TempDir Path directory;

    @Test
    void systemJourneyUsesRealKeycloakGatewayAndIntegration() throws Exception {
        int port;
        try (var socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        String webOrigin = "https://localhost:" + port;
        try (var stack = new FoundationCompose(directory, null, true, true, webOrigin)) {
            stack.upS3();
            var term = openTerm(stack, stack.academicAdminToken(), 35);
            register(stack, term, stack.studentToken());
            BillingInboxFixture.await("Integration task persisted", () -> !stack.ownerSql("integration",
                    "SELECT task_id FROM integration_tasks ORDER BY updated_at DESC LIMIT 1").isBlank());
            String taskId = stack.ownerSql("integration",
                    "SELECT task_id FROM integration_tasks ORDER BY updated_at DESC LIMIT 1");
            String[] target = stack.ownerSql("integration", "SELECT target || '|' || resource_key FROM integration_tasks "
                    + "WHERE task_id='" + taskId + "'").split("\\|", 2);
            Path key = directory.resolve("web-key.pem");
            Path cert = directory.resolve("web-cert.pem");
            exportTls(key, cert);
            Path evidence = ROOT.resolve("logs/s4-batch-6/t087-browser");
            Files.createDirectories(evidence);
            Process web = launch(evidence.resolve("vite.log"), stack, webOrigin, key, cert, evidence, taskId, target, true);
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
                        taskId, target, false);
                assertTrue(browser.waitFor(210, TimeUnit.SECONDS), "System Playwright timed out");
                assertEquals(0, browser.exitValue(), "System Playwright failed; inspect Batch 6 browser log");
                String report = Files.readString(evidence.resolve("playwright.xml"));
                assertTrue(report.contains("tests=\"2\""));
                assertTrue(report.contains("failures=\"0\""));
                assertTrue(report.contains("skipped=\"0\""));
                assertEquals("1", stack.ownerSql("integration", "SELECT count(*) FROM integration_audit "
                        + "WHERE action='INTEGRATION_RECONCILE_SCHEDULED' AND outcome='SUCCESS' "
                        + "AND reason='Verified browser reconciliation request'"));
            } finally {
                web.destroy();
                if (!web.waitFor(5, TimeUnit.SECONDS)) web.destroyForcibly();
            }
        }
    }

    private Process launch(Path output, FoundationCompose stack, String webOrigin, Path key, Path cert,
                           Path evidence, String taskId, String[] target, boolean dev) throws Exception {
        var command = new ArrayList<String>();
        if (dev) command.addAll(List.of("node", "node_modules/vite/bin/vite.js", "--host", "localhost", "--port",
                webOrigin.substring(webOrigin.lastIndexOf(':') + 1), "--strictPort"));
        else command.addAll(List.of("cmd", "/c", "npm.cmd", "run", "test:browser", "--",
                "browser/system.spec.ts", "--workers=1"));
        var builder = new ProcessBuilder(command).directory(ROOT.resolve("apps/web").toFile())
                .redirectErrorStream(true).redirectOutput(output.toFile());
        var env = builder.environment();
        env.put("VITE_OIDC_ISSUER", stack.issuer()); env.put("VITE_API_BASE_URL", stack.origin());
        env.put("SDU_WEB_TLS_KEY", key.toString()); env.put("SDU_WEB_TLS_CERT", cert.toString());
        env.put("SDU_BROWSER_BASE_URL", webOrigin); env.put("SDU_BROWSER_GATEWAY_URL", stack.origin());
        env.put("SDU_BROWSER_CREDENTIAL_DIR", directory.resolve("migration").toString());
        env.put("SDU_BROWSER_SCREENSHOT_DIR", evidence.toString());
        env.put("SDU_BROWSER_REPORT", evidence.resolve("playwright.xml").toString());
        env.put("SDU_BROWSER_INTEGRATION_TASK_ID", taskId);
        env.put("SDU_BROWSER_INTEGRATION_TARGET", target[0]);
        env.put("SDU_BROWSER_INTEGRATION_RESOURCE_KEY", target[1]);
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
