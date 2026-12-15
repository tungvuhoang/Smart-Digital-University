package vn.sdu.infrastructure;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;

final class MoodleTestTarget {
    private static final String DEFAULT_PROJECT = "sdu-s3-moodle";
    private static final int DEFAULT_PORT = 18880;
    private final String project;
    private final int port;

    private MoodleTestTarget(String project, int port) {
        this.project = project;
        this.port = port;
    }

    static MoodleTestTarget configured() {
        return from(System.getenv("SDU_TEST_MOODLE_PROJECT"), System.getenv("SDU_TEST_MOODLE_PORT"));
    }

    static MoodleTestTarget from(String project, String port) {
        if (project == null && port == null) {
            return new MoodleTestTarget(DEFAULT_PROJECT, DEFAULT_PORT);
        }
        if (project == null || !project.matches("sdu-s5-[a-z0-9]+(?:-[a-z0-9]+)*")
                || port == null || !port.matches("[0-9]{4,5}")) {
            throw new IllegalArgumentException("Set both the isolated S5 Moodle project and its loopback port");
        }
        int number = Integer.parseInt(port);
        if (number < 1024 || number > 65535 || number == DEFAULT_PORT || !port.equals(Integer.toString(number))) {
            throw new IllegalArgumentException("S5 Moodle requires a distinct unprivileged loopback port");
        }
        return new MoodleTestTarget(project, number);
    }

    Path runtimeDirectory(Path root) {
        String suffix = project.equals(DEFAULT_PROJECT) ? "" : "-" + project;
        return root.resolve("infra/moodle/.env.runtime" + suffix);
    }

    URI origin() {
        return URI.create("http://127.0.0.1:" + port);
    }

    String network() {
        return project + "_frontend";
    }

    List<String> compose(Path root) {
        return List.of("docker", "compose", "-p", project, "-f", root.resolve("infra/moodle/compose.yaml").toString());
    }
}
