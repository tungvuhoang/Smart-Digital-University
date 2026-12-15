package vn.sdu.catalog.api;

import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import vn.sdu.catalog.adapters.persistence.CatalogRepository.Page;
import vn.sdu.catalog.adapters.persistence.CatalogRepository.TermOption;
import vn.sdu.catalog.api.CatalogAdminController.SectionResponse;
import vn.sdu.catalog.api.CatalogAdminController.TermResponse;
import vn.sdu.catalog.api.CatalogAdminController.CourseResponse;
import vn.sdu.catalog.application.CatalogFailure;
import vn.sdu.catalog.application.CatalogReads;
import vn.sdu.catalog.application.CatalogReads.RegistrationStatus;

@RestController
@RequestMapping(path = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
class CatalogReadController {
    private final CatalogReads reads;

    CatalogReadController(CatalogReads reads) {
        this.reads = reads;
    }

    @GetMapping("/terms")
    Mono<Page<TermResponse>> terms(@RequestParam(name = "page", required = false) String page,
                                   @RequestParam(name = "size", required = false) String size,
                                   Authentication caller) {
        long index = integer(page, 0, 0, 9_007_199_254_740_991L);
        int limit = (int) integer(size, 20, 1, 100);
        return Mono.fromSupplier(() -> reads.terms(academicAdmin(caller), index, limit)
                .map(CatalogAdminController::termBody)).subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/admin/courses")
    Mono<Page<CourseResponse>> courses(@RequestParam(name = "page", required = false) String page,
                                       @RequestParam(name = "size", required = false) String size) {
        long index = integer(page, 0, 0, 9_007_199_254_740_991L);
        int limit = (int) integer(size, 20, 1, 100);
        return Mono.fromSupplier(() -> reads.courses(index, limit).map(course ->
                new CourseResponse(course.id(), course.code(), course.name(), course.defaultCredits(), course.version())))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/admin/term-options")
    Mono<Page<TermOption>> termOptions(@RequestParam(name = "page", required = false) String page,
                                       @RequestParam(name = "size", required = false) String size,
                                       Authentication caller) {
        long index = integer(page, 0, 0, 9_007_199_254_740_991L);
        int limit = (int) integer(size, 20, 1, 100);
        boolean finance = caller.getAuthorities().stream().anyMatch(role -> "FINANCE_ADMIN".equals(role.getAuthority()));
        return Mono.fromSupplier(() -> reads.termOptions(finance, index, limit)).subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/sections")
    Mono<Page<SectionResponse>> sections(@RequestParam("termId") String termId,
                                         @RequestParam(name = "page", required = false) String page,
                                         @RequestParam(name = "size", required = false) String size,
                                         Authentication caller) {
        UUID term = CatalogHttp.uuid(termId);
        long index = integer(page, 0, 0, 9_007_199_254_740_991L);
        int limit = (int) integer(size, 20, 1, 100);
        return Mono.fromSupplier(() -> reads.sections(term, academicAdmin(caller), index, limit)
                .map(section -> CatalogAdminController.sectionBody(section.section(), section.slots(), section.status())))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/admin/terms/{id}/registration-status")
    Mono<RegistrationStatus> registrationStatus(@PathVariable("id") String id, ServerWebExchange exchange) {
        UUID term = CatalogHttp.uuid(id);
        UUID correlation = CatalogHttp.correlationId(exchange);
        return Mono.fromSupplier(() -> reads.registrationStatus(term, correlation)).subscribeOn(Schedulers.boundedElastic());
    }

    private static boolean academicAdmin(Authentication caller) {
        return caller.getAuthorities().stream().anyMatch(role -> "ACADEMIC_ADMIN".equals(role.getAuthority()));
    }

    private static long integer(String raw, int fallback, long min, long max) {
        if (raw == null) return fallback;
        try {
            long value = Long.parseLong(raw);
            if (value >= min && value <= max) return value;
        } catch (NumberFormatException invalid) {
            throw CatalogFailure.INVALID_REQUEST.rejection();
        }
        throw CatalogFailure.INVALID_REQUEST.rejection();
    }

    @ExceptionHandler(CatalogFailure.Rejected.class)
    ResponseEntity<CatalogHttp.Error> rejected(CatalogFailure.Rejected failure, ServerWebExchange exchange) {
        var status = HttpStatus.valueOf(failure.status());
        return ResponseEntity.status(status).body(CatalogHttp.error(exchange, status, failure.code()));
    }

    @ExceptionHandler(ServerWebInputException.class)
    ResponseEntity<CatalogHttp.Error> invalidRequest(ServerWebExchange exchange) {
        return rejected(CatalogFailure.INVALID_REQUEST.rejection(), exchange);
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<CatalogHttp.Error> unavailable(ServerWebExchange exchange) {
        return rejected(CatalogFailure.DEPENDENCY_UNAVAILABLE.rejection(), exchange);
    }
}
