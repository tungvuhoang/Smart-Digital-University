package vn.sdu.integration.application;

import java.time.Clock;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
public final class IntegrationCircuits {
    private final Map<String, IntegrationCircuit> circuits;

    public IntegrationCircuits(ObjectProvider<Clock> clocks) {
        var clock = clocks.getIfAvailable(Clock::systemUTC);
        circuits = Map.of("MOODLE", new IntegrationCircuit(clock), "ACCOUNTING", new IntegrationCircuit(clock));
    }

    public IntegrationCircuit forTarget(String target) {
        return circuits.get(target);
    }
}
