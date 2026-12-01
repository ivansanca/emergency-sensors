package com.emergencias.emergency_sensors.api;

import com.emergencias.emergency_sensors.messaging.event.AlertIncidentType;
import com.emergencias.emergency_sensors.messaging.event.SensorAlert;
import com.emergencias.emergency_sensors.messaging.event.SensorKind;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.emergencias.emergency_sensors.messaging.event.TestAlerts.ALERT_AT;
import static com.emergencias.emergency_sensors.messaging.event.TestAlerts.SANTANDER;
import static com.emergencias.emergency_sensors.messaging.event.TestAlerts.forest;
import static com.emergencias.emergency_sensors.messaging.event.TestAlerts.smoke;
import static com.emergencias.emergency_sensors.messaging.event.TestHotspots.LLANES;
import static com.emergencias.emergency_sensors.messaging.event.TestHotspots.LOS_TOJOS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * Checks the rules of the entry point and that every problem of a request is
 * reported at once, in Spanish.
 */
class SensorAlertValidatorTest {

    private final SensorAlertValidator validator = new SensorAlertValidator(3);

    @Test
    void validAlarmsPass() {
        assertThatCode(() -> validator.validate(List.of(forest("A-1", LOS_TOJOS), smoke("A-2", SANTANDER))))
                .doesNotThrowAnyException();
    }

    @Test
    void alarmOutsideCantabriaIsNotAnInvalidRequest() {
        // The detector drops and counts it; the request itself is correct.
        assertThatCode(() -> validator.validate(List.of(forest("A-1", LLANES)))).doesNotThrowAnyException();
    }

    @Test
    void emptyOrMissingListIsInvalid() {
        assertThat(errors(List.of())).containsExactly("Hay que enviar al menos una alarma");
        assertThat(errors(null)).containsExactly("Hay que enviar al menos una alarma");
    }

    @Test
    void tooManyAlarmsInOneRequestAreRefused() {
        List<SensorAlert> four = List.of(smoke("A-1", SANTANDER), smoke("A-2", SANTANDER),
                smoke("A-3", SANTANDER), smoke("A-4", SANTANDER));

        assertThat(errors(four)).containsExactly(
                "Se pueden enviar como mucho 3 alarmas por petición y han llegado 4");
    }

    @Test
    void everyMissingFieldIsReportedWithItsPosition() {
        SensorAlert empty = new SensorAlert(null, " ", null, null, null, null, null, null);

        assertThat(errors(List.of(smoke("A-1", SANTANDER), empty))).containsExactly(
                "[1].alertId: es obligatorio",
                "[1].sensorId: es obligatorio",
                "[1].sensorKind: es obligatorio (FOREST_GAS, SMOKE, MULTI, HEAT)",
                "[1].incidentType: es obligatorio (FOREST_FIRE, STRUCTURE_FIRE)",
                "[1].latitude: es obligatoria",
                "[1].longitude: es obligatoria",
                "[1].alertAt: es obligatorio (ISO 8601, por ejemplo 2026-03-21T10:15:00Z)");
    }

    @Test
    void nullAlarmIsReported() {
        List<SensorAlert> withNull = new ArrayList<>(Arrays.asList(smoke("A-1", SANTANDER), null));

        assertThat(errors(withNull)).containsExactly("[1]: la alarma está vacía");
    }

    @Test
    void coordinatesOutOfRangeAreInvalid() {
        SensorAlert alert = new SensorAlert("A-1", "S-1", SensorKind.HEAT, AlertIncidentType.STRUCTURE_FIRE,
                91.0, -181.0, ALERT_AT, null);

        assertThat(errors(List.of(alert))).containsExactly(
                "[0].latitude: debe estar entre -90 y 90",
                "[0].longitude: debe estar entre -180 y 180");
    }

    @Test
    void repeatedIdInTheSameRequestIsInvalid() {
        assertThat(errors(List.of(smoke("A-1", SANTANDER), forest("A-1", LOS_TOJOS))))
                .containsExactly("[1].alertId: A-1 está repetido en la petición");
    }

    @Test
    void tooLongIdsAreInvalid() {
        String longId = "x".repeat(SensorAlertValidator.MAX_ID_LENGTH + 1);
        SensorAlert alert = new SensorAlert(longId, longId, SensorKind.SMOKE, AlertIncidentType.STRUCTURE_FIRE,
                SANTANDER.latitude(), SANTANDER.longitude(), ALERT_AT, null);

        assertThat(errors(List.of(alert))).containsExactly(
                "[0].alertId: no puede tener más de 100 caracteres",
                "[0].sensorId: no puede tener más de 100 caracteres");
    }

    @Test
    void readingsMustBeNamedNumbers() {
        Map<String, Double> readings = new HashMap<>();
        readings.put("co_ppm", null);
        readings.put(" ", 3.0);
        readings.put("temp_c", Double.POSITIVE_INFINITY);
        SensorAlert alert = new SensorAlert("A-1", "S-1", SensorKind.MULTI, AlertIncidentType.STRUCTURE_FIRE,
                SANTANDER.latitude(), SANTANDER.longitude(), ALERT_AT, readings);

        assertThat(errors(List.of(alert))).containsExactlyInAnyOrder(
                "[0].readings.co_ppm: debe ser un número",
                "[0].readings: hay un valor sin nombre",
                "[0].readings.temp_c: debe ser un número");
    }

    @Test
    void tooManyReadingsAreInvalid() {
        Map<String, Double> readings = new HashMap<>();
        for (int i = 0; i <= SensorAlertValidator.MAX_READINGS; i++) {
            readings.put("r" + i, (double) i);
        }
        SensorAlert alert = new SensorAlert("A-1", "S-1", SensorKind.MULTI, AlertIncidentType.STRUCTURE_FIRE,
                SANTANDER.latitude(), SANTANDER.longitude(), ALERT_AT, readings);

        assertThat(errors(List.of(alert))).containsExactly("[0].readings: como mucho 20 valores");
    }

    private List<String> errors(List<SensorAlert> alerts) {
        InvalidSensorAlertsException exception =
                catchThrowableOfType(InvalidSensorAlertsException.class, () -> validator.validate(alerts));
        assertThat(exception).isNotNull();
        return exception.getErrors();
    }
}
