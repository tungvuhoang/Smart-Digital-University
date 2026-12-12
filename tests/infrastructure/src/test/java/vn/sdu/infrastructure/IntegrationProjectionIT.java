package vn.sdu.infrastructure;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static vn.sdu.infrastructure.AnalyticsInboxIT.*;
import static vn.sdu.infrastructure.OverduePaymentIT.scalar;

class IntegrationProjectionIT {
    @TempDir Path directory;

    @Test
    void at141KeepsSuccessHeadAndResolvedEvidenceAfterNewIdStaleFailure() throws Exception {
        var fixture = new AnalyticsRuntimeFixture(directory);
        var database = new BillingSchemaDatabase(directory);
        try (var pg = database.postgres(); var broker = new CoreRecoveryBroker(directory.resolve("rabbit"))) {
            pg.start();
            String host = pg.getHost();
            int port = pg.getMappedPort(5432);
            fixture.migrate(host,port);
            broker.start();
            var process = fixture.launch(host,port,broker);
            try (var db = database.connect(pg,"analytics_db","analytics_runtime");
                 var connection = broker.connect(); var channel = connection.createChannel()) {
                var failed = state(event("integration-status-changed-v1"),4,1,"FAILED","IDEMPOTENCY_CONFLICT");
                var success = state(failed,5,1,"SUCCESS",null);
                String aggregate = failed.required("aggregateId").asString();
                String key = "ACCOUNTING:" + failed.required("data").required("resourceKey").asString();
                String alert = "SELECT status||':'||severity||':'||alert_id||':'||evidence::text||':'||resolved_at||':'||updated_at FROM alerts WHERE resource_key=?";
                try (var owner = database.connect(pg,"analytics_db","analytics_migration"); var sql = owner.createStatement()) {
                    sql.execute("REVOKE INSERT ON alerts FROM analytics_runtime");
                    send(broker,channel,failed);
                    awaitUnacknowledged(broker);
                    BillingInboxFixture.await("alert write rejected before Inbox ACK", () -> {
                        try (var logs = java.nio.file.Files.list(directory)) {
                            for (var log : logs.filter(path -> path.getFileName().toString().startsWith("analytics-inbox-")).toList()) {
                                if (java.nio.file.Files.readString(log).contains("delivery remains unacknowledged")) return true;
                            }
                        }
                        return false;
                    });
                    assertEquals(0L,scalar(db,"SELECT count(*) FROM inbox_events"));
                    assertEquals(0L,scalar(db,"SELECT count(*) FROM inbox_fingerprints"));
                    assertEquals(0L,scalar(db,"SELECT count(*) FROM event_projection_heads"));
                    assertEquals(0L,scalar(db,"SELECT count(*) FROM integration_projection"));
                    assertEquals(0L,scalar(db,"SELECT count(*) FROM alerts"));
                    sql.execute("GRANT INSERT ON alerts TO analytics_runtime");
                }
                awaitCount(db,"inbox_events",1);
                assertEquals("OPEN:CRITICAL",scalar(db,"SELECT status||':'||severity FROM alerts WHERE resource_key=?",key));
                String evidence = (String)scalar(db,"SELECT evidence::text FROM alerts WHERE resource_key=?",key);
                var expected = (ObjectNode) failed.required("data").deepCopy();
                expected.remove(java.util.List.of("studentId","termId"));
                assertArrayEquals(new org.erdtman.jcs.JsonCanonicalizer(expected.toString()).getEncodedUTF8(),
                        new org.erdtman.jcs.JsonCanonicalizer(evidence).getEncodedUTF8());
                send(broker,channel,success);
                awaitCount(db,"inbox_events",2);
                String retained = (String)scalar(db,alert,key);
                assertTrue(retained.startsWith("RESOLVED:CRITICAL:"));
                AnalyticsRuntimeFixture.stop(process);
                process = fixture.launch(host,port,broker);
                var stale = failed.deepCopy().put("eventId",UUID.randomUUID().toString());
                send(broker,channel,stale);
                send(broker,channel,state(failed,3,1,"FAILED","UNKNOWN_HISTORICAL"));
                var conflict = state(failed,4,1,"FAILED","UNKNOWN_CONFLICTING");
                send(broker,channel,conflict);
                var mismatch = state(failed,6,1,"FAILED",null).put("aggregateVersion",7);
                send(broker,channel,mismatch);
                awaitCount(db,"inbox_events",4);
                awaitCount(db,"dead_messages",2);
                assertEquals("IGNORED_STALE",scalar(db,"SELECT outcome FROM inbox_events WHERE event_id=?::uuid",stale.required("eventId").asString()));
                assertEquals(2L,scalar(db,"SELECT count(*) FROM inbox_events WHERE outcome='IGNORED_STALE'"));
                assertEquals("SUCCESS:5:1",scalar(db,"""
                        SELECT sync_status||':'||status_version||':'||desired_version FROM integration_projection WHERE aggregate_id=?::uuid
                        """,aggregate));
                assertEquals(5L,scalar(db,"SELECT aggregate_version FROM event_projection_heads WHERE aggregate_id=?::uuid",aggregate));
                assertEquals("APPLIED",scalar(db,"SELECT outcome FROM inbox_events WHERE event_id=?::uuid",
                        success.required("eventId").asString()));
                assertEquals("AGGREGATE_VERSION_CONFLICT",scalar(db,"SELECT reason_code FROM dead_messages WHERE event_id=?::uuid",
                        conflict.required("eventId").asString()));
                assertEquals("INVALID_EVENT_IDENTITY",scalar(db,"SELECT reason_code FROM dead_messages WHERE event_id=?::uuid",
                        mismatch.required("eventId").asString()));
                assertEquals(retained,scalar(db,alert,key));
                assertEquals(evidence,scalar(db,"SELECT evidence::text FROM alerts WHERE resource_key=?",key));
                assertEquals(0L,scalar(db,"SELECT count(*) FROM integration_projection WHERE sync_status LIKE 'FAILED%'"));
                assertEquals(1L,scalar(db,"SELECT count(*) FROM alerts WHERE resource_key=?",key));
            } finally { AnalyticsRuntimeFixture.stop(process); }
        }
    }

    @Test
    void retainsOneMoodleTargetAcrossReEnrollmentAndResolvesObsoleteFailure() throws Exception {
        var fixture = new AnalyticsRuntimeFixture(directory);
        var database = new BillingSchemaDatabase(directory);
        try (var pg = database.postgres(); var broker = new CoreRecoveryBroker(directory.resolve("rabbit"))) {
            pg.start();
            String host = pg.getHost();
            int port = pg.getMappedPort(5432);
            fixture.migrate(host,port);
            broker.start();
            var process = fixture.launch(host,port,broker);
            try (var db = database.connect(pg,"analytics_db","analytics_runtime");
                 var connection = broker.connect(); var channel = connection.createChannel()) {
                var sample = event("integration-status-changed-v1");
                var data = sample.withObject("/data");
                String logical = data.required("studentId").asString()+":"+UUID.randomUUID();
                String key = "MOODLE:"+logical;
                data.put("target","MOODLE").put("resourceKey",logical);
                var failed = state(sample,4,1,"FAILED_NONRETRYABLE","ACCOUNTING_IDENTITY_CONFLICT");
                send(broker,channel,failed);
                awaitCount(db,"inbox_events",1);
                String readAlert = "SELECT status||':'||severity FROM alerts WHERE resource_key=?";
                assertEquals("OPEN:WARNING",scalar(db,readAlert,key));
                var sameDesired = state(failed,5,1,"RETRYING",null);
                send(broker,channel,sameDesired);
                awaitCount(db,"inbox_events",2);
                assertEquals("OPEN:WARNING",scalar(db,readAlert,key));
                var replacement = state(failed,6,3,"PENDING",null);
                var next = replacement.withObject("/data").put("taskId",UUID.randomUUID().toString())
                        .put("sourceAggregateId",UUID.randomUUID().toString());
                send(broker,channel,replacement);
                awaitCount(db,"inbox_events",3);
                assertEquals("RESOLVED:WARNING",scalar(db,readAlert,key));
                String alertId = (String)scalar(db,"SELECT alert_id::text FROM alerts WHERE resource_key=?",key);
                var reopened = state(replacement,7,3,"FAILED_NONRETRYABLE",null);
                send(broker,channel,reopened);
                send(broker,channel,reopened);
                awaitCount(db,"inbox_events",4);
                assertEquals("OPEN:WARNING",scalar(db,readAlert,key));
                assertEquals(alertId,scalar(db,"SELECT alert_id::text FROM alerts WHERE resource_key=?",key));
                assertEquals(next.required("taskId").asString()+":"+next.required("sourceAggregateId").asString(),
                        scalar(db,"SELECT task_id||':'||source_aggregate_id FROM integration_projection WHERE target='MOODLE' AND resource_key=?",logical));
                assertEquals(1L,scalar(db,"SELECT count(*) FROM integration_projection"));
                assertEquals(1L,scalar(db,"SELECT count(*) FROM alerts"));
                assertEquals(true,scalar(db,"SELECT evidence->'lastErrorCode'='null'::jsonb FROM alerts WHERE resource_key=?",key));
                send(broker,channel,state(failed,8,1,"FAILED","OBSOLETE"));
                awaitCount(db,"dead_messages",1);
                assertEquals(7L,scalar(db,"SELECT status_version FROM integration_projection WHERE resource_key=?",logical));
            } finally { AnalyticsRuntimeFixture.stop(process); }
        }
    }

    static ObjectNode state(ObjectNode base,long version,long desired,String status,String code) {
        var event = base.deepCopy().put("eventId",UUID.randomUUID().toString()).put("aggregateVersion",version);
        var data = event.withObject("/data").put("statusVersion",version).put("desiredVersion",desired).put("syncStatus",status);
        if (code == null) data.putNull("lastErrorCode");
        else data.put("lastErrorCode",code);
        return event;
    }

    private static void send(CoreRecoveryBroker broker,com.rabbitmq.client.Channel channel,ObjectNode event) throws Exception {
        broker.replay(channel,"university.integration.status-changed.v1",properties(event),JSON.writeValueAsBytes(event));
    }
}
