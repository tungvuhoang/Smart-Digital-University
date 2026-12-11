package vn.sdu.integration.adapters.moodle;

import io.netty.channel.ChannelOption;
import io.netty.handler.timeout.ReadTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import reactor.netty.http.client.PrematureCloseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import vn.sdu.integration.domain.EventJson;

@Component
@ConditionalOnProperty(name = "MOODLE_BASE_URL")
public class MoodleClient {
    private static final Set<String> PERMANENT = Set.of("invalidtoken", "accessexception", "nopermissions",
            "invalidparameter", "invaliduser", "invalidcourseid", "invalidrecord", "wsusercannotassign",
            "wsnoinstance", "wscannotenrol", "wscannotunenrol", "wsaccessusersuspended", "usernotfullysetup",
            "usernotconfirmed", "suspended", "suspendeduser", "deleteduser", "userdeleted", "guestsarenotallowed");
    private final WebClient http;
    private final URI endpoint;
    private final Duration responseTimeout;
    private final Clock clock;
    private final String token;
    private final String instance;
    private final long studentRole;
    private final long witness;

    MoodleClient(Environment environment, ObjectProvider<Clock> clocks) {
        var base = URI.create(environment.getRequiredProperty("MOODLE_BASE_URL"));
        if ((!"http".equals(base.getScheme()) && !"https".equals(base.getScheme())) || base.getHost() == null
                || base.getRawUserInfo() != null || base.getRawQuery() != null || base.getRawFragment() != null) {
            throw new IllegalArgumentException("Invalid Moodle base URL");
        }
        endpoint = URI.create(base.toString().replaceFirst("/+$", "") + "/webservice/rest/server.php");
        String authority = environment.getProperty("MOODLE_HTTP_AUTHORITY", base.getRawAuthority());
        var canonical = URI.create(base.getScheme() + "://" + authority);
        if (canonical.getHost() == null || authority.endsWith(":") || !authority.equals(canonical.getRawAuthority())
                || canonical.getRawUserInfo() != null || canonical.getPort() == 0 || canonical.getPort() > 65535) {
            throw new IllegalArgumentException("Invalid Moodle HTTP authority");
        }
        token = environment.getRequiredProperty("MOODLE_WS_TOKEN");
        instance = environment.getProperty("MOODLE_INSTANCE_ID", "moodle-demo");
        studentRole = environment.getRequiredProperty("MOODLE_STUDENT_ROLE_ID", Long.class);
        witness = environment.getRequiredProperty("MOODLE_COURSE_READBACK_WITNESS_ID", Long.class);
        int connectTimeout = environment.getProperty("MOODLE_CONNECT_TIMEOUT_MS", Integer.class, 3000);
        responseTimeout = Duration.ofMillis(environment.getProperty("MOODLE_RESPONSE_TIMEOUT_MS", Integer.class, 10000));
        if (token.isBlank() || instance.isBlank() || instance.length() > 100 || studentRole <= 0 || witness <= 0
                || connectTimeout <= 0 || responseTimeout.isNegative() || responseTimeout.isZero()) {
            throw new IllegalArgumentException("Invalid Moodle runtime configuration");
        }
        clock = clocks.getIfAvailable(Clock::systemUTC);
        http = WebClient.builder().defaultHeader(HttpHeaders.HOST, authority)
                .clientConnector(new ReactorClientHttpConnector(HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, connectTimeout).responseTimeout(responseTimeout)
                .followRedirect(false).disableRetry(true))).build();
    }

    public String instance() {
        return instance;
    }

    public void verifyUser(long user) {
        var users = call("core_user_get_users_by_field", Map.of("field", "id", "values[0]", user));
        if (!users.isArray()) throw invalidResponse();
        if (users.size() != 1 || id(users.get(0)) != user) throw permanent("MOODLE_USER_INVALID");
        var suspended = users.get(0).path("suspended");
        var confirmed = users.get(0).path("confirmed");
        if (!flag(suspended) || !flag(confirmed)) throw unverified();
        if (suspended.asBoolean() || !confirmed.asBoolean()) throw permanent("MOODLE_USER_INVALID");
    }

    public void verifyCourse(long course) {
        checkCourse(course);
        requireWitness(course);
    }

    private void checkCourse(long course) {
        var result = call("core_course_get_courses_by_field", Map.of("field", "id", "value", course));
        var courses = result.path("courses");
        var warnings = result.path("warnings");
        if (!courses.isArray() || !warnings.isArray()) throw invalidResponse();
        if (courses.size() != 1 || id(courses.get(0)) != course) throw permanent("MOODLE_COURSE_INVALID");
        var found = courses.get(0);
        // A witness in another group would not prove participant visibility for this user.
        if (!warnings.isEmpty() || found.path("visible").asInt(-1) != 1
                || found.path("groupmode").asInt(-1) != 0) throw unverified();
    }

    public boolean enrolled(long user, long course) {
        verifyUser(user);
        checkCourse(course);
        boolean present = member(user, course);
        if (!present) requireWitness(course);
        return present;
    }

    private void requireWitness(long course) {
        if (!member(witness, course)) throw unverified();
    }

    private boolean member(long user, long course) {
        var courses = call("core_enrol_get_users_courses", Map.of("userid", user, "returnusercount", 0));
        if (!courses.isArray()) throw invalidResponse();
        boolean found = false;
        for (var current : courses) {
            if (id(current) == course) found = true;
        }
        return found;
    }

    public void mutate(long user, long course, boolean enrol) {
        var fields = new java.util.LinkedHashMap<String, Object>();
        fields.put("enrolments[0][userid]", user);
        fields.put("enrolments[0][courseid]", course);
        if (enrol) {
            fields.put("enrolments[0][roleid]", studentRole);
            fields.put("enrolments[0][timestart]", 0);
            fields.put("enrolments[0][timeend]", 0);
            fields.put("enrolments[0][suspend]", 0);
        }
        if (!call(enrol ? "enrol_manual_enrol_users" : "enrol_manual_unenrol_users", fields).isNull()) {
            throw invalidResponse();
        }
    }

    private JsonNode call(String function, Map<String, ?> fields) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("wstoken", token);
        form.add("wsfunction", function);
        form.add("moodlewsrestformat", "json");
        fields.forEach((field, value) -> form.add(field, value.toString()));
        var payload = http.post().uri(endpoint)
                .contentType(new MediaType(MediaType.APPLICATION_FORM_URLENCODED, StandardCharsets.UTF_8))
                .body(BodyInserters.fromFormData(form)).exchangeToMono(response -> {
                    int status = response.statusCode().value();
                    return switch (status) {
                        case 401, 403 -> Mono.error(permanent("MOODLE_ACCESS_DENIED"));
                        case 429 -> Mono.error(new Failure("MOODLE_RATE_LIMITED", false, false,
                                retryAfter(response.headers().asHttpHeaders().getFirst(HttpHeaders.RETRY_AFTER))));
                        default -> {
                            if (status >= 500) yield Mono.error(new Failure("MOODLE_UNAVAILABLE", false, false, 0));
                            if (!response.statusCode().is2xxSuccessful()) yield Mono.error(invalidResponse());
                            yield response.bodyToMono(byte[].class).switchIfEmpty(Mono.error(invalidResponse()));
                        }
                    };
                }).timeout(responseTimeout)
                .onErrorMap(TimeoutException.class, ignored -> new Failure("MOODLE_TIMEOUT", false, true, 0))
                .onErrorMap(ReadTimeoutException.class, ignored -> new Failure("MOODLE_TIMEOUT", false, true, 0))
                .onErrorMap(WebClientRequestException.class, transport -> new Failure(
                        transport.getCause() instanceof ReadTimeoutException ? "MOODLE_TIMEOUT" : "MOODLE_CONNECTION",
                        false, true, 0))
                .onErrorMap(PrematureCloseException.class, ignored -> new Failure("MOODLE_CONNECTION", false, true, 0))
                .onErrorMap(DataBufferLimitException.class, ignored -> invalidResponse())
                .block();
        JsonNode json;
        try {
            json = EventJson.JSON.readTree(payload);
        } catch (JacksonException malformed) {
            throw invalidResponse();
        }
        if (json == null || json.isMissingNode()) throw invalidResponse();
        if (json.isObject() && (json.has("exception") || json.has("errorcode"))) {
            if (PERMANENT.contains(json.path("errorcode").asString(""))) throw permanent("MOODLE_REJECTED");
            throw invalidResponse();
        }
        return json;
    }

    private long retryAfter(String value) {
        if (value == null) return 0;
        try {
            return Math.max(0, Long.parseLong(value.strip()));
        } catch (NumberFormatException notSeconds) {
            try {
                var expiry = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                var wait = Duration.between(clock.instant(), expiry);
                return wait.isNegative() ? 0 : wait.toSeconds() + (wait.getNano() == 0 ? 0 : 1);
            } catch (DateTimeParseException invalid) {
                return 0;
            }
        }
    }

    private static long id(JsonNode node) {
        var value = node.path("id");
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() <= 0) throw invalidResponse();
        return value.asLong();
    }

    private static boolean flag(JsonNode field) {
        return field.isBoolean() || (field.isIntegralNumber() && field.canConvertToInt()
                && (field.asInt() == 0 || field.asInt() == 1));
    }

    private static Failure invalidResponse() {
        return new Failure("MOODLE_INVALID_RESPONSE", false, false, 0);
    }

    private static Failure unverified() {
        return new Failure("READ_BACK_UNVERIFIED", false, false, 0);
    }

    private static Failure permanent(String code) {
        return new Failure(code, true, false, 0);
    }

    public static final class Failure extends RuntimeException {
        final boolean nonretryable;
        final boolean connectivityFailure;
        final long retryAfterSeconds;

        private Failure(String code, boolean nonretryable, boolean connectivityFailure, long retryAfterSeconds) {
            super(code);
            this.nonretryable = nonretryable;
            this.connectivityFailure = connectivityFailure;
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public boolean permanent() {
            return nonretryable;
        }
    }
}
