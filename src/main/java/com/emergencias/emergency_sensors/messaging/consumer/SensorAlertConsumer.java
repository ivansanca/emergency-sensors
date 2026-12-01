package com.emergencias.emergency_sensors.messaging.consumer;

import com.emergencias.emergency_sensors.detection.Decision;
import com.emergencias.emergency_sensors.detection.DetectionMetrics;
import com.emergencias.emergency_sensors.detection.SensorAlertEvaluator;
import com.emergencias.emergency_sensors.messaging.config.KafkaTopics;
import com.emergencias.emergency_sensors.messaging.event.SensorAlert;
import com.emergencias.emergency_sensors.messaging.producer.IncidentEventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.databind.json.JsonMapper;

/**
 * Alarm detector: reads the alarms of the sensor network, keeps the ones in
 * Cantabria and sends them to the core service as incident events with
 * {@code source=SENSOR}.
 * <p>
 * Its consumer group is its own, so it reads the alarms independently of the
 * hotspot detector and neither can delay the other. As with the hotspots,
 * each event is confirmed by Kafka before the alarm counts as processed; an
 * alarm processed twice after a restart produces the same event id, which the
 * core ignores.
 * <p>
 * Exceptions are deliberately not caught: the error handler decides whether
 * to retry the alarm or to send it to the dead letter topic.
 */
@Slf4j
@RequiredArgsConstructor
public class SensorAlertConsumer {

    public static final String GROUP_ID = "emergency-sensors-alert-detector";
    public static final String LISTENER_ID = "alert-detector";

    private final JsonMapper jsonMapper;
    private final SensorAlertEvaluator evaluator;
    private final IncidentEventPublisher publisher;
    private final DetectionMetrics metrics;

    @KafkaListener(
            id = LISTENER_ID,
            groupId = GROUP_ID,
            topics = KafkaTopics.SENSOR_ALERTS)
    public void consume(String message) {
        SensorAlert alert = jsonMapper.readValue(message, SensorAlert.class);
        Decision decision = evaluator.evaluate(alert);

        if (decision instanceof Decision.Accepted accepted) {
            publisher.publish(accepted.event());
            log.info("Alarma {} enviada al núcleo: {}",
                    alert.alertId(), accepted.event().description());
        } else if (decision instanceof Decision.Discarded discarded) {
            // Info, not debug: unlike the hotspots, an alarm outside Cantabria
            // means a misplaced sensor or a wrong request, worth noticing.
            log.info("Alarma {} descartada: {}", alert.alertId(), discarded.reason());
        }

        metrics.record(decision);
    }
}
