package vn.sdu.infrastructure;

import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebFoundationBrowserIT {
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root")).toAbsolutePath().normalize();

    @TempDir Path directory;

    @Test
    void realBrowserUsesKeycloakGatewayAndStudentBackend() throws Exception {
        int port;
        try (var socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        String webOrigin = "https://localhost:" + port;
        try (var foundation = new FoundationCompose(directory, null, true, false, webOrigin)) {
            foundation.upS1();
            Path key = directory.resolve("web-key.pem");
            Path cert = directory.resolve("web-cert.pem");
            exportTls(directory, key, cert);
            Path evidence = ROOT.resolve("logs/s4-batch-4/targeted/t083-browser");
            Files.createDirectories(evidence);
            Process web = process("dev", directory.resolve("vite.log"), webOrigin, foundation, key, cert, evidence,
                    "--host", "localhost", "--port", String.valueOf(port), "--strictPort");
            try {
                boolean ready = false;
                for (int i = 0; i < 40; i++) {
                    var check = new ProcessBuilder("curl", "--silent", "--insecure", "--output", "NUL",
                            "--write-out", "%{http_code}", webOrigin).start();
                    String result = new String(check.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                    check.waitFor(3, TimeUnit.SECONDS);
                    if ("200".equals(result)) { ready = true; break; }
                    Thread.sleep(500);
                }
                assertTrue(ready, "Vite HTTPS did not start; inspect temporary vite.log");
                Process browser = process("browser", evidence.resolve("playwright.log"), webOrigin, foundation,
                        key, cert, evidence, "run", "test:browser", "--", "browser/foundation.spec.ts", "--workers=1");
                assertTrue(browser.waitFor(100, TimeUnit.SECONDS), "Playwright timed out");
                assertEquals(0, browser.exitValue(), "Playwright failed; inspect logs/s4-batch-4/targeted/t083-browser/playwright.log");
                String report = Files.readString(evidence.resolve("playwright.xml"));
                assertTrue(report.contains("tests=\"3\""));
                assertTrue(report.contains("failures=\"0\""));
                assertTrue(report.contains("skipped=\"0\""));
            } finally {
                web.destroy();
                if (!web.waitFor(5, TimeUnit.SECONDS)) web.destroyForcibly();
            }
        }
    }

    private Process process(String name, Path output, String webOrigin, FoundationCompose foundation, Path key,
                            Path cert, Path evidence, String... args) throws Exception {
        var command = new java.util.ArrayList<String>();
        if (name.equals("dev")) {
            command.add("node"); command.add("node_modules/vite/bin/vite.js");
        } else {
            command.add("cmd"); command.add("/c"); command.add("npm.cmd");
        }
        command.addAll(java.util.List.of(args));
        var builder = new ProcessBuilder(command).directory(ROOT.resolve("apps/web").toFile())
                .redirectErrorStream(true).redirectOutput(output.toFile());
        var env = builder.environment();
        env.put("VITE_OIDC_ISSUER", foundation.issuer());
        env.put("VITE_API_BASE_URL", foundation.origin());
        env.put("SDU_WEB_TLS_KEY", key.toString());
        env.put("SDU_WEB_TLS_CERT", cert.toString());
        env.put("SDU_BROWSER_BASE_URL", webOrigin);
        env.put("SDU_BROWSER_GATEWAY_URL", foundation.origin());
        env.put("SDU_BROWSER_CREDENTIAL_DIR", directory.resolve("migration").toString());
        env.put("SDU_BROWSER_SCREENSHOT_DIR", evidence.toString());
        env.put("SDU_BROWSER_REPORT", evidence.resolve("playwright.xml").toString());
        return builder.start();
    }

    private static void exportTls(Path directory, Path key, Path cert) throws Exception {
        char[] password = Files.readString(directory.resolve("runtime/KC_HTTPS_KEY_STORE_PASSWORD")).toCharArray();
        var store = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(directory.resolve("tls/https.p12"))) { store.load(input, password); }
        var privateKey = (PrivateKey) store.getKey("sdu", password);
        Certificate certificate = store.getCertificate("sdu");
        Files.writeString(key, pem("PRIVATE KEY", privateKey.getEncoded()));
        Files.writeString(cert, pem("CERTIFICATE", certificate.getEncoded()));
    }

    private static String pem(String label, byte[] bytes) {
        return "-----BEGIN " + label + "-----\n" + Base64.getMimeEncoder(64, new byte[]{'\n'})
                .encodeToString(bytes) + "\n-----END " + label + "-----\n";
    }
}
