package com.emergencias.emergency_sensors.detection;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Counts what a detector evaluates, by result: {@code accepted} or the reason
 * it was dropped.
 * <ul>
 *   <li>{@code sensors.detector.hotspots}: satellite hotspots, dropped for
 *   {@code low_confidence}, {@code too_old}, {@code static_heat_source} or
 *   {@code outside_cantabria}.</li>
 *   <li>{@code sensors.detector.alerts}: sensor alarms, dropped only for
 *   {@code outside_cantabria}.</li>
 * </ul>
 * Every counter is registered at startup, so a reason that never happened
 * shows 0 instead of being missing. These figures say how much each filter
 * removes, which is what has to be checked when tuning them.
 */
public class DetectionMetrics {

    static final String METRIC = "sensors.detector.hotspots";
    static final String ALERT_METRIC = "sensors.detector.alerts";
    static final String TAG = "result";
    static final String ACCEPTED = "accepted";

    private final Counter acceptedCounter;
    private final Map<DiscardReason, Counter> discarded = new EnumMap<>(DiscardReason.class);

    /** Metrics of the hotspot detector. */
    public DetectionMetrics(MeterRegistry registry) {
        this(registry, METRIC, "Hotspots evaluated by the fire detector",
                EnumSet.allOf(DiscardReason.class));
    }

    private DetectionMetrics(
            MeterRegistry registry, String metric, String description, Set<DiscardReason> reasons) {

        acceptedCounter = counter(registry, metric, description, ACCEPTED);
        for (DiscardReason reason : reasons) {
            discarded.put(reason, counter(registry, metric, description, reason.tag()));
        }
    }

    /** Metrics of the alarm detector, which only filters by place. */
    public static DetectionMetrics forAlerts(MeterRegistry registry) {
        return new DetectionMetrics(registry, ALERT_METRIC, "Sensor alarms evaluated by the alarm detector",
                EnumSet.of(DiscardReason.OUTSIDE_CANTABRIA));
    }

    public void record(Decision decision) {
        if (decision instanceof Decision.Discarded discard) {
            Counter counter = discarded.get(discard.reason());
            if (counter == null) {
                // A detector reporting a reason it does not use is a bug.
                throw new IllegalArgumentException("Motivo de descarte no registrado: " + discard.reason());
            }
            counter.increment();
        } else {
            acceptedCounter.increment();
        }
    }

    private static Counter counter(
            MeterRegistry registry, String metric, String description, String result) {

        return Counter.builder(metric)
                .description(description)
                .tag(TAG, result)
                .register(registry);
    }
}
