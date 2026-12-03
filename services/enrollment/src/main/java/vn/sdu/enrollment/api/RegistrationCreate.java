package vn.sdu.enrollment.api;

import java.util.List;
import java.util.UUID;
import vn.sdu.enrollment.application.RegistrationValidation.Failure;

public record RegistrationCreate(UUID sectionId) {
    public static RegistrationCreate parse(byte[] content) {
        try {
            var body = EnrollmentHttp.readObject(content);
            if (body.size() != 1 || !body.path("sectionId").isString()) throw Failure.INVALID_REQUEST.reject();
            return new RegistrationCreate(EnrollmentHttp.uuid(body.path("sectionId").asString()));
        } catch (vn.sdu.enrollment.application.TermOpenService.Rejected invalid) {
            throw Failure.INVALID_REQUEST.reject();
        }
    }

    public static String requireKey(List<String> values) {
        if (values == null || values.isEmpty()) throw Failure.MISSING_IDEMPOTENCY_KEY.reject();
        if (values.size() != 1 || !values.getFirst().matches("[A-Za-z0-9_.:-]{1,128}")) {
            throw Failure.INVALID_REQUEST.reject();
        }
        return values.getFirst();
    }
}
