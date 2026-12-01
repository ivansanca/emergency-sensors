package com.emergencias.emergency_sensors.integration;

import com.emergencias.emergency_sensors.messaging.config.KafkaTopics;
import com.emergencias.emergency_sensors.messaging.event.SensorAlert;
import com.emergencias.emergency_sensors.messaging.event.TestAlerts;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.emergencias.emergency_sensors.messaging.event.TestAlerts.SANTANDER;
import static com.emergencias.emergency_sensors.messaging.event.TestHotspots.CAMPOO_CABUERNIGA;
import static com.emergencias.emergency_sensors.messaging.event.TestHotspots.LLANES;
import static com.emergencias.emergency_sensors.messaging.event.TestHotspots.LOS_TOJOS;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the whole alarm path against a real broker: an alarm sent to
 * {@code POST /api/sensor-alerts} is stored in {@code sensor-iot-alerts}
 * keyed by its sensor, and the alarm detector turns it into an event of
 * {@code emergency-events}, drops it, or sends it to the dead letter topic.
 * <p>
 * To prove that an alarm was dropped without waiting an arbitrary time, it is
 * sent by the same sensor as a valid alarm sent right after it: both share the
 * key and therefore the partition, so once the second event has arrived the
 * first alarm has already been processed.
 */
@IntegrationTest
class SensorAlertsIntegrationTest {

    private final HttpClient http = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private KafkaContainer kafka;

    @Autowired
    private KafkaAdmin kafkaAdmin;

    @Test
    void alarmTopicsAreCreated() {
        Map<String, TopicDescription> topics =
                kafkaAdmin.describeTopics(KafkaTopics.SENSOR_ALERTS, KafkaTopics.SENSOR_ALERTS_DLT);

        assertThat(topics.get(KafkaTopics.SENSOR_ALERTS).partitions()).hasSize(6);
        assertThat(topics.get(KafkaTopics.SENSOR_ALERTS_DLT).partitions()).hasSize(1);
    }

    @Test
    void forestAlarmIsStoredKeyedBySensorAndReachesTheCore() throws Exception {
        SensorAlert alert = TestAlerts.forest("IT-ALERT-forest", LOS_TOJOS);

        HttpResponse<String> response = post(List.of(alert));

        assertThat(response.statusCode()).isEqualTo(202);
        assertThat(response.body()).contains("\"accepted\":[\"IT-ALERT-forest\"]");
        try (TopicReader reader = reader()) {
            ConsumerRecord<String, String> stored = reader.awaitFirst(KafkaTopics.SENSOR_ALERTS, alert.sensorId());
            assertThat(stored.value()).contains("\"alertId\":\"IT-ALERT-forest\"");

            String event = reader.awaitFirst(KafkaTopics.EMERGENCY_EVENTS, alert.alertId()).value();
            assertThat(event)
                    .contains("\"id\":\"IT-ALERT-forest\"")
                    .contains("\"type\":\"FOREST_FIRE\"")
                    .contains("\"severity\":0")
                    .contains("\"zoneCode\":\"39086\"")
                    .contains("\"source\":\"SENSOR\"")
                    .contains("\"occurredAt\":\"2026-03-21T00:24:46Z\"");
        }
    }

    @Test
    void structureAlarmIsALevel1StructureFire() throws Exception {
        SensorAlert alert = TestAlerts.smoke("IT-ALERT-smoke", SANTANDER);

        assertThat(post(List.of(alert)).statusCode()).isEqualTo(202);

        try (TopicReader reader = reader()) {
            assertThat(reader.awaitFirst(KafkaTopics.EMERGENCY_EVENTS, alert.alertId()).value())
                    .contains("\"type\":\"STRUCTURE_FIRE\"")
                    .contains("\"severity\":1")
                    .contains("\"zoneCode\":\"39075\"")
                    .contains("Alarma de detector de humo SM-IT-ALERT-smoke en Santander.");
        }
    }

    @Test
    void alarmInTheSharedCommunityGoesWithoutZoneCode() throws Exception {
        SensorAlert alert = TestAlerts.forest("IT-ALERT-campoo", CAMPOO_CABUERNIGA);

        assertThat(post(List.of(alert)).statusCode()).isEqualTo(202);

        try (TopicReader reader = reader()) {
            assertThat(reader.awaitFirst(KafkaTopics.EMERGENCY_EVENTS, alert.alertId()).value())
                    .contains("\"zoneCode\":null")
                    .contains("\"latitude\":" + CAMPOO_CABUERNIGA.latitude());
        }
    }

    @Test
    void alarmOutsideCantabriaIsNotSentToTheCore() throws Exception {
        SensorAlert outside = sameSensor(TestAlerts.forest("IT-ALERT-llanes", LLANES), "FG-IT-order");
        SensorAlert inside = sameSensor(TestAlerts.forest("IT-ALERT-after-llanes", LOS_TOJOS), "FG-IT-order");

        assertThat(post(List.of(outside, inside)).statusCode()).isEqualTo(202);

        try (TopicReader reader = reader()) {
            reader.awaitFirst(KafkaTopics.EMERGENCY_EVENTS, inside.alertId());

            assertThat(reader.recordsFor(KafkaTopics.EMERGENCY_EVENTS, outside.alertId())).isEmpty();
        }
    }

    @Test
    void invalidRequestIsRefusedAndNothingIsStored() throws Exception {
        String body = "[{\"alertId\": \"IT-ALERT-invalid\", \"sensorId\": \"SM-IT-invalid\"}]";

        HttpResponse<String> response = http.send(request(body), HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        assertThat(response.body()).contains("[0].sensorKind: es obligatorio");
        SensorAlert valid = TestAlerts.smoke("IT-ALERT-after-invalid", SANTANDER);
        post(List.of(sameSensor(valid, "SM-IT-invalid")));
        try (TopicReader reader = reader()) {
            reader.awaitFirst(KafkaTopics.SENSOR_ALERTS, "SM-IT-invalid");
            assertThat(reader.recordsFor(KafkaTopics.SENSOR_ALERTS, "SM-IT-invalid")).hasSize(1);
        }
    }

    @Test
    void unreadableAlarmGoesToTheDeadLetterTopic() throws Exception {
        send("SM-IT-broken", "{not json");

        try (TopicReader reader = reader()) {
            ConsumerRecord<String, String> rejected =
                    reader.awaitFirst(KafkaTopics.SENSOR_ALERTS_DLT, "SM-IT-broken");
            assertThat(rejected.value()).isEqualTo("{not json");
        }
    }

    @Test
    void alarmWithoutPositionWrittenToTheTopicGoesToTheDeadLetterTopic() throws Exception {
        // The API would refuse it, but anything can be written to the topic.
        send("SM-IT-no-position", """
                {"alertId": "IT-ALERT-no-position", "sensorId": "SM-IT-no-position", "sensorKind": "SMOKE",
                 "incidentType": "STRUCTURE_FIRE", "alertAt": "2026-03-21T00:00:00Z"}""");

        try (TopicReader reader = reader()) {
            reader.awaitFirst(KafkaTopics.SENSOR_ALERTS_DLT, "SM-IT-no-position");

            assertThat(reader.recordsFor(KafkaTopics.EMERGENCY_EVENTS, "IT-ALERT-no-position")).isEmpty();
        }
    }

    private static SensorAlert sameSensor(SensorAlert alert, String sensorId) {
        return new SensorAlert(alert.alertId(), sensorId, alert.sensorKind(), alert.incidentType(),
                alert.latitude(), alert.longitude(), alert.alertAt(), alert.readings());
    }

    private HttpResponse<String> post(List<SensorAlert> alerts) throws Exception {
        return http.send(request(jsonMapper.writeValueAsString(alerts)), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest request(String body) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sensor-alerts"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
    }

    private void send(String key, String message) throws Exception {
        kafkaTemplate.send(KafkaTopics.SENSOR_ALERTS, key, message).get(10, TimeUnit.SECONDS);
    }

    private TopicReader reader() {
        return new TopicReader(kafka.getBootstrapServers(),
                KafkaTopics.SENSOR_ALERTS, KafkaTopics.EMERGENCY_EVENTS, KafkaTopics.SENSOR_ALERTS_DLT);
    }
}
