package vn.sdu.catalog.api;

import java.net.URI;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import vn.sdu.catalog.application.CatalogDraftCommands;
import vn.sdu.catalog.application.CatalogDraftCommands.PrepareAccepted;
import vn.sdu.catalog.application.CatalogDraftCommands.Actor;
import vn.sdu.catalog.application.CatalogDraftCommands.SectionDetail;
import vn.sdu.catalog.application.CatalogFailure;
import vn.sdu.catalog.domain.CatalogRecords.Course;
import vn.sdu.catalog.domain.CatalogRecords.Section;
import vn.sdu.catalog.domain.CatalogRecords.Slot;
import vn.sdu.catalog.domain.CatalogRecords.Term;

@RestController
@RequestMapping(path = "/api/v1/admin", produces = MediaType.APPLICATION_JSON_VALUE)
class CatalogAdminController {
    private static final DateTimeFormatter WEEKLY_TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);
    private final CatalogDraftCommands commands;

    CatalogAdminController(CatalogDraftCommands commands) {
        this.commands = commands;
    }

    @PostMapping(path = "/terms", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<TermResponse>> createTerm(@RequestBody(required = false) byte[] body,
                                                    @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return run(() -> term(HttpStatus.CREATED, commands.createTerm(body, actor(jwt, exchange))));
    }

    @PatchMapping(path = "/terms/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<TermResponse>> patchTerm(@PathVariable("id") String id,
                                                    @RequestBody(required = false) byte[] body,
                                                    @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return run(() -> term(HttpStatus.OK, commands.patchTerm(CatalogHttp.uuid(id),
                exchange.getRequest().getHeaders().get(HttpHeaders.IF_MATCH), body, actor(jwt, exchange))));
    }

    @PostMapping(path = "/courses", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<CourseResponse>> createCourse(@RequestBody(required = false) byte[] body,
                                                        @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return run(() -> course(HttpStatus.CREATED, commands.createCourse(body, actor(jwt, exchange))));
    }

    @PatchMapping(path = "/courses/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<CourseResponse>> patchCourse(@PathVariable("id") String id,
                                                        @RequestBody(required = false) byte[] body,
                                                        @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return run(() -> course(HttpStatus.OK, commands.patchCourse(CatalogHttp.uuid(id),
                exchange.getRequest().getHeaders().get(HttpHeaders.IF_MATCH), body, actor(jwt, exchange))));
    }

    @PostMapping(path = "/sections", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<SectionResponse>> createSection(@RequestBody(required = false) byte[] body,
            @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return run(() -> section(HttpStatus.CREATED, commands.createSection(body, actor(jwt, exchange))));
    }

    @PatchMapping(path = "/sections/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<SectionResponse>> patchSection(@PathVariable("id") String id,
            @RequestBody(required = false) byte[] body, @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return run(() -> section(HttpStatus.OK, commands.patchSection(CatalogHttp.uuid(id),
                exchange.getRequest().getHeaders().get(HttpHeaders.IF_MATCH), body, actor(jwt, exchange))));
    }

    @PostMapping(path = "/sections/{id}/publish", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<SectionResponse>> publishSection(@PathVariable("id") String id,
            @RequestBody(required = false) byte[] body, @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return run(() -> section(HttpStatus.OK, commands.publishSection(CatalogHttp.uuid(id), body, actor(jwt, exchange))));
    }

    @PostMapping(path = "/terms/{id}/prepare", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<PrepareAccepted>> prepareTerm(@PathVariable("id") String id,
            @RequestBody(required = false) byte[] body, @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return run(() -> {
            var accepted = commands.prepareTerm(CatalogHttp.uuid(id), body, actor(jwt, exchange));
            return ResponseEntity.accepted()
                    .location(URI.create("/api/v1/admin/terms/" + accepted.termId() + "/registration-status"))
                    .body(accepted);
        });
    }

    @ExceptionHandler(CatalogFailure.Rejected.class)
    ResponseEntity<CatalogHttp.Error> rejected(CatalogFailure.Rejected failure, ServerWebExchange exchange) {
        var status = HttpStatus.valueOf(failure.status());
        return ResponseEntity.status(status).body(CatalogHttp.error(exchange, status, failure.code()));
    }

    @ExceptionHandler({ServerWebInputException.class, DataBufferLimitException.class})
    ResponseEntity<CatalogHttp.Error> requestError(RuntimeException failure, ServerWebExchange exchange) {
        boolean oversized = failure instanceof DataBufferLimitException
                || failure.getCause() instanceof DataBufferLimitException;
        return rejected((oversized ? CatalogFailure.REQUEST_TOO_LARGE : CatalogFailure.INVALID_REQUEST).rejection(),
                exchange);
    }

    private static Actor actor(Jwt token, ServerWebExchange exchange) {
        return new Actor(token.getClaimAsString("iss"), token.getSubject(), CatalogHttp.correlationId(exchange));
    }

    private static ResponseEntity<TermResponse> term(HttpStatus status, Term term) {
        return ResponseEntity.status(status).eTag(etag(term.version())).body(termBody(term));
    }

    static TermResponse termBody(Term term) {
        return new TermResponse(term.id(), term.code(), term.name(), term.openAt().toInstant(),
                term.closeAt().toInstant(), term.paymentDueAt().toInstant(), term.preparationStatus(),
                term.registrationStatus(), term.version());
    }

    private static ResponseEntity<CourseResponse> course(HttpStatus status, Course course) {
        return ResponseEntity.status(status).eTag(etag(course.version()))
                .body(new CourseResponse(course.id(), course.code(), course.name(), course.defaultCredits(), course.version()));
    }

    private static ResponseEntity<SectionResponse> section(HttpStatus status, SectionDetail detail) {
        var section = detail.section();
        return ResponseEntity.status(status).eTag(etag(section.version()))
                .body(sectionBody(section, detail.slots(), section.publicationStatus()));
    }

    static SectionResponse sectionBody(Section section, List<Slot> schedule, String status) {
        var slots = schedule.stream().map(slot -> new SlotResponse(slot.dayOfWeek(),
                slot.startTime().format(WEEKLY_TIME), slot.endTime().format(WEEKLY_TIME))).toList();
        return new SectionResponse(
                section.id(), section.termId(), section.courseId(), section.code(), section.courseCodeSnapshot(),
                section.courseNameSnapshot(), section.credits(), section.capacity(), slots,
                status, section.version());
    }

    private static String etag(long version) {
        return "\"" + version + "\"";
    }

    private static <T> Mono<T> run(Supplier<T> operation) {
        return Mono.fromSupplier(operation).subscribeOn(Schedulers.boundedElastic());
    }

    record TermResponse(UUID termId, String code, String name, Instant registrationOpenAt,
                        Instant registrationCloseAt, Instant paymentDueAt, String preparationStatus,
                        String registrationStatus, long version) {}

    record CourseResponse(UUID courseId, String code, String name, int defaultCredits, long version) {}

    record SectionResponse(UUID sectionId, UUID termId, UUID courseId, String sectionCode, String courseCode,
                           String courseName, int credits, int capacity, List<SlotResponse> scheduleSlots,
                           String status, long version) {}

    record SlotResponse(int dayOfWeek, String startTime, String endTime) {}
}
