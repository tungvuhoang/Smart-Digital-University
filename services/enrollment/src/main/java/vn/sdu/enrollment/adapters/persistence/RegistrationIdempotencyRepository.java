package vn.sdu.enrollment.adapters.persistence;

import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.sdu.enrollment.application.RegistrationDeadline;
import vn.sdu.enrollment.application.RegistrationIdempotency.Identity;
import vn.sdu.enrollment.application.RegistrationIdempotency.Mutation;
import vn.sdu.enrollment.application.RegistrationIdempotency.Request;
import vn.sdu.enrollment.application.RegistrationIdempotency.Response;
import vn.sdu.enrollment.application.RegistrationIdempotency.Stored;

import static vn.sdu.enrollment.application.RegistrationValidation.Failure.CONCURRENT_UPDATE_RETRY;
import static vn.sdu.enrollment.application.RegistrationValidation.Failure.REQUEST_IN_PROGRESS;

@Repository
public class RegistrationIdempotencyRepository {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String IDENTITY = """
            principal_issuer=? AND principal_subject=? AND http_method=? AND resource_path=? AND idempotency_key=?
            """;
    private final JdbcOperations jdbc;

    public RegistrationIdempotencyRepository(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Stored> find(Request request) {
        return jdbc.query("""
                SELECT request_hash, resource_id, response_status, response_body::text, response_headers::text
                FROM idempotency_requests WHERE
                """ + IDENTITY + """
                AND response_status IS NOT NULL AND (expires_at IS NULL OR expires_at>clock_timestamp())
                """, (row, index) -> new Stored(row.getString(1), new Response(row.getObject(2, UUID.class),
                row.getInt(3), JSON.readTree(row.getString(4)), JSON.readValue(row.getString(5), new TypeReference<>() {}))),
                identityParameters(request.identity())).stream().findFirst();
    }

    public UUID claim(Request request, RegistrationDeadline deadline) {
        var identity = request.identity();
        boundWaits(deadline);
        try {
            jdbc.update("DELETE FROM idempotency_requests WHERE " + IDENTITY + " AND expires_at<=clock_timestamp()",
                    identityParameters(identity));
            return jdbc.query("""
                    INSERT INTO idempotency_requests(request_id,principal_issuer,principal_subject,http_method,
                        resource_path,idempotency_key,request_hash)
                    VALUES (?,?,?,?,?,?,?)
                    ON CONFLICT (principal_issuer,principal_subject,http_method,resource_path,idempotency_key)
                    DO NOTHING RETURNING request_id
                    """, (row, index) -> row.getObject(1, UUID.class), UUID.randomUUID(), identity.issuer(),
                    identity.subject(), identity.method(), identity.path(), identity.key(), request.hash())
                    .stream().findFirst().orElse(null);
        } catch (DataAccessException failure) {
            if (NestedExceptionUtils.getMostSpecificCause(failure) instanceof SQLException sql
                    && ("55P03".equals(sql.getSQLState()) || "57014".equals(sql.getSQLState()))) {
                throw REQUEST_IN_PROGRESS.reject();
            }
            throw failure;
        }
    }

    public void complete(UUID claim, Mutation mutation) {
        var response = mutation.response();
        int updated = jdbc.update("""
                UPDATE idempotency_requests SET resource_id=?,response_status=?,response_body=CAST(? AS jsonb),
                    response_headers=CAST(? AS jsonb),expires_at=GREATEST(clock_timestamp()+interval '24 hours',
                        CAST(? AS timestamptz)+interval '168 hours')
                WHERE request_id=? AND response_status IS NULL
                """, response.resourceId(), response.status(), JSON.writeValueAsString(response.body()),
                JSON.writeValueAsString(response.headers()), mutation.termCloseAt(), claim);
        if (updated != 1) throw new IllegalStateException("Registration claim could not be completed");
    }

    public void boundWaits(RegistrationDeadline deadline) {
        long remaining = deadline.remaining().toMillis();
        if (remaining <= 0) throw CONCURRENT_UPDATE_RETRY.reject();
        jdbc.queryForObject("""
                SELECT set_config('lock_timeout', ?, true) || set_config('statement_timeout', ?, true)
                """, String.class, Math.min(1_000, remaining) + "ms", Math.min(3_000, remaining) + "ms");
    }

    private static Object[] identityParameters(Identity identity) {
        return new Object[]{identity.issuer(), identity.subject(), identity.method(), identity.path(), identity.key()};
    }
}
