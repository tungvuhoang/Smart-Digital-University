package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionPolicyTest {
    private static final Set<String> MODULES = Set.of(
            "apps/gateway", "services/student", "services/catalog", "services/enrollment",
            "services/billing", "services/analytics", "integrations/camel-esb",
            "external/legacy-accounting-soap", "tests/infrastructure");
    private static final Path ROOT = Path.of(System.getProperty("sdu.repository.root"));
    private static final String PINNED_VERSION = "[0-9]+(?:\\.[0-9]+)+(?:[.-][A-Za-z0-9.]+)?";

    @Test
    void noFloatingVersions() throws Exception {
        Document rootPom = readPom(ROOT.resolve("pom.xml"));
        NodeList moduleNodes = nodes(rootPom, "/project/modules/module");
        Set<String> modules = new HashSet<>();
        for (int i = 0; i < moduleNodes.getLength(); i++) {
            modules.add(moduleNodes.item(i).getTextContent());
        }
        assertEquals(MODULES, modules);

        var properties = new HashMap<String, String>();
        NodeList propertyNodes = nodes(rootPom, "/project/properties/*");
        for (int i = 0; i < propertyNodes.getLength(); i++) {
            var property = propertyNodes.item(i);
            properties.put(property.getNodeName(), property.getTextContent().trim());
        }

        verifyVersions("root", rootPom, properties);
        for (String module : modules) {
            verifyVersions(module, readPom(ROOT.resolve(module).resolve("pom.xml")), properties);
        }

        Properties images = new Properties();
        try (var reader = Files.newBufferedReader(ROOT.resolve("infra/images.lock.env"))) {
            images.load(reader);
        }
        assertEquals(Set.of("POSTGRES_IMAGE", "RABBITMQ_IMAGE", "KEYCLOAK_IMAGE",
                "JAVA_RUNTIME_IMAGE", "TESTCONTAINERS_RYUK_IMAGE"), images.stringPropertyNames());
        for (String name : images.stringPropertyNames()) {
            assertTrue(images.getProperty(name).matches(
                    "[a-z0-9./_-]+:[0-9][A-Za-z0-9._-]+@sha256:[0-9a-f]{64}"), name);
        }
    }

    private static void verifyVersions(String module, Document pom,
                                       java.util.Map<String, String> properties) throws Exception {
        NodeList versions = nodes(pom, "//dependency/version | //plugin/version | //parent/version");
        for (int i = 0; i < versions.getLength(); i++) {
            String version = versions.item(i).getTextContent().trim();
            if (version.startsWith("${") && version.endsWith("}")) {
                version = properties.get(version.substring(2, version.length() - 1));
            }
            assertNotNull(version, module);
            assertTrue(version.matches(PINNED_VERSION) && !version.contains("LATEST")
                    && !version.contains("RELEASE"), module + ": " + version);
        }
    }

    private static Document readPom(Path path) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(path.toFile());
    }

    private static NodeList nodes(Document pom, String selector) throws Exception {
        return (NodeList) XPathFactory.newInstance().newXPath()
                .evaluate(selector, pom, XPathConstants.NODESET);
    }
}
