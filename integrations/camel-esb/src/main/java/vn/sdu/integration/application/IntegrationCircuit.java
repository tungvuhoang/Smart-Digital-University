package vn.sdu.integration.application;

import java.time.Clock;
import java.time.Instant;

public final class IntegrationCircuit {
    private final Clock clock;
    private Instant opensUntil;
    private int consecutiveFailures;
    private long generation;
    private boolean probing;
    private Boolean lastConnectivityFailure;

    public IntegrationCircuit(Clock clock) {
        this.clock = clock;
    }

    public synchronized Admission admit() {
        if (opensUntil == null) return new Admission(generation, false);
        if (probing || clock.instant().isBefore(opensUntil)) return null;
        probing = true;
        return new Admission(generation, true);
    }

    public synchronized void finish(Admission admission, Boolean transientConnectivityFailure) {
        if (generation != admission.generation()) return;
        if (admission.probe()) probing = false;
        if (transientConnectivityFailure == null) return;
        lastConnectivityFailure = transientConnectivityFailure;
        if (Boolean.FALSE.equals(transientConnectivityFailure)) {
            consecutiveFailures = 0;
            if (admission.probe()) {
                opensUntil = null;
                generation++;
            }
        } else if (admission.probe() || ++consecutiveFailures >= 5) {
            opensUntil = clock.instant().plusSeconds(60);
            generation++;
        }
    }

    public synchronized int state() {
        if (opensUntil == null) return 0;
        return clock.instant().isBefore(opensUntil) ? 1 : 2;
    }

    public synchronized String healthStatus() {
        if (opensUntil != null || Boolean.TRUE.equals(lastConnectivityFailure)) return "DEGRADED";
        return lastConnectivityFailure == null ? "UNKNOWN" : "UP";
    }

    public record Admission(long generation, boolean probe) {}
}
