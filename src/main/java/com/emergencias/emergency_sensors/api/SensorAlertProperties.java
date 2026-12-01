package com.emergencias.emergency_sensors.api;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the alarm entry point ({@code sensors.alerts.*}).
 *
 * @param maxBatchSize most alarms accepted in one request. Each one waits for
 *                     Kafka's confirmation, so a huge list would keep the
 *                     request open for long; a network sends few at a time
 */
@Validated
@ConfigurationProperties(prefix = "sensors.alerts")
public record SensorAlertProperties(@Positive int maxBatchSize) {
}
