package com.emergencias.emergency_sensors.detection;

/**
 * An alarm message of {@code sensor-iot-alerts} lacks a required field. The
 * API checks the alarms it receives, but anything can be written to the topic
 * directly. Retrying would fail again, so the error handler sends it straight
 * to the dead letter topic.
 */
public class InvalidSensorAlertException extends RuntimeException {

    public InvalidSensorAlertException(String message) {
        super(message);
    }
}
