package vn.sdu.billing.api;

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
import vn.sdu.billing.application.BillingFailure;
import vn.sdu.billing.application.FeePolicyCommands.Actor;
import vn.sdu.billing.application.PaymentCommands;

@RestController
final class PaymentController {
    private final PaymentCommands payments;

    PaymentController(PaymentCommands payments) {
        this.payments = payments;
    }

    @PostMapping(path = "/api/v1/invoices/{id}/simulate-payment", consumes = MediaType.APPLICATION_JSON_VALUE)
    Mono<ResponseEntity<String>> pay(@PathVariable("id") String id, @RequestBody(required = false) byte[] body,
                                    @AuthenticationPrincipal Jwt caller, ServerWebExchange exchange) {
        return Mono.fromSupplier(() -> {
            var actor = new Actor(caller.getClaimAsString("iss"), caller.getSubject(), BillingHttp.correlationId(exchange));
            var response = payments.pay(BillingHttp.uuid(id), exchange.getRequest().getHeaders().get("Idempotency-Key"),
                    body, actor);
            var result = ResponseEntity.status(response.status());
            response.headers().forEach(result::header);
            return result.body(response.body());
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @ExceptionHandler(BillingFailure.Rejected.class)
    ResponseEntity<BillingHttp.Error> rejected(BillingFailure.Rejected rejection, ServerWebExchange exchange) {
        var status = HttpStatus.valueOf(rejection.status());
        return ResponseEntity.status(status).body(BillingHttp.error(exchange, status, rejection.code()));
    }

    @ExceptionHandler({ServerWebInputException.class, DataBufferLimitException.class})
    ResponseEntity<BillingHttp.Error> requestError(RuntimeException failure, ServerWebExchange exchange) {
        boolean oversized = failure instanceof DataBufferLimitException
                || failure.getCause() instanceof DataBufferLimitException;
        return rejected((oversized ? BillingFailure.REQUEST_TOO_LARGE : BillingFailure.INVALID_REQUEST).rejection(),
                exchange);
    }
}
