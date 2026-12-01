package com.emergencias.emergency_sensors.messaging.producer;

import lombok.Getter;

/**
 * Kafka rejected the alarm itself, for instance because it is too large.
 * Sending it again would fail too, so the API answers 400: it is the request
 * that has to change.
 */
@Getter
public class SensorAlertRejectedException extends RuntimeException {

    private final String alertId;

    public SensorAlertRejectedException(String alertId, Throwable cause) {
        super("Kafka rechazó la alarma " + alertId, cause);
        this.alertId = alertId;
    }
}
