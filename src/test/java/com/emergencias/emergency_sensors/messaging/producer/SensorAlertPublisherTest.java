package com.emergencias.emergency_sensors.messaging.producer;

import com.emergencias.emergency_sensors.messaging.config.KafkaTopics;
import com.emergencias.emergency_sensors.messaging.event.SensorAlert;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static com.emergencias.emergency_sensors.messaging.event.TestAlerts.forest;
import static com.emergencias.emergency_sensors.messaging.event.TestHotspots.LOS_TOJOS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Checks the message written to {@code sensor-iot-alerts}, its key and how
 * send failures are classified.
 */
class SensorAlertPublisherTest {

    private final SensorAlert alert = forest("A-1", LOS_TOJOS);

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafkaTemplate = mock(KafkaTemplate.class);
    private final SensorAlertPublisher publisher =
            new SensorAlertPublisher(kafkaTemplate, JsonMapper.builder().build());

    @Test
    void publishesToTheAlarmTopicKeyedBySensor() {
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));

        publisher.publish(alert);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(eq(KafkaTopics.SENSOR_ALERTS), eq("FG-A-1"), message.capture());
        assertThat(message.getValue())
                .contains("\"alertId\":\"A-1\"")
                .contains("\"sensorKind\":\"FOREST_GAS\"")
                .contains("\"alertAt\":\"2026-03-21T00:24:46Z\"")
                .contains("\"co_ppm\":41.5");
    }

    @Test
    void unconfirmedSendIsATemporaryFailure() {
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new TopicAuthorizationException("sensor-iot-alerts")));

        assertThatThrownBy(() -> publisher.publish(alert))
                .isInstanceOf(SensorAlertPublishingException.class)
                .hasMessage("Kafka no confirmó la alarma A-1");
    }

    @Test
    void alarmTooLargeIsRejected() {
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new RecordTooLargeException("too large")));

        assertThatThrownBy(() -> publisher.publish(alert))
                .isInstanceOf(SensorAlertRejectedException.class)
                .hasMessage("Kafka rechazó la alarma A-1");
    }

    /**
     * With a real producer and no broker, as when Kafka is down: send() gives
     * up after max.block.ms and the alarm is reported as a temporary failure,
     * which the API turns into a 503.
     */
    @Test
    void unreachableBrokerIsATemporaryFailure() {
        DefaultKafkaProducerFactory<String, String> factory = new DefaultKafkaProducerFactory<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "localhost:1",
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.MAX_BLOCK_MS_CONFIG, 500));
        try {
            SensorAlertPublisher realPublisher =
                    new SensorAlertPublisher(new KafkaTemplate<>(factory), JsonMapper.builder().build());

            assertThatThrownBy(() -> realPublisher.publish(alert))
                    .isInstanceOf(SensorAlertPublishingException.class);
        } finally {
            factory.destroy();
        }
    }
}
