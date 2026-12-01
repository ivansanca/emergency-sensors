package com.emergencias.emergency_sensors.messaging.event;

import com.emergencias.emergency_sensors.messaging.event.TestHotspots.Place;

import java.time.Instant;
import java.util.Map;

/**
 * Sensor alarms shared by the tests of the entry point and the alarm
 * detector. The places come from {@link TestHotspots}, plus one in a town.
 */
public final class TestAlerts {

    /** City centre of Santander (39075). */
    public static final Place SANTANDER = new Place(43.4623, -3.8100);

    public static final Instant ALERT_AT = Instant.parse("2026-03-21T00:24:46Z");

    private TestAlerts() {
    }

    /** Forest gas node in the given place. */
    public static SensorAlert forest(String alertId, Place place) {
        return new SensorAlert(alertId, "FG-" + alertId, SensorKind.FOREST_GAS,
                AlertIncidentType.FOREST_FIRE, place.latitude(), place.longitude(), ALERT_AT,
                Map.of("co_ppm", 41.5));
    }

    /** Smoke detector in the given place, without readings. */
    public static SensorAlert smoke(String alertId, Place place) {
        return new SensorAlert(alertId, "SM-" + alertId, SensorKind.SMOKE,
                AlertIncidentType.STRUCTURE_FIRE, place.latitude(), place.longitude(), ALERT_AT, null);
    }
}
