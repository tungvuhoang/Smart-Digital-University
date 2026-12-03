package vn.sdu.enrollment.api;

import java.time.OffsetDateTime;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import vn.sdu.enrollment.adapters.http.StudentClient;
import vn.sdu.enrollment.adapters.persistence.EnrollmentReadRepository.Ownership;
import vn.sdu.enrollment.adapters.persistence.EnrollmentReadRepository.RegistrationPage;
import vn.sdu.enrollment.api.TermOpenController.Lifecycle;
import vn.sdu.enrollment.application.EnrollmentReads;
import vn.sdu.enrollment.application.EnrollmentReads.Availability;
import vn.sdu.enrollment.application.EnrollmentReads.FinalSnapshot;
import vn.sdu.enrollment.application.RegistrationDeadline;
import vn.sdu.enrollment.application.RegistrationValidation;
import vn.sdu.enrollment.application.TermOpenService.Rejected;

@RestController
final class EnrollmentReadController {
    private final EnrollmentReads reads;
    private final ObjectProvider<StudentClient> student;

    EnrollmentReadController(EnrollmentReads reads, ObjectProvider<StudentClient> student) {
        this.reads = reads;
        this.student = student;
    }

    @GetMapping("/api/v1/sections/{id}/availability")
    Mono<Availability> availability(@PathVariable("id") String id) {
        var section = EnrollmentHttp.uuid(id);
        return Mono.fromSupplier(() -> reads.availability(section)).subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/api/v1/registrations/me")
    Mono<RegistrationPage> list(@RequestParam(name = "termId", required = false) String termId,
                                @RequestParam(name = "status", required = false) String status,
                                @RequestParam(name = "page", required = false) String page,
                                @RequestParam(name = "size", required = false) String size,
                                @AuthenticationPrincipal Jwt caller, ServerWebExchange exchange) {
        var term = termId == null ? null : EnrollmentHttp.uuid(termId);
        long index = integer(page, 0, 9_007_199_254_740_991L);
        int limit = (int) integer(size, 20, 100);
        EnrollmentReads.requireSize(limit);
        if (status != null && !"ACTIVE".equals(status) && !"CANCELLED".equals(status)) {
            throw new Rejected(400, "INVALID_REQUEST");
        }
        var correlation = EnrollmentHttp.correlation(exchange);
        var deadline = RegistrationDeadline.start();
        return Mono.fromSupplier(() -> {
            var client = student.getIfAvailable();
            if (client == null) throw RegistrationValidation.Failure.STUDENT_SERVICE_UNAVAILABLE.reject();
            return reads.list(client.resolveIdentity(caller, correlation, deadline), term, status, index, limit);
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/internal/v1/terms/{id}/registration-status")
    Mono<ResponseEntity<Lifecycle>> lifecycle(@PathVariable("id") String id) {
        var termId = EnrollmentHttp.uuid(id);
        return Mono.fromSupplier(() -> {
            var progress = reads.lifecycleProgress(termId);
            var term = progress.term();
            var response = ResponseEntity.ok()
                    .header("X-Expected-Sections", Integer.toString(progress.expectedSections()))
                    .header("X-Received-Sections", Integer.toString(progress.receivedSections()))
                    .header("X-Lifecycle-Updated-At", utc(progress.updatedAt()));
            if (progress.lastErrorCode() != null) {
                response.header("X-Lifecycle-Last-Error-Code", progress.lastErrorCode());
            }
            return response.body(new Lifecycle(term.id(), term.status(), term.version(), utc(term.openAt()), utc(term.closeAt()),
                    utc(term.dueAt()), term.feePolicyId(), term.closureId(), term.registrationCount(),
                    term.snapshotHash(), utc(term.closedAt())));
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/internal/v1/terms/{termId}/registrations")
    Mono<FinalSnapshot> snapshot(@PathVariable("termId") String term,
                                 @RequestParam("closureId") String closureId,
                                 @RequestParam(name = "cursor", required = false) String cursor,
                                 @RequestParam(name = "size", required = false) String size) {
        var termId = EnrollmentHttp.uuid(term);
        var closure = EnrollmentHttp.uuid(closureId);
        int limit = (int) integer(size, 100, 100);
        return Mono.fromSupplier(() -> reads.snapshot(termId, closure, cursor, limit))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/internal/v1/registrations/{id}/ownership")
    Mono<Ownership> ownership(@PathVariable("id") String id) {
        var registration = EnrollmentHttp.uuid(id);
        return Mono.fromSupplier(() -> reads.ownership(registration)).subscribeOn(Schedulers.boundedElastic());
    }

    private static long integer(String input, long fallback, long maximum) {
        if (input == null) return fallback;
        try {
            long number = Long.parseLong(input);
            if (number >= 0 && number <= maximum) return number;
        } catch (NumberFormatException invalid) {
            throw new Rejected(400, "INVALID_REQUEST");
        }
        throw new Rejected(400, "INVALID_REQUEST");
    }

    private static String utc(OffsetDateTime timestamp) {
        return timestamp == null ? null : timestamp.toInstant().toString();
    }

    @ExceptionHandler(Rejected.class)
    ResponseEntity<EnrollmentHttp.Error> rejected(Rejected error, ServerWebExchange exchange) {
        var status = HttpStatus.valueOf(error.status());
        return ResponseEntity.status(status).body(EnrollmentHttp.error(exchange, status, error.code()));
    }

    @ExceptionHandler(RegistrationValidation.Rejected.class)
    ResponseEntity<EnrollmentHttp.Error> identityRejected(RegistrationValidation.Rejected error, ServerWebExchange exchange) {
        return rejected(new Rejected(error.failure().status(), error.failure().name()), exchange);
    }

    @ExceptionHandler(ServerWebInputException.class)
    ResponseEntity<EnrollmentHttp.Error> invalidRequest(ServerWebInputException error, ServerWebExchange exchange) {
        return rejected(new Rejected(400, "INVALID_REQUEST"), exchange);
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<EnrollmentHttp.Error> unavailable(DataAccessException error, ServerWebExchange exchange) {
        return rejected(new Rejected(503, "DEPENDENCY_UNAVAILABLE"), exchange);
    }
}
