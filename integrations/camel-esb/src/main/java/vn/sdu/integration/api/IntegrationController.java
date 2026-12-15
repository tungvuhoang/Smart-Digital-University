package vn.sdu.integration.api;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.JsonNode;
import vn.sdu.integration.adapters.http.IntegrationAuthorityClient;
import vn.sdu.integration.adapters.moodle.MoodleClient;
import vn.sdu.integration.adapters.persistence.IntegrationCommandStore;
import vn.sdu.integration.adapters.persistence.IntegrationCommandStore.Actor;
import vn.sdu.integration.adapters.persistence.IntegrationCommandStore.Identity;
import vn.sdu.integration.adapters.persistence.IntegrationCommandStore.Rejected;
import vn.sdu.integration.adapters.persistence.IntegrationViews;
import vn.sdu.integration.adapters.persistence.MoodleMappingStore;
import vn.sdu.integration.application.IntegrationReplay;
import vn.sdu.integration.application.MoodleMappingService;
import vn.sdu.integration.domain.AuditReason;
import vn.sdu.integration.domain.EventJson;

import static vn.sdu.integration.api.IntegrationHttp.*;

@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty(name = "SDU_INTEGRATION_ISSUER")
class IntegrationController {
    private static final long MAX_INTEGER = 9_007_199_254_740_991L;
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");
    private static final Pattern VERSION = Pattern.compile("\"[1-9][0-9]*\"");
    private static final Set<String> TARGETS = Set.of("MOODLE", "ACCOUNTING");
    private static final Set<String> ENTITIES = Set.of("STUDENT", "SECTION");
    private static final Set<String> MAPPING_STATES = Set.of("VERIFIED", "INVALID");
    private static final Set<String> TASK_STATES = Set.of("PENDING", "PROCESSING", "RETRYING", "SUCCESS",
            "FAILED", "FAILED_NONRETRYABLE", "SUPERSEDED");
    private static final System.Logger LOG = System.getLogger(IntegrationController.class.getName());
    private final IntegrationViews views;
    private final IntegrationCommandStore commands;
    private final IntegrationReplay replay;
    private final IntegrationAuthorityClient authorities;
    private final ObjectProvider<MoodleMappingService> mappings;
    private final String moodleInstance;

    IntegrationController(IntegrationViews views, IntegrationCommandStore commands, IntegrationReplay replay,
                          IntegrationAuthorityClient authorities, ObjectProvider<MoodleMappingService> mappings,
                          Environment environment) {
        this.views = views;
        this.commands = commands;
        this.replay = replay;
        this.authorities = authorities;
        this.mappings = mappings;
        this.moodleInstance = environment.getProperty("MOODLE_INSTANCE_ID", "moodle-demo");
    }

    @GetMapping("/registrations/{id}/sync-status")
    Mono<ResponseEntity<?>> registration(@PathVariable("id") String id, @AuthenticationPrincipal Jwt caller,
                                         ServerWebExchange exchange) {
        return run(exchange, () -> {
            var registration = uuid(id);
            var owner = authorities.registration(registration, correlation(exchange));
            authorizeOwner(caller, owner.studentId(), exchange, false);
            String key = owner.studentId() + ":" + owner.sectionId();
            var known = views.state("MOODLE", key, owner.studentId());
            if (known != null && owner.version() == known.version()) {
                if (!registration.equals(known.source()) || !owner.state().equals(known.desired())) throw unavailable();
                return ResponseEntity.ok(new SyncStatus(registration, "MOODLE", key, known.version(), known.desired(),
                        known.status(), known.updatedAt().toString(), known.error()));
            }
            String status = known != null && known.version() > owner.version() ? "SUPERSEDED" : "PENDING";
            return ResponseEntity.ok(new SyncStatus(registration, "MOODLE", key, owner.version(), owner.state(),
                    status, owner.updatedAt().toString(), null));
        });
    }

    @GetMapping("/invoices/{id}/sync-status")
    Mono<ResponseEntity<?>> invoice(@PathVariable("id") String id, @AuthenticationPrincipal Jwt caller,
                                    ServerWebExchange exchange) {
        return run(exchange, () -> {
            var invoice = uuid(id);
            var owner = authorities.invoice(invoice, correlation(exchange));
            authorizeOwner(caller, owner.studentId(), exchange, true);
            if (owner.paymentId() == null) {
                return ResponseEntity.ok(new SyncStatus(invoice, "ACCOUNTING", null, null, null,
                        "NOT_APPLICABLE", owner.updatedAt().toString(), null));
            }
            String key = owner.paymentId().toString();
            var known = views.state("ACCOUNTING", key, owner.studentId());
            if (known != null && !invoice.equals(known.source())) throw unavailable();
            return ResponseEntity.ok(new SyncStatus(invoice, "ACCOUNTING", key, 1L, "POSTED",
                    known == null ? "PENDING" : known.status(),
                    (known == null ? owner.paidAt() : known.updatedAt()).toString(), known == null ? null : known.error()));
        });
    }

    private void authorizeOwner(Jwt caller, UUID student, ServerWebExchange exchange, boolean financeAllowed) {
        if (IntegrationSecurity.hasRole(caller, "SYSTEM_ADMIN")
                || (financeAllowed && IntegrationSecurity.hasRole(caller, "FINANCE_ADMIN"))) return;
        var resolved = authorities.student(caller.getIssuer().toString(), caller.getSubject(), correlation(exchange));
        if (!student.equals(resolved)) throw missing();
    }

    @GetMapping("/integrations/tasks")
    Mono<ResponseEntity<?>> tasks(ServerWebExchange exchange) {
        return run(exchange, () -> ResponseEntity.ok(views.tasks(filter(exchange, "target", TARGETS),
                filter(exchange, "status", TASK_STATES), page(exchange), size(exchange))));
    }

    @GetMapping("/integrations/tasks/{id}")
    Mono<ResponseEntity<?>> task(@PathVariable("id") String id, ServerWebExchange exchange) {
        return run(exchange, () -> {
            var task = views.task(uuid(id));
            if (task == null) throw missing();
            return ResponseEntity.ok(task);
        });
    }

    @GetMapping("/integrations/mappings")
    Mono<ResponseEntity<?>> mappings(ServerWebExchange exchange) {
        return run(exchange, () -> ResponseEntity.ok(views.mappings(filter(exchange, "entityType", ENTITIES),
                filter(exchange, "status", MAPPING_STATES), page(exchange), size(exchange))));
    }

    @GetMapping("/integrations/dead-messages")
    Mono<ResponseEntity<?>> deadMessages(ServerWebExchange exchange) {
        return run(exchange, () -> ResponseEntity.ok(views.deadMessages(page(exchange), size(exchange))));
    }

    @GetMapping("/integrations/audit")
    Mono<ResponseEntity<?>> audit(ServerWebExchange exchange) {
        return run(exchange, () -> ResponseEntity.ok(views.audit(optionalUuid(exchange, "taskId"),
                optionalUuid(exchange, "correlationId"), page(exchange), size(exchange))));
    }

    private UUID optionalUuid(ServerWebExchange exchange, String name) {
        String value = single(exchange.getRequest().getQueryParams().get(name));
        return value == null ? null : uuid(value);
    }

    @PostMapping("/integrations/tasks/{id}/replay")
    Mono<ResponseEntity<?>> replay(@PathVariable("id") String id, @AuthenticationPrincipal Jwt caller,
                                   ServerWebExchange exchange) {
        return command(exchange, body -> {
            fields(body, "reason");
            var taskId = uuid(id);
            String key = single(exchange.getRequest().getHeaders().get("Idempotency-Key"));
            if (key == null) throw new Failure(HttpStatus.BAD_REQUEST, "MISSING_IDEMPOTENCY_KEY");
            if (!KEY.matcher(key).matches()) throw invalid();
            String reason = reason(body);
            return ResponseEntity.accepted().contentType(MediaType.APPLICATION_JSON)
                    .body(replay.replay(new Identity(actor(caller, exchange), taskId, key), reason));
        });
    }

    @PutMapping("/integrations/mappings/{entityType}/{internalId}")
    Mono<ResponseEntity<?>> putMapping(@PathVariable("entityType") String entityType,
                                       @PathVariable("internalId") String internalId,
                                       @AuthenticationPrincipal Jwt caller, ServerWebExchange exchange) {
        return command(exchange, body -> {
            fields(body, "externalId", "reason");
            String kind = allowed(entityType, ENTITIES);
            UUID id = uuid(internalId);
            String reason = reason(body);
            if (reason.isBlank()) throw invalid();
            long externalId = integer(body.required("externalId"), 1, MAX_INTEGER);
            var actor = actor(caller, exchange);
            var service = mappings.getIfAvailable();
            if (service == null) throw unavailable();
            try {
                Long ifMatch = version(exchange);
                var saved = service.put(MoodleMappingStore.Entity.valueOf(kind), id, externalId, ifMatch,
                        actor.auditName(), reason, actor.correlation());
                return ResponseEntity.status(ifMatch == null ? HttpStatus.CREATED : HttpStatus.OK)
                        .eTag("\"" + saved.version() + "\"")
                        .body(new IntegrationViews.Mapping(saved.id(), moodleInstance, kind, id, saved.externalId(),
                                saved.version(), "VERIFIED", saved.frozenAt() != null, saved.verifiedAt().toInstant().toString()));
            } catch (MoodleMappingStore.Conflict conflict) {
                String code = conflict.getMessage();
                commands.rejectMapping(actor, id, reason, code);
                throw new Failure(switch (code) {
                    case "PRECONDITION_REQUIRED" -> HttpStatus.PRECONDITION_REQUIRED;
                    case "VERSION_MISMATCH" -> HttpStatus.PRECONDITION_FAILED;
                    default -> HttpStatus.CONFLICT;
                }, code);
            } catch (MoodleClient.Failure remote) {
                if (!remote.permanent()) throw unavailable();
                commands.rejectMapping(actor, id, reason, "INVALID_BUSINESS_CONFIGURATION");
                throw new Failure(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_BUSINESS_CONFIGURATION");
            }
        });
    }

    @PostMapping("/integrations/reconcile")
    Mono<ResponseEntity<?>> reconcile(@AuthenticationPrincipal Jwt caller, ServerWebExchange exchange) {
        return command(exchange, body -> {
            fields(body, "target", "resourceKey", "reason");
            String target = allowed(string(body, "target"), TARGETS);
            String key = string(body, "resourceKey");
            String reason = reason(body);
            if (key.indexOf(0) >= 0 || key.codePointCount(0, key.length()) > 500) throw missing();
            var scheduled = commands.schedule(actor(caller, exchange), target, key, reason);
            return ResponseEntity.accepted().body(new Scheduled(target, true, scheduled.toString()));
        });
    }

    private Mono<ResponseEntity<?>> command(ServerWebExchange exchange, Function<JsonNode, ResponseEntity<?>> execute) {
        return Mono.defer(() -> {
            var request = exchange.getRequest();
            if (request.getHeaders().getContentLength() > MAX_BODY) {
                return Mono.error(new Failure(HttpStatus.PAYLOAD_TOO_LARGE, "REQUEST_TOO_LARGE"));
            }
            try {
                var type = request.getHeaders().getContentType();
                if (type == null || !MediaType.APPLICATION_JSON.includes(type)
                        || (type.getCharset() != null && !StandardCharsets.UTF_8.equals(type.getCharset()))) {
                    return Mono.error(invalid());
                }
            } catch (IllegalArgumentException invalidType) {
                return Mono.error(invalid());
            }
            return DataBufferUtils.join(request.getBody(), MAX_BODY)
                    .switchIfEmpty(Mono.error(invalid()))
                    .map(buffer -> {
                        byte[] bytes = new byte[buffer.readableByteCount()];
                        try {
                            buffer.read(bytes);
                        } finally {
                            DataBufferUtils.release(buffer);
                        }
                        try {
                            return EventJson.JSON.readTree(StandardCharsets.UTF_8.newDecoder()
                                    .decode(ByteBuffer.wrap(bytes)).toString());
                        } catch (CharacterCodingException | tools.jackson.core.JacksonException malformed) {
                            throw invalid();
                        }
                    })
                    .flatMap(body -> run(exchange, () -> execute.apply(body)));
        }).onErrorResume(failure -> Mono.just(error(exchange, failure)));
    }

    private Mono<ResponseEntity<?>> run(ServerWebExchange exchange, Supplier<ResponseEntity<?>> operation) {
        return Mono.<ResponseEntity<?>>fromSupplier(operation).subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(failure -> Mono.just(error(exchange, failure)));
    }

    private ResponseEntity<?> error(ServerWebExchange exchange, Throwable failure) {
        Failure response = switch (failure) {
            case Failure expected -> expected;
            case Rejected expected -> new Failure(HttpStatus.valueOf(expected.status), expected.getMessage());
            case IntegrationAuthorityClient.Missing ignored -> missing();
            case IntegrationAuthorityClient.Unavailable ignored -> unavailable();
            case DataAccessException ignored -> unavailable();
            case TransactionException ignored -> unavailable();
            case DataBufferLimitException ignored -> new Failure(HttpStatus.PAYLOAD_TOO_LARGE, "REQUEST_TOO_LARGE");
            default -> new Failure(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR");
        };
        if (response.status.is5xxServerError()) {
            LOG.log(System.Logger.Level.ERROR, "Integration API failure ({0}, {1})",
                    correlation(exchange), failure.getClass().getSimpleName());
        }
        return ResponseEntity.status(response.status).contentType(MediaType.APPLICATION_JSON)
                .body(new IntegrationHttp.Error(response.getMessage(), response.status.getReasonPhrase(), correlation(exchange)));
    }

    private static Actor actor(Jwt caller, ServerWebExchange exchange) {
        return new Actor(caller.getIssuer().toString(), caller.getSubject(), correlation(exchange));
    }

    private static Failure unavailable() {
        return new Failure(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE");
    }

    private static Failure missing() {
        return new Failure(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND");
    }

    private static void fields(JsonNode body, String... names) {
        if (!body.isObject() || !Set.copyOf(body.propertyNames()).equals(Set.of(names))) throw invalid();
    }

    private static String string(JsonNode body, String field) {
        var value = body.required(field);
        if (!value.isString() || value.asString().isEmpty()) throw invalid();
        return value.asString();
    }

    private static String reason(JsonNode body) {
        String reason = string(body, "reason");
        if (!AuditReason.valid(reason)) throw invalid();
        return reason;
    }

    private static String filter(ServerWebExchange exchange, String name, Set<String> accepted) {
        String supplied = single(exchange.getRequest().getQueryParams().get(name));
        return supplied == null ? null : allowed(supplied, accepted);
    }

    private static String allowed(String value, Set<String> accepted) {
        if (!accepted.contains(value)) throw invalid();
        return value;
    }

    private static long integer(JsonNode raw, long minimum, long maximum) {
        if (!raw.isNumber()) throw invalid();
        try {
            long value = raw.decimalValue().longValueExact();
            if (value >= minimum && value <= maximum) return value;
        } catch (ArithmeticException invalid) {
            throw invalid();
        }
        throw invalid();
    }

    private static long page(ServerWebExchange exchange) {
        return searchNumber(exchange, "page", 0, 0, MAX_INTEGER);
    }

    private static int size(ServerWebExchange exchange) {
        return (int) searchNumber(exchange, "size", 20, 1, 100);
    }

    private static long searchNumber(ServerWebExchange exchange, String key, long fallback, long min, long max) {
        String raw = single(exchange.getRequest().getQueryParams().get(key));
        if (raw == null) return fallback;
        try {
            long value = Long.parseLong(raw);
            if (value >= min && value <= max) return value;
        } catch (NumberFormatException invalid) {
            throw invalid();
        }
        throw invalid();
    }

    private static Long version(ServerWebExchange exchange) {
        String value = single(exchange.getRequest().getHeaders().get(HttpHeaders.IF_MATCH));
        if (value == null) return null;
        if (!VERSION.matcher(value).matches()) throw invalid();
        try {
            return new BigInteger(value.substring(1, value.length() - 1)).longValueExact();
        } catch (ArithmeticException stale) {
            throw new Failure(HttpStatus.PRECONDITION_FAILED, "VERSION_MISMATCH");
        }
    }

    record SyncStatus(UUID resourceId, String target, String resourceKey, Long desiredVersion, String desiredState,
                      String syncStatus, String updatedAt, String lastErrorCode) {}
    record Scheduled(String target, boolean accepted, String scheduledAt) {}
}
