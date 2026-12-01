package com.emergencias.emergency_sensors.api;

import com.emergencias.emergency_sensors.messaging.event.AlertIncidentType;
import com.emergencias.emergency_sensors.messaging.event.SensorAlert;
import com.emergencias.emergency_sensors.messaging.event.SensorKind;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Checks the alarms of a request before any of them is published, so that an
 * invalid request publishes nothing.
 * <p>
 * Values that Jackson cannot read (an unknown sensor kind, a date that is not
 * ISO 8601, text where a number goes) never get here: they are reported by
 * {@link ApiExceptionHandler}. Each problem names the alarm by its position,
 * as in JSON ({@code [0].sensorId}), because the id itself may be the problem.
 * The position in Cantabria is not checked: an alarm outside is a fact the
 * detector counts, not a malformed request.
 */
public class SensorAlertValidator {

    static final int MAX_ID_LENGTH = 100;
    static final int MAX_READINGS = 20;

    private static final String SENSOR_KINDS = names(SensorKind.values());
    private static final String INCIDENT_TYPES = names(AlertIncidentType.values());

    private final int maxBatchSize;

    public SensorAlertValidator(int maxBatchSize) {
        this.maxBatchSize = maxBatchSize;
    }

    public void validate(List<SensorAlert> alerts) {
        if (alerts == null || alerts.isEmpty()) {
            throw new InvalidSensorAlertsException(List.of("Hay que enviar al menos una alarma"));
        }
        if (alerts.size() > maxBatchSize) {
            throw new InvalidSensorAlertsException(List.of("Se pueden enviar como mucho "
                    + maxBatchSize + " alarmas por petición y han llegado " + alerts.size()));
        }

        List<String> errors = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < alerts.size(); i++) {
            String at = "[" + i + "]";
            SensorAlert alert = alerts.get(i);
            if (alert == null) {
                errors.add(at + ": la alarma está vacía");
                continue;
            }

            identifier(errors, at + ".alertId", alert.alertId());
            if (alert.alertId() != null && !alert.alertId().isBlank() && !ids.add(alert.alertId())) {
                errors.add(at + ".alertId: " + alert.alertId() + " está repetido en la petición");
            }
            identifier(errors, at + ".sensorId", alert.sensorId());
            if (alert.sensorKind() == null) {
                errors.add(at + ".sensorKind: es obligatorio (" + SENSOR_KINDS + ")");
            }
            if (alert.incidentType() == null) {
                errors.add(at + ".incidentType: es obligatorio (" + INCIDENT_TYPES + ")");
            }
            coordinate(errors, at + ".latitude", alert.latitude(), 90);
            coordinate(errors, at + ".longitude", alert.longitude(), 180);
            if (alert.alertAt() == null) {
                errors.add(at + ".alertAt: es obligatorio (ISO 8601, por ejemplo 2026-03-21T10:15:00Z)");
            }
            readings(errors, at + ".readings", alert.readings());
        }

        if (!errors.isEmpty()) {
            throw new InvalidSensorAlertsException(errors);
        }
    }

    private static void identifier(List<String> errors, String field, String value) {
        if (value == null || value.isBlank()) {
            errors.add(field + ": es obligatorio");
        } else if (value.length() > MAX_ID_LENGTH) {
            errors.add(field + ": no puede tener más de " + MAX_ID_LENGTH + " caracteres");
        }
    }

    private static void coordinate(List<String> errors, String field, Double value, int limit) {
        if (value == null) {
            errors.add(field + ": es obligatoria");
        } else if (value < -limit || value > limit) {
            errors.add(field + ": debe estar entre -" + limit + " y " + limit);
        }
    }

    private static void readings(List<String> errors, String field, Map<String, Double> readings) {
        if (readings == null) {
            return;
        }
        if (readings.size() > MAX_READINGS) {
            errors.add(field + ": como mucho " + MAX_READINGS + " valores");
        }
        readings.forEach((name, value) -> {
            if (name == null || name.isBlank()) {
                errors.add(field + ": hay un valor sin nombre");
            } else if (value == null || !Double.isFinite(value)) {
                errors.add(field + "." + name + ": debe ser un número");
            }
        });
    }

    private static String names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).collect(Collectors.joining(", "));
    }
}
