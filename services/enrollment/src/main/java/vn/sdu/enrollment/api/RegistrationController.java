package vn.sdu.enrollment.api;

import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.JsonNode;
import vn.sdu.enrollment.adapters.http.StudentClient;
import vn.sdu.enrollment.application.RegistrationCommand;
import vn.sdu.enrollment.application.RegistrationCancellation;
import vn.sdu.enrollment.application.RegistrationDeadline;
import vn.sdu.enrollment.application.RegistrationIdempotency.Identity;
import vn.sdu.enrollment.application.RegistrationIdempotency.Request;
import vn.sdu.enrollment.application.RegistrationValidation.Failure;
import vn.sdu.enrollment.application.RegistrationValidation.Rejected;

@RestController
final class RegistrationController {
    private final RegistrationCommand registration;
    private final RegistrationCancellation cancellation;
    private final ObjectProvider<StudentClient> student;

    RegistrationController(RegistrationCommand registration, RegistrationCancellation cancellation,
                           ObjectProvider<StudentClient> student) {
        this.registration = registration;
        this.cancellation = cancellation;
        this.student = student;
    }

    @DeleteMapping(path = EnrollmentHttp.REGISTRATION_PATH + "/{id}")
    Mono<ResponseEntity<Void>> cancel(@PathVariable("id") String id, @RequestBody(required = false) byte[] content,
                                     @AuthenticationPrincipal Jwt caller, ServerWebExchange exchange) {
        if (content != null && content.length != 0) throw Failure.INVALID_REQUEST.reject();
        final UUID registrationId;
        try {
            registrationId = EnrollmentHttp.uuid(id);
        } catch (vn.sdu.enrollment.application.TermOpenService.Rejected invalid) {
            throw Failure.INVALID_REQUEST.reject();
        }
        var correlation = EnrollmentHttp.correlation(exchange);
        var actor = new RegistrationCancellation.Actor(caller.getClaimAsString("iss"), caller.getSubject(), correlation);
        var deadline = RegistrationDeadline.start();
        return Mono.fromSupplier(() -> {
            cancellation.cancel(registrationId, actor, () -> {
                var client = student.getIfAvailable();
                if (client == null) throw Failure.STUDENT_SERVICE_UNAVAILABLE.reject();
                return client.resolveIdentity(caller, correlation, deadline);
            });
            return ResponseEntity.noContent().<Void>build();
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @PostMapping(path = EnrollmentHttp.REGISTRATION_PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<JsonNode>> create(@RequestBody(required = false) byte[] content,
                                         @AuthenticationPrincipal Jwt caller, ServerWebExchange exchange) {
        var key = RegistrationCreate.requireKey(exchange.getRequest().getHeaders().get("Idempotency-Key"));
        var body = RegistrationCreate.parse(content);
        var request = Request.create(new Identity(caller.getClaimAsString("iss"), caller.getSubject(), "POST",
                EnrollmentHttp.REGISTRATION_PATH, key), body.sectionId());
        var correlation = EnrollmentHttp.correlation(exchange);
        RegistrationDeadline deadline = exchange.getRequiredAttribute(EnrollmentHttp.REGISTRATION_DEADLINE);
        return Mono.fromSupplier(() -> {
            var response = registration.register(request, body.sectionId(), correlation, deadline, () -> {
                var client = student.getIfAvailable();
                if (client == null) throw Failure.STUDENT_SERVICE_UNAVAILABLE.reject();
                return client.prepare(caller, correlation, deadline);
            }).response();
            var result = ResponseEntity.status(response.status());
            response.headers().forEach(result::header);
            return result.body(response.body());
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @ExceptionHandler(Rejected.class)
    ResponseEntity<EnrollmentHttp.Error> rejected(Rejected error, ServerWebExchange exchange) {
        var status = HttpStatus.valueOf(error.failure().status());
        return ResponseEntity.status(status).body(EnrollmentHttp.error(exchange, status, error.failure().name()));
    }

    @ExceptionHandler({ServerWebInputException.class, DataBufferLimitException.class})
    ResponseEntity<EnrollmentHttp.Error> invalidBody(RuntimeException error, ServerWebExchange exchange) {
        boolean oversized = error instanceof DataBufferLimitException || error.getCause() instanceof DataBufferLimitException;
        var status = oversized ? HttpStatus.PAYLOAD_TOO_LARGE : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).body(EnrollmentHttp.error(exchange, status,
                oversized ? "REQUEST_TOO_LARGE" : "INVALID_REQUEST"));
    }
}
