package vn.sdu.student.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import vn.sdu.student.adapters.persistence.StudentRepository;
import vn.sdu.student.domain.Student.Status;

@RestController
final class StudentController {
    private final StudentRepository repository;
    private final String issuer;

    StudentController(StudentRepository repository, @Value("${SDU_STUDENT_ISSUER}") String issuer) {
        this.repository = repository;
        this.issuer = issuer;
    }

    @GetMapping("/api/v1/me")
    Mono<Profile> me(@AuthenticationPrincipal Jwt principal, ServerWebExchange exchange) {
        validateGet(exchange);
        return query(() -> repository.findByIdentity(issuer, principal.getSubject())
                .map(student -> new Profile(student.id(), student.code(), student.fullName(), student.email(),
                        student.status(), student.version())).orElseThrow(StudentController::notFound));
    }

    @GetMapping(StudentRequestFilter.SUBJECT_PATH)
    Mono<Identity> identity(ServerWebExchange exchange) {
        String requestedIssuer = validateGet(exchange, "issuer");
        String subject = exchange.getAttribute(StudentRequestFilter.SUBJECT);
        if (subject == null || requestedIssuer.isEmpty() || requestedIssuer.length() > 500) {
            throw invalid();
        }
        if (!issuer.equals(requestedIssuer)) {
            throw notFound();
        }
        return query(() -> repository.findByIdentity(issuer, subject)
                .map(student -> new Identity(student.id(), student.issuer(), student.subject()))
                .orElseThrow(StudentController::notFound));
    }

    @GetMapping("/internal/v1/students/{id}/eligibility")
    Mono<Eligibility> eligibility(@PathVariable("id") String id, ServerWebExchange exchange) {
        validateGet(exchange);
        var studentId = StudentHttp.uuid(id);
        return query(() -> repository.eligibility(studentId)
                .map(snapshot -> new Eligibility(snapshot.id(), snapshot.status(), snapshot.status() == Status.ACTIVE,
                        snapshot.version(), snapshot.checkedAt().toInstant()))
                .orElseThrow(StudentController::notFound));
    }

    @GetMapping("/internal/v1/students")
    Mono<Cohort> cohort(ServerWebExchange exchange) {
        if (!"ACTIVE".equals(validateGet(exchange, "status"))) {
            throw invalid();
        }
        return query(() -> {
            var snapshot = repository.activeCohort();
            var students = snapshot.studentIds().stream().map(CohortStudent::new).toList();
            return new Cohort(UUID.randomUUID(), snapshot.asOf().toInstant(), students.size(), students);
        });
    }

    @ExceptionHandler(StudentHttp.Failure.class)
    Mono<Void> businessError(StudentHttp.Failure failure, ServerWebExchange exchange) {
        return StudentHttp.error(exchange, failure.status, failure.code);
    }

    @ExceptionHandler(DataAccessException.class)
    Mono<Void> databaseError(ServerWebExchange exchange) {
        return StudentHttp.error(exchange, HttpStatus.SERVICE_UNAVAILABLE, "STUDENT_SERVICE_UNAVAILABLE");
    }

    private static String validateGet(ServerWebExchange exchange, String... required) {
        var query = exchange.getRequest().getQueryParams();
        var headers = exchange.getRequest().getHeaders();
        if (headers.getContentLength() > 0 || headers.containsHeader(HttpHeaders.TRANSFER_ENCODING)
                || query.size() != required.length) {
            throw invalid();
        }
        if (required.length == 0) {
            return null;
        }
        var values = query.get(required[0]);
        if (values == null || values.size() != 1 || values.getFirst() == null) {
            throw invalid();
        }
        return values.getFirst();
    }

    private static StudentHttp.Failure invalid() {
        return new StudentHttp.Failure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
    }

    private static StudentHttp.Failure notFound() {
        return new StudentHttp.Failure(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND");
    }

    private static <T> Mono<T> query(Supplier<T> query) {
        return Mono.fromSupplier(query).subscribeOn(Schedulers.boundedElastic());
    }

    private record Profile(UUID studentId, String studentCode, String fullName, String email,
                           Status status, long version) {}
    private record Identity(UUID studentId, String issuer, String subject) {}
    private record Eligibility(UUID studentId, Status status, boolean eligible, long statusVersion, Instant checkedAt) {}
    private record Cohort(UUID cohortId, Instant asOf, int totalStudents, List<CohortStudent> students) {}
    private record CohortStudent(UUID studentId) {}
}
