package com.emergencias.emergency_sensors.messaging.producer;

import com.emergencias.emergency_sensors.messaging.config.KafkaTopics;
import com.emergencias.emergency_sensors.messaging.event.SensorAlert;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes the alarms received by the API to {@code sensor-iot-alerts} and
 * waits until Kafka confirms each one, so that the API only answers 202 for
 * alarms that are safely stored.
 * <p>
 * The key is the sensor id, not the alarm id: all the alarms of a sensor land
 * in the same partition and the detector reads them in the order they were
 * sent. Failures are classified as for the incident events:
 * {@link SensorAlertRejectedException} when Kafka rejects the alarm itself,
 * {@link SensorAlertPublishingException} for anything else.
 */
@Component
@RequiredArgsConstructor
public class SensorAlertPublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final JsonMapper jsonMapper;

    public void publish(SensorAlert alert) {
        String message = jsonMapper.writeValueAsString(alert);

        ConfirmedSend.sendAndWait(
                kafkaTemplate,
                KafkaTopics.SENSOR_ALERTS,
                alert.sensorId(),
                message,
                cause -> ConfirmedSend.isMessageFailure(cause)
                        ? new SensorAlertRejectedException(alert.alertId(), cause)
                        : new SensorAlertPublishingException(alert.alertId(), cause));
    }
}
