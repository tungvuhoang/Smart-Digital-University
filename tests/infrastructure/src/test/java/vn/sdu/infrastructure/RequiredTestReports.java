package vn.sdu.infrastructure;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

public final class RequiredTestReports {
    private RequiredTestReports() {
    }

    public static void main(String[] args) throws Exception {
        Path module = Path.of(args[0]);
        requireSuites(module, "Test", "surefire-reports");
        if (args.length == 1) {
            requireSuites(module, "IT", "failsafe-reports");
        }
    }

    static void requireSuites(Path module, String suffix, String reportDirectory) throws Exception {
        Path sources = module.resolve("src/test/java");
        Path reports = module.resolve("target").resolve(reportDirectory);
        try (var files = Files.walk(sources)) {
            var suites = files.filter(path -> path.getFileName().toString().endsWith(suffix + ".java")).toList();
            if (suites.isEmpty()) {
                throw new IllegalStateException("No required " + suffix + " suites under " + sources);
            }
            for (Path suite : suites) {
                String name = sources.relativize(suite).toString().replace('\\', '/').replace('/', '.');
                requirePassed(reports.resolve("TEST-" + name.replaceFirst("\\.java$", ".xml")));
            }
        }
        try (var files = Files.list(reports)) {
            for (Path report : files.filter(path -> path.getFileName().toString().startsWith("TEST-"))
                    .filter(path -> path.getFileName().toString().endsWith(".xml")).toList()) {
                requirePassed(report);
            }
        }
    }

    static Element requirePassed(Path report) throws Exception {
        var parser = DocumentBuilderFactory.newInstance();
        parser.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        parser.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        parser.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        try (var input = Files.newInputStream(report)) {
            var suite = parser.newDocumentBuilder().parse(input).getDocumentElement();
            if (!suite.getTagName().equals("testsuite") || Integer.parseInt(suite.getAttribute("tests")) <= 0
                    || Integer.parseInt(suite.getAttribute("skipped")) != 0
                    || Integer.parseInt(suite.getAttribute("failures")) != 0
                    || Integer.parseInt(suite.getAttribute("errors")) != 0) {
                throw new IllegalStateException("Required suite must run and pass every test: " + report);
            }
            return suite;
        }
    }
}
