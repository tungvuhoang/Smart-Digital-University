package vn.sdu.integration.application;

import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import vn.sdu.integration.adapters.moodle.MoodleClient;
import vn.sdu.integration.adapters.persistence.MoodleMappingStore;
import vn.sdu.integration.adapters.persistence.MoodleMappingStore.Entity;
import vn.sdu.integration.adapters.persistence.MoodleMappingStore.Mapping;
import vn.sdu.integration.domain.AuditReason;

@Service
@ConditionalOnProperty(name = "MOODLE_BASE_URL")
public class MoodleMappingService {
    private final MoodleClient remote;
    private final MoodleMappingStore store;

    public MoodleMappingService(MoodleClient remote, MoodleMappingStore store) {
        this.remote = remote;
        this.store = store;
    }

    public Mapping put(Entity entity, UUID internalId, long externalId, Long ifMatch, String actor, String reason,
                       UUID correlationId) {
        if (externalId < 1 || externalId > 9_007_199_254_740_991L || actor.isBlank() || actor.length() > 500
                || !AuditReason.valid(reason) || reason.isBlank()
                || (ifMatch != null && ifMatch < 1)) {
            throw new IllegalArgumentException("Invalid Moodle mapping command");
        }
        store.checkPrecondition(remote.instance(), entity, internalId, ifMatch);
        switch (entity) {
            case STUDENT -> remote.verifyUser(externalId);
            case SECTION -> remote.verifyCourse(externalId);
        }
        return store.saveVerified(remote.instance(), entity, internalId, externalId, ifMatch, actor, reason, correlationId);
    }
}
