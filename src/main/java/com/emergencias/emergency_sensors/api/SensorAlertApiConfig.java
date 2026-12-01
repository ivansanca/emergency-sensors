package com.emergencias.emergency_sensors.api;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the alarm entry point. It is on by default
 * ({@code sensors.alerts.api.enabled}): it only writes to Kafka, so any number
 * of instances can receive alarms behind a load balancer.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SensorAlertProperties.class)
@ConditionalOnProperty(prefix = "sensors.alerts.api", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class SensorAlertApiConfig {

    @Bean
    SensorAlertValidator sensorAlertValidator(SensorAlertProperties properties) {
        return new SensorAlertValidator(properties.maxBatchSize());
    }
}
