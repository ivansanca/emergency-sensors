package com.emergencias.emergency_sensors.messaging.event;

import com.emergencias.emergency_sensors.detection.Decision;
import com.emergencias.emergency_sensors.detection.MunicipalityLocator;
import com.emergencias.emergency_sensors.detection.SensorAlertEvaluator;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Arrays;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins this service's copy of the {@code emergency-events} contract to the
 * one in the core service ({@code IncidentEvent} in
 * {@code emergency-management}, schema version 1). If the core changes its
 * contract, this test and {@link IncidentEvent} must change with it.
 */
class IncidentEventContractTest {

    /** Fields of the core's IncidentEvent, schema version 1. */
    private static final String[] CORE_FIELDS = {
            "schemaVersion", "id", "type", "severity", "zoneCode",
            "latitude", "longitude", "occurredAt", "source", "description"
    };

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    @Test
    void jsonHasExactlyTheFieldsOfTheCoreContract() {
        Map<String, Object> json = toJson(event("39086"));

        assertThat(json.keySet())
                .containsExactlyInAnyOrder(CORE_FIELDS);
    }

    @Test
    void valuesHaveTheFormatTheCoreReads() {
        Map<String, Object> json = toJson(event("39086"));

        assertThat(json.get("schemaVersion")).isEqualTo(1);
        assertThat(json.get("severity")).isEqualTo(0);
        assertThat(json.get("occurredAt")).isEqualTo("2026-11-22T03:02:00Z");
        assertThat(json.get("source")).isEqualTo("FIRMS");
    }

    @Test
    void missingZoneCodeIsSentAsNull() {
        Map<String, Object> json = toJson(event(null));

        assertThat(json).containsEntry("zoneCode", null);
    }

    @Test
    void schemaVersionAndSourcesMatchTheCore() {
        assertThat(IncidentEvent.CURRENT_SCHEMA_VERSION).isEqualTo(1);
        assertThat(Arrays.stream(IncidentSource.values()).map(Enum::name))
                .containsExactly("MANUAL", "FIRMS", "SENSOR");
    }

    /**
     * The events built from sensor alarms follow the same contract and use
     * the values the core accepts: the source SENSOR, its incident types and
     * a severity within the scale of each type (the core has rules for IGP 0
     * forest fires and level 1 structure fires).
     */
    @Test
    void alarmEventsFollowTheCoreContract() {
        SensorAlertEvaluator evaluator = new SensorAlertEvaluator(MunicipalityLocator.load(
                new ClassPathResource("geo/cantabria-municipios.geojson"), jsonMapper));

        Map<String, Object> forest = toJson(accepted(evaluator.evaluate(
                TestAlerts.forest("ALERT-1", TestHotspots.LOS_TOJOS))));
        Map<String, Object> structure = toJson(accepted(evaluator.evaluate(
                TestAlerts.smoke("ALERT-2", TestAlerts.SANTANDER))));
        Map<String, Object> shared = toJson(accepted(evaluator.evaluate(
                TestAlerts.forest("ALERT-3", TestHotspots.CAMPOO_CABUERNIGA))));

        assertThat(forest.keySet()).containsExactlyInAnyOrder(CORE_FIELDS);
        assertThat(forest).containsEntry("id", "ALERT-1")
                .containsEntry("type", "FOREST_FIRE")
                .containsEntry("severity", 0)
                .containsEntry("source", "SENSOR")
                .containsEntry("occurredAt", "2026-03-21T00:24:46Z");
        assertThat(structure).containsEntry("type", "STRUCTURE_FIRE")
                .containsEntry("severity", 1)
                .containsEntry("zoneCode", "39075");
        assertThat(shared.keySet()).containsExactlyInAnyOrder(CORE_FIELDS);
        assertThat(shared).containsEntry("zoneCode", null);
    }

    private static IncidentEvent accepted(Decision decision) {
        assertThat(decision).isInstanceOf(Decision.Accepted.class);
        return ((Decision.Accepted) decision).event();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toJson(IncidentEvent event) {
        return jsonMapper.readValue(jsonMapper.writeValueAsString(event), Map.class);
    }

    private static IncidentEvent event(String zoneCode) {
        return new IncidentEvent(
                IncidentEvent.CURRENT_SCHEMA_VERSION, "FIRMS-abc", "FOREST_FIRE", 0, zoneCode,
                43.10741, -4.19757, Instant.parse("2026-11-22T03:02:00Z"),
                IncidentSource.FIRMS, "Foco detectado por satélite");
    }
}
