package vn.sdu.student.domain;

import java.util.UUID;

public record Student(UUID id, String issuer, String subject, String code, String fullName,
                      String email, Status status, long version) {
    public enum Status {
        ACTIVE, INACTIVE
    }
}
