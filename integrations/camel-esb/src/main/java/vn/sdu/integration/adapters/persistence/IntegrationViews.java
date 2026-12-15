package vn.sdu.integration.adapters.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class IntegrationViews {
    static final String TASK_COLUMNS = "task_id,event_id,target,operation,resource_key,desired_version,status,"
            + "attempts,total_attempts,retry_cycle,last_error_code,remote_reference,updated_at";
    private final JdbcTemplate jdbc;

    public IntegrationViews(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public State state(String target, String key, UUID owner) {
        return jdbc.query("""
                SELECT s.source_aggregate_id,s.desired_version,s.desired_state,s.sync_status,s.updated_at,t.last_error_code
                FROM target_state s LEFT JOIN integration_tasks t ON t.task_id=s.active_task_id
                WHERE s.target=? AND s.resource_key=? AND s.student_id=?
                """, row -> row.next() ? new State(row.getObject(1, UUID.class), row.getLong(2), row.getString(3),
                row.getString(4), instant(row, 5), row.getString(6)) : null, target, key, owner);
    }

    public Task task(UUID id) {
        return jdbc.query("SELECT " + TASK_COLUMNS + " FROM integration_tasks WHERE task_id=?",
                row -> row.next() ? task(row, 0) : null, id);
    }

    public Page<Task> tasks(String target, String status, long page, int size) {
        return page("integration_tasks", TASK_COLUMNS, "task_id", page, size, List.of("target", "status"),
                java.util.Arrays.asList(target, status), IntegrationViews::task);
    }

    public Page<Mapping> mappings(String entity, String status, long page, int size) {
        return page("external_mappings",
                "mapping_id,target_instance_id,entity_type,internal_id,external_id,mapping_version,status,"
                        + "first_remote_attempt_at IS NOT NULL,verified_at",
                "mapping_id", page, size, List.of("entity_type", "status"), java.util.Arrays.asList(entity, status),
                (row, index) -> new Mapping(row.getObject(1, UUID.class), row.getString(2), row.getString(3),
                        row.getObject(4, UUID.class), row.getLong(5), row.getLong(6), row.getString(7),
                        row.getBoolean(8), timestamp(row, 9)));
    }

    public Page<DeadMessage> deadMessages(long page, int size) {
        return page("dead_messages", "dead_message_id,event_id,source_queue,routing_key,error_code,status,received_at",
                "dead_message_id", page, size, List.of(), List.of(),
                (row, index) -> new DeadMessage(row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                        row.getString(3), row.getString(4), row.getString(5), row.getString(6), timestamp(row, 7)));
    }

    public Page<AuditItem> audit(UUID taskId, UUID correlationId, long page, int size) {
        return page("integration_audit", "audit_id,task_id,event_id,action,outcome,correlation_id,created_at",
                "created_at DESC, audit_id DESC", page, size, List.of("task_id", "correlation_id"),
                java.util.Arrays.asList(taskId, correlationId),
                (row, index) -> new AuditItem(row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                        row.getObject(3, UUID.class), row.getString(4), row.getString(5),
                        row.getObject(6, UUID.class), timestamp(row, 7)));
    }

    private <T> Page<T> page(String table, String projection, String order, long page, int size,
                              List<String> columns, List<?> filters, RowMapper<T> mapper) {
        var terms = new ArrayList<String>();
        var parameters = new ArrayList<Object>();
        for (int index = 0; index < columns.size(); index++) {
            var filter = filters.get(index);
            if (filter != null) {
                terms.add(columns.get(index) + "=?");
                parameters.add(filter);
            }
        }
        String query = " FROM " + table + (terms.isEmpty() ? "" : " WHERE " + String.join(" AND ", terms));
        long total = jdbc.queryForObject("SELECT count(*)" + query, Long.class, parameters.toArray());
        long offset = Math.multiplyExact(page, size);
        List<T> items = List.of();
        if (offset < total) {
            parameters.add(size);
            parameters.add(offset);
            items = jdbc.query("SELECT " + projection + query + " ORDER BY " + order + " LIMIT ? OFFSET ?",
                    mapper, parameters.toArray());
        }
        return new Page<>(items, page, size, total, Math.ceilDiv(total, size));
    }

    static Task task(ResultSet row, int index) throws SQLException {
        return new Task(row.getObject(1, UUID.class), row.getObject(2, UUID.class), row.getString(3), row.getString(4),
                row.getString(5), row.getLong(6), row.getString(7), row.getInt(8), row.getLong(9),
                row.getInt(10), row.getString(11), row.getString(12), timestamp(row, 13));
    }

    private static Instant instant(ResultSet row, int column) throws SQLException {
        var time = row.getObject(column, OffsetDateTime.class);
        return time == null ? null : time.toInstant();
    }

    private static String timestamp(ResultSet row, int column) throws SQLException {
        var time = instant(row, column);
        return time == null ? null : time.toString();
    }

    public record State(UUID source, long version, String desired, String status, Instant updatedAt, String error) {}
    public record Task(UUID taskId, UUID eventId, String target, String operation, String resourceKey,
                       long desiredVersion, String status, int attempts, long totalAttempts, int retryCycle,
                       String lastErrorCode, String remoteReference, String updatedAt) {}
    public record Page<T>(List<T> items, long page, int size, long totalElements, long totalPages) {}
    public record Mapping(UUID mappingId, String targetInstanceId, String entityType, UUID internalId, long externalId,
                          long mappingVersion, String status, boolean immutable, String verifiedAt) {}
    public record DeadMessage(UUID deadMessageId, UUID eventId, String sourceQueue, String routingKey,
                              String errorCode, String status, String receivedAt) {}
    public record AuditItem(UUID auditId, UUID taskId, UUID eventId, String action, String outcome,
                            UUID correlationId, String createdAt) {}
}
