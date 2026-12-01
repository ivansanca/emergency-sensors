package com.emergencias.emergency_sensors.messaging.producer;

/**
 * An alarm could not be stored in Kafka for a reason that does not depend on
 * the alarm (broker down, topic missing, not authorised, no confirmation in
 * time). The API answers 503 so that the network sends it again.
 */
public class SensorAlertPublishingException extends RuntimeException {

    public SensorAlertPublishingException(String alertId, Throwable cause) {
        super("Kafka no confirmó la alarma " + alertId, cause);
    }
}
