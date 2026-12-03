package vn.sdu.catalog.api;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.JsonNode;
import vn.sdu.catalog.application.CatalogFailure;
import vn.sdu.catalog.application.CatalogDraftCommands.Actor;
import vn.sdu.catalog.application.CatalogOpenTerm;

@RestController
@ConditionalOnProperty(name = "SDU_CATALOG_ENROLLMENT_BASE_URL")
final class CatalogTermOpenController {
    private final CatalogOpenTerm command;

    CatalogTermOpenController(CatalogOpenTerm command) {
        this.command = command;
    }

    @PostMapping(path = "/api/v1/admin/terms/{id}/open", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<JsonNode> open(@PathVariable("id") String id, @RequestBody(required = false) byte[] body,
                        @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return Mono.fromSupplier(() -> command.open(CatalogHttp.uuid(id), body,
                new Actor(jwt.getClaimAsString("iss"), jwt.getSubject(), CatalogHttp.correlationId(exchange))))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @PostMapping(path = "/api/v1/admin/terms/{id}/close", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<JsonNode> close(@PathVariable("id") String id, @RequestBody(required = false) byte[] body,
                         @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return Mono.fromSupplier(() -> command.close(CatalogHttp.uuid(id), body,
                new Actor(jwt.getClaimAsString("iss"), jwt.getSubject(), CatalogHttp.correlationId(exchange))))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @ExceptionHandler(CatalogFailure.Rejected.class)
    ResponseEntity<CatalogHttp.Error> rejected(CatalogFailure.Rejected failure, ServerWebExchange exchange) {
        var status = HttpStatus.valueOf(failure.status());
        return ResponseEntity.status(status).body(CatalogHttp.error(exchange, status, failure.code()));
    }

    @ExceptionHandler({ServerWebInputException.class, DataBufferLimitException.class})
    ResponseEntity<CatalogHttp.Error> badRequest(RuntimeException error, ServerWebExchange exchange) {
        boolean oversized = error instanceof DataBufferLimitException || error.getCause() instanceof DataBufferLimitException;
        return rejected((oversized ? CatalogFailure.REQUEST_TOO_LARGE : CatalogFailure.INVALID_REQUEST).rejection(), exchange);
    }
}
