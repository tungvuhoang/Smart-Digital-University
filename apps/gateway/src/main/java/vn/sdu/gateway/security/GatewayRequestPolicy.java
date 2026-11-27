package vn.sdu.gateway.security;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

final class GatewayRequestPolicy implements WebFilter {
    private static final int MAX_BODY = 65536;
    private static final long WINDOW = Duration.ofMinutes(1).toNanos();
    private final ConcurrentHashMap<PrincipalLimit, Window> requests = new ConcurrentHashMap<>();
    private final AtomicLong lastCleanup = new AtomicLong(System.nanoTime());

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        var request = exchange.getRequest();
        var path = request.getPath().pathWithinApplication().value();
        if (!path.startsWith("/api/v1/")) {
            return chain.filter(exchange);
        }

        Dispatch category = category(request.getMethod(), path);
        if (category == Dispatch.READ) {
            return dispatch(exchange, chain, category);
        }
        if (request.getHeaders().getContentLength() > MAX_BODY) {
            return tooLarge(exchange);
        }

        return DataBufferUtils.join(request.getBody(), MAX_BODY)
                .map(buffer -> {
                    try {
                        byte[] bytes = new byte[buffer.readableByteCount()];
                        buffer.read(bytes);
                        return bytes;
                    } finally {
                        DataBufferUtils.release(buffer);
                    }
                })
                .defaultIfEmpty(new byte[0])
                .flatMap(bytes -> {
                    var buffered = new ServerHttpRequestDecorator(request) {
                        @Override
                        public Flux<DataBuffer> getBody() {
                            return bytes.length == 0 ? Flux.empty() :
                                    Flux.defer(() -> Flux.just(exchange.getResponse().bufferFactory().wrap(bytes)));
                        }
                    };
                    return dispatch(exchange.mutate().request(buffered).build(), chain, category);
                })
                .onErrorResume(DataBufferLimitException.class, ignored -> tooLarge(exchange));
    }

    private Mono<Void> dispatch(ServerWebExchange exchange, WebFilterChain chain, Dispatch category) {
        return exchange.getPrincipal().cast(JwtAuthenticationToken.class)
                .map(principal -> admit(new PrincipalLimit(principal.getToken().getSubject(), category)))
                .defaultIfEmpty(false)
                .flatMap(allowed -> allowed ? chain.filter(exchange)
                        : GatewaySecurity.error(exchange, HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT_EXCEEDED"));
    }

    private boolean admit(PrincipalLimit key) {
        long now = System.nanoTime();
        long previousCleanup = lastCleanup.get();
        if (now - previousCleanup >= WINDOW && lastCleanup.compareAndSet(previousCleanup, now)) {
            requests.entrySet().removeIf(entry -> now - entry.getValue().startedAt >= WINDOW);
        }
        Window current = requests.compute(key, (ignored, prior) -> {
            if (prior == null || now - prior.startedAt >= WINDOW) {
                return new Window(now, 1);
            }
            return new Window(prior.startedAt, Math.min(prior.requests + 1, key.category.maximum + 1));
        });
        return current.requests <= key.category.maximum;
    }

    private static Mono<Void> tooLarge(ServerWebExchange exchange) {
        return GatewaySecurity.error(exchange, HttpStatus.PAYLOAD_TOO_LARGE, "REQUEST_TOO_LARGE");
    }

    private static Dispatch category(HttpMethod method, String path) {
        if (method == HttpMethod.GET || method == HttpMethod.HEAD) {
            return Dispatch.READ;
        }
        return path.equals("/api/v1/registrations") || path.startsWith("/api/v1/registrations/")
                ? Dispatch.REGISTRATION : Dispatch.ADMIN;
    }

    private enum Dispatch {
        REGISTRATION(10), ADMIN(30), READ(120);

        final int maximum;

        Dispatch(int maximum) {
            this.maximum = maximum;
        }
    }

    private record PrincipalLimit(String subject, Dispatch category) {}
    private record Window(long startedAt, int requests) {}
}
