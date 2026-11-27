package vn.sdu.infrastructure;

import org.testcontainers.utility.DockerImageName;

final class LockedImages {
    private LockedImages() {
    }

    static DockerImageName postgres() {
        return DockerImageName.parse(System.getProperty("sdu.postgres.image"))
                .asCompatibleSubstituteFor("postgres");
    }

    static DockerImageName rabbitmq() {
        return DockerImageName.parse(System.getProperty("sdu.rabbitmq.image"))
                .asCompatibleSubstituteFor("rabbitmq");
    }
}
