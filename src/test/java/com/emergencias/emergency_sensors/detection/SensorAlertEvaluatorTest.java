package com.emergencias.emergency_sensors.detection;

import com.emergencias.emergency_sensors.messaging.event.AlertIncidentType;
import com.emergencias.emergency_sensors.messaging.event.IncidentEvent;
import com.emergencias.emergency_sensors.messaging.event.IncidentSource;
import com.emergencias.emergency_sensors.messaging.event.SensorAlert;
import com.emergencias.emergency_sensors.messaging.event.SensorKind;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;

import static com.emergencias.emergency_sensors.messaging.event.TestAlerts.ALERT_AT;
import static com.emergencias.emergency_sensors.messaging.event.TestAlerts.SANTANDER;
import static com.emergencias.emergency_sensors.messaging.event.TestAlerts.forest;
import static com.emergencias.emergency_sensors.messaging.event.TestAlerts.smoke;
import static com.emergencias.emergency_sensors.messaging.event.TestHotspots.CAMPOO_CABUERNIGA;
import static com.emergencias.emergency_sensors.messaging.event.TestHotspots.LLANES;
import static com.emergencias.emergency_sensors.messaging.event.TestHotspots.LOS_TOJOS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Checks the event built for each kind of alarm and the only filter, the
 * place, against the real IGN boundaries.
 */
class SensorAlertEvaluatorTest {

    private static final MunicipalityLocator LOCATOR = MunicipalityLocator.load(
            new ClassPathResource("geo/cantabria-municipios.geojson"),
            JsonMapper.builder().build());

    private final SensorAlertEvaluator evaluator = new SensorAlertEvaluator(LOCATOR);

    @Test
    void forestAlarmBecomesAForestFireAtIgp0() {
        IncidentEvent event = accepted(evaluator.evaluate(forest("A-1", LOS_TOJOS)));

        assertThat(event.schemaVersion()).isEqualTo(IncidentEvent.CURRENT_SCHEMA_VERSION);
        assertThat(event.id()).isEqualTo("A-1");
        assertThat(event.type()).isEqualTo("FOREST_FIRE");
        assertThat(event.severity()).isZero();
        assertThat(event.zoneCode()).isEqualTo("39086");
        assertThat(event.latitude()).isEqualTo(LOS_TOJOS.latitude());
        assertThat(event.longitude()).isEqualTo(LOS_TOJOS.longitude());
        assertThat(event.occurredAt()).isEqualTo(ALERT_AT);
        assertThat(event.source()).isEqualTo(IncidentSource.SENSOR);
        assertThat(event.description()).isEqualTo("Alarma de sensor de gas forestal FG-A-1 en Los Tojos.");
    }

    @Test
    void structureAlarmBecomesAStructureFireAtLevel1() {
        IncidentEvent event = accepted(evaluator.evaluate(smoke("A-2", SANTANDER)));

        assertThat(event.type()).isEqualTo("STRUCTURE_FIRE");
        assertThat(event.severity()).isEqualTo(1);
        assertThat(event.zoneCode()).isEqualTo("39075");
        assertThat(event.description()).isEqualTo("Alarma de detector de humo SM-A-2 en Santander.");
    }

    @Test
    void everySensorKindHasASpanishName() {
        for (SensorKind kind : SensorKind.values()) {
            SensorAlert alert = new SensorAlert("A-" + kind, "S-1", kind, AlertIncidentType.STRUCTURE_FIRE,
                    SANTANDER.latitude(), SANTANDER.longitude(), ALERT_AT, null);

            assertThat(accepted(evaluator.evaluate(alert)).description())
                    .startsWith("Alarma de " + kind.spanishName() + " S-1");
        }
    }

    @Test
    void alarmOutsideCantabriaIsDropped() {
        assertThat(evaluator.evaluate(forest("A-3", LLANES)))
                .isEqualTo(new Decision.Discarded(DiscardReason.OUTSIDE_CANTABRIA, null));
    }

    @Test
    void alarmInTheSharedCommunityKeepsOnlyItsCoordinates() {
        IncidentEvent event = accepted(evaluator.evaluate(forest("A-4", CAMPOO_CABUERNIGA)));

        // No zone in the core's graph: the core places it by its coordinates.
        assertThat(event.zoneCode()).isNull();
        assertThat(event.latitude()).isEqualTo(CAMPOO_CABUERNIGA.latitude());
        assertThat(event.description()).endsWith("en Comunidad de Campoo y Cabuérniga.");
    }

    @Test
    void oldAlarmIsStillAccepted() {
        SensorAlert old = new SensorAlert("A-5", "S-5", SensorKind.HEAT, AlertIncidentType.STRUCTURE_FIRE,
                SANTANDER.latitude(), SANTANDER.longitude(), Instant.parse("2020-01-01T00:00:00Z"), null);

        assertThat(evaluator.evaluate(old)).isInstanceOf(Decision.Accepted.class);
    }

    @Test
    void alarmWithoutIdOrPositionIsInvalid() {
        SensorAlert complete = forest("A-6", LOS_TOJOS);
        SensorAlert withoutId = new SensorAlert(" ", complete.sensorId(), complete.sensorKind(),
                complete.incidentType(), complete.latitude(), complete.longitude(), complete.alertAt(), null);
        SensorAlert withoutPosition = new SensorAlert(complete.alertId(), complete.sensorId(),
                complete.sensorKind(), complete.incidentType(), null, complete.longitude(),
                complete.alertAt(), null);

        assertThatThrownBy(() -> evaluator.evaluate(null)).isInstanceOf(InvalidSensorAlertException.class);
        assertThatThrownBy(() -> evaluator.evaluate(withoutId))
                .isInstanceOf(InvalidSensorAlertException.class)
                .hasMessage("La alarma no tiene identificador");
        assertThatThrownBy(() -> evaluator.evaluate(withoutPosition))
                .isInstanceOf(InvalidSensorAlertException.class)
                .hasMessageContaining("A-6");
    }

    @Test
    void eachRequiredFieldIsChecked() {
        SensorAlert c = forest("A-7", LOS_TOJOS);
        List<SensorAlert> incomplete = List.of(
                new SensorAlert(c.alertId(), null, c.sensorKind(), c.incidentType(), c.latitude(), c.longitude(), c.alertAt(), null),
                new SensorAlert(c.alertId(), c.sensorId(), null, c.incidentType(), c.latitude(), c.longitude(), c.alertAt(), null),
                new SensorAlert(c.alertId(), c.sensorId(), c.sensorKind(), null, c.latitude(), c.longitude(), c.alertAt(), null),
                new SensorAlert(c.alertId(), c.sensorId(), c.sensorKind(), c.incidentType(), c.latitude(), null, c.alertAt(), null),
                new SensorAlert(c.alertId(), c.sensorId(), c.sensorKind(), c.incidentType(), c.latitude(), c.longitude(), null, null));

        for (SensorAlert alert : incomplete) {
            assertThatThrownBy(() -> evaluator.evaluate(alert)).isInstanceOf(InvalidSensorAlertException.class);
        }
    }

    @Test
    void severityIsTheLowestOfEachType() {
        assertThat(SensorAlertEvaluator.severity(AlertIncidentType.FOREST_FIRE)).isZero();
        assertThat(SensorAlertEvaluator.severity(AlertIncidentType.STRUCTURE_FIRE)).isEqualTo(1);
    }

    private static IncidentEvent accepted(Decision decision) {
        assertThat(decision).isInstanceOf(Decision.Accepted.class);
        return ((Decision.Accepted) decision).event();
    }
}
