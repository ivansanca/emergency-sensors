package com.emergencias.emergency_sensors.api;

import java.util.List;

/**
 * Answer to an accepted request: the ids of the alarms stored in Kafka, in
 * the order they were received.
 *
 * @param accepted ids of the alarms accepted
 * @param message  short text for whoever reads the answer
 */
public record SensorAlertsAccepted(List<String> accepted, String message) {
}
