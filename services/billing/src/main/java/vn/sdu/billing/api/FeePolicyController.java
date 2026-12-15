package vn.sdu.billing.api;

import java.util.function.Supplier;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import vn.sdu.billing.application.BillingFailure;
import vn.sdu.billing.application.FeePolicyCommands;
import vn.sdu.billing.application.FeePolicyCommands.Actor;
import vn.sdu.billing.domain.FeePolicy;

@RestController
final class FeePolicyController {
    private final FeePolicyCommands commands;

    FeePolicyController(FeePolicyCommands commands) {
        this.commands = commands;
    }

    @PutMapping(path = "/api/v1/admin/terms/{id}/fee-policy", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<FeePolicy>> put(@PathVariable("id") String id, @RequestBody(required = false) byte[] body,
            @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return run(() -> {
            var result = commands.put(BillingHttp.uuid(id), exchange.getRequest().getHeaders().get(HttpHeaders.IF_MATCH),
                    body, actor(jwt, exchange));
            var policy = result.policy();
            return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                    .eTag("\"" + policy.version() + "\"").body(policy);
        });
    }

    @PostMapping(path = "/internal/v1/terms/{id}/fee-policy/freeze", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<FeePolicy> freeze(@PathVariable("id") String id, @RequestBody(required = false) byte[] body,
            @AuthenticationPrincipal Jwt jwt, ServerWebExchange exchange) {
        return run(() -> commands.freeze(BillingHttp.uuid(id), body, actor(jwt, exchange)));
    }

    @GetMapping("/internal/v1/terms/{id}/fee-policy")
    Mono<FeePolicy> read(@PathVariable("id") String id, @AuthenticationPrincipal Jwt jwt,
            ServerWebExchange exchange) {
        return run(() -> commands.read(BillingHttp.uuid(id), actor(jwt, exchange)));
    }

    @GetMapping("/api/v1/admin/terms/{id}/fee-policy")
    Mono<ResponseEntity<FeePolicy>> readAdmin(@PathVariable("id") String id, @AuthenticationPrincipal Jwt jwt,
            ServerWebExchange exchange) {
        return run(() -> {
            var policy = commands.read(BillingHttp.uuid(id), actor(jwt, exchange));
            return ResponseEntity.ok().eTag("\"" + policy.version() + "\"").body(policy);
        });
    }

    @ExceptionHandler(BillingFailure.Rejected.class)
    ResponseEntity<BillingHttp.Error> rejected(BillingFailure.Rejected failure, ServerWebExchange exchange) {
        var status = HttpStatus.valueOf(failure.status());
        return ResponseEntity.status(status).body(BillingHttp.error(exchange, status, failure.code()));
    }

    @ExceptionHandler({ServerWebInputException.class, DataBufferLimitException.class})
    ResponseEntity<BillingHttp.Error> requestError(RuntimeException failure, ServerWebExchange exchange) {
        boolean oversized = failure instanceof DataBufferLimitException
                || failure.getCause() instanceof DataBufferLimitException;
        return rejected((oversized ? BillingFailure.REQUEST_TOO_LARGE : BillingFailure.INVALID_REQUEST).rejection(),
                exchange);
    }

    private static Actor actor(Jwt jwt, ServerWebExchange exchange) {
        return new Actor(jwt.getClaimAsString("iss"), jwt.getSubject(), BillingHttp.correlationId(exchange));
    }

    private static <T> Mono<T> run(Supplier<T> operation) {
        return Mono.fromSupplier(operation).subscribeOn(Schedulers.boundedElastic());
    }
}
