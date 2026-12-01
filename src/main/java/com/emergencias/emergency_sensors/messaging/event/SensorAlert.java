package com.emergencias.emergency_sensors.messaging.event;

import java.time.Instant;
import java.util.Map;

/**
 * An alarm of a sensor network: the sensor has already decided that there is
 * a fire. It is both the body of {@code POST /api/sensor-alerts} and the
 * message of {@code sensor-iot-alerts}.
 * <p>
 * It carries no municipality and no severity: the detector works out the
 * municipality from the position, and the severity is the lowest of each
 * incident type until an operator reviews it. Fields are wrapper types so that
 * a missing value stays {@code null} and can be reported.
 *
 * @param alertId      unique id given by the network; it becomes the id of the
 *                     incident event, so the core ignores an alarm sent twice
 * @param sensorId     sensor that raised the alarm, also the Kafka key
 * @param sensorKind   type of sensor
 * @param incidentType kind of fire the sensor watches for
 * @param latitude     WGS84 latitude of the sensor
 * @param longitude    WGS84 longitude of the sensor
 * @param alertAt      when the sensor raised the alarm
 * @param readings     values measured at the moment of the alarm, e.g.
 *                     {@code {"co_ppm": 41.5}}; optional and only informative
 */
public record SensorAlert(
        String alertId,
        String sensorId,
        SensorKind sensorKind,
        AlertIncidentType incidentType,
        Double latitude,
        Double longitude,
        Instant alertAt,
        Map<String, Double> readings) {
}
