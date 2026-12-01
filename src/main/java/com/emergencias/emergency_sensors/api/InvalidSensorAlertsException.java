package com.emergencias.emergency_sensors.api;

import lombok.Getter;

import java.util.List;

/**
 * A request of alarms with one or more invalid values. It carries every
 * problem found, not only the first, so that the client can fix them all at
 * once.
 */
@Getter
public class InvalidSensorAlertsException extends RuntimeException {

    private final List<String> errors;

    public InvalidSensorAlertsException(List<String> errors) {
        super("Las alarmas no son válidas: " + String.join("; ", errors));
        this.errors = List.copyOf(errors);
    }
}
