package com.emergencias.emergency_sensors.api;

import com.emergencias.emergency_sensors.messaging.event.SensorAlert;
import com.emergencias.emergency_sensors.messaging.producer.SensorAlertPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Entry point for the alarms of a sensor network, the URL that the platform
 * of a real network would call when one of its sensors raises an alarm.
 * <p>
 * It does not process the alarms. It checks them, publishes each one to
 * {@code sensor-iot-alerts} and answers 202 once Kafka has confirmed all of
 * them; the alarm detector does the rest. The body is always a list, so a
 * network can send the alarms it has queued in one request.
 * <p>
 * The alarms are published one by one, in order. If Kafka fails halfway, the
 * answer is 503 and the alarms before the failure are already stored: the
 * client can send the whole list again, because the core ignores an alarm id
 * it already has. Like the API of the core, it has no authentication, a
 * documented limitation of the prototype.
 */
@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/sensor-alerts")
@ConditionalOnProperty(prefix = "sensors.alerts.api", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class SensorAlertController {

    private final SensorAlertValidator validator;
    private final SensorAlertPublisher publisher;

    @PostMapping
    public ResponseEntity<SensorAlertsAccepted> receive(@RequestBody List<SensorAlert> alerts) {
        validator.validate(alerts);

        for (SensorAlert alert : alerts) {
            publisher.publish(alert);
        }

        List<String> ids = alerts.stream().map(SensorAlert::alertId).toList();
        log.debug("{} alarmas recibidas y enviadas a Kafka", ids.size());

        return ResponseEntity.accepted().body(new SensorAlertsAccepted(
                ids, ids.size() == 1 ? "Alarma enviada a Kafka" : ids.size() + " alarmas enviadas a Kafka"));
    }
}
