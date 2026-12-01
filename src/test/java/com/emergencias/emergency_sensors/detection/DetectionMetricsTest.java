package com.emergencias.emergency_sensors.detection;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Checks that the detector counts each result in its own counter.
 */
class DetectionMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final DetectionMetrics metrics = new DetectionMetrics(registry);

    @Test
    void everyResultStartsAtZero() {
        assertThat(count(DetectionMetrics.ACCEPTED)).isZero();
        Arrays.stream(DiscardReason.values())
                .forEach(reason -> assertThat(count(reason.tag())).isZero());
    }

    @Test
    void countsAcceptedAndDiscardedHotspotsSeparately() {
        metrics.record(new Decision.Accepted(null));
        metrics.record(new Decision.Discarded(DiscardReason.STATIC_HEAT_SOURCE, "Mill"));
        metrics.record(new Decision.Discarded(DiscardReason.STATIC_HEAT_SOURCE, "Mill"));

        assertThat(count(DetectionMetrics.ACCEPTED)).isEqualTo(1);
        assertThat(count("static_heat_source")).isEqualTo(2);
        assertThat(count("outside_cantabria")).isZero();
    }

    @Test
    void alarmsAreCountedInTheirOwnMetricWithTheirOnlyReason() {
        DetectionMetrics alerts = DetectionMetrics.forAlerts(registry);

        alerts.record(new Decision.Accepted(null));
        alerts.record(new Decision.Discarded(DiscardReason.OUTSIDE_CANTABRIA, null));

        assertThat(alertCount(DetectionMetrics.ACCEPTED)).isEqualTo(1);
        assertThat(alertCount("outside_cantabria")).isEqualTo(1);
        assertThat(registry.find(DetectionMetrics.ALERT_METRIC).tag(DetectionMetrics.TAG, "too_old").counter())
                .isNull();
        // The hotspot counters are untouched.
        assertThat(count(DetectionMetrics.ACCEPTED)).isZero();
    }

    @Test
    void reasonTheDetectorDoesNotUseIsABug() {
        DetectionMetrics alerts = DetectionMetrics.forAlerts(registry);

        assertThatThrownBy(() -> alerts.record(new Decision.Discarded(DiscardReason.TOO_OLD, null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private double alertCount(String result) {
        return registry.get(DetectionMetrics.ALERT_METRIC)
                .tag(DetectionMetrics.TAG, result)
                .counter()
                .count();
    }

    private double count(String result) {
        return registry.get(DetectionMetrics.METRIC)
                .tag(DetectionMetrics.TAG, result)
                .counter()
                .count();
    }
}
