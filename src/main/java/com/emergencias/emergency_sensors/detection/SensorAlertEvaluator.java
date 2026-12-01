package com.emergencias.emergency_sensors.detection;

import com.emergencias.emergency_sensors.messaging.event.AlertIncidentType;
import com.emergencias.emergency_sensors.messaging.event.IncidentEvent;
import com.emergencias.emergency_sensors.messaging.event.IncidentSource;
import com.emergencias.emergency_sensors.messaging.event.SensorAlert;

import java.util.Optional;

/**
 * Decides whether a sensor alarm is sent to the core and builds its event.
 * <p>
 * The sensor has already decided that there is a fire, so the only filter is
 * the place: an alarm outside Cantabria is dropped and counted. There is no
 * age limit, unlike the hotspots: a network sends each alarm once, when it is
 * raised, and replaying past alarms is how the system is tested.
 * <p>
 * The severity is the lowest of each type (IGP 0 for forest fires, level 1
 * for structure fires, whose scale has no 0), as with the satellite: a sensor
 * only knows that something is burning, and the operators set the level. The
 * event keeps the alarm id, so an alarm sent twice produces the same event and
 * the core ignores the copy.
 * <p>
 * Like {@link HotspotEvaluator}, it has no state and does not depend on Spring
 * or Kafka.
 */
public class SensorAlertEvaluator {

    static final int FOREST_FIRE_SEVERITY = 0;
    static final int STRUCTURE_FIRE_SEVERITY = 1;

    private final MunicipalityLocator municipalities;

    public SensorAlertEvaluator(MunicipalityLocator municipalities) {
        this.municipalities = municipalities;
    }

    public Decision evaluate(SensorAlert alert) {
        requireFields(alert);

        Optional<Municipality> municipality =
                municipalities.locate(alert.latitude(), alert.longitude());
        if (municipality.isEmpty()) {
            return new Decision.Discarded(DiscardReason.OUTSIDE_CANTABRIA, null);
        }

        return new Decision.Accepted(toEvent(alert, municipality.get()));
    }

    private static IncidentEvent toEvent(SensorAlert alert, Municipality municipality) {
        return new IncidentEvent(
                IncidentEvent.CURRENT_SCHEMA_VERSION,
                alert.alertId(),
                alert.incidentType().name(),
                severity(alert.incidentType()),
                municipality.zoneCode(),
                alert.latitude(),
                alert.longitude(),
                alert.alertAt(),
                IncidentSource.SENSOR,
                description(alert, municipality));
    }

    static int severity(AlertIncidentType type) {
        return switch (type) {
            case FOREST_FIRE -> FOREST_FIRE_SEVERITY;
            case STRUCTURE_FIRE -> STRUCTURE_FIRE_SEVERITY;
        };
    }

    /** E.g. "Alarma de detector de humo SM-39075-11867c en Santander." */
    static String description(SensorAlert alert, Municipality municipality) {
        return "Alarma de " + alert.sensorKind().spanishName() + " " + alert.sensorId()
                + " en " + municipality.name() + ".";
    }

    private static void requireFields(SensorAlert alert) {
        if (alert == null || isBlank(alert.alertId())) {
            throw new InvalidSensorAlertException("La alarma no tiene identificador");
        }
        if (isBlank(alert.sensorId()) || alert.sensorKind() == null || alert.incidentType() == null
                || alert.latitude() == null || alert.longitude() == null || alert.alertAt() == null) {
            throw new InvalidSensorAlertException("A la alarma " + alert.alertId()
                    + " le falta el sensor, el tipo, la posición o la hora");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
