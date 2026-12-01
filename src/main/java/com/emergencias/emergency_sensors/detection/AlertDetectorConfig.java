package com.emergencias.emergency_sensors.detection;

import com.emergencias.emergency_sensors.messaging.consumer.SensorAlertConsumer;
import com.emergencias.emergency_sensors.messaging.producer.IncidentEventPublisher;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ResourceLoader;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wires the alarm detector. It is on by default
 * ({@code sensors.alerts.detector.enabled}): it queries nothing external and
 * any number of instances can share the partitions of
 * {@code sensor-iot-alerts}.
 * <p>
 * It uses the same municipal boundaries as the hotspot detector
 * ({@code sensors.detector.municipalities}). When that detector runs in the
 * same instance its locator is reused; otherwise the file is loaded here, so
 * each detector can be turned off on its own.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "sensors.alerts.detector", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class AlertDetectorConfig {

    @Bean
    SensorAlertEvaluator sensorAlertEvaluator(
            ObjectProvider<MunicipalityLocator> hotspotDetectorLocator,
            @Value("${sensors.detector.municipalities}") String boundaries,
            ResourceLoader resourceLoader,
            JsonMapper jsonMapper) {

        MunicipalityLocator locator = hotspotDetectorLocator.getIfAvailable(
                () -> MunicipalityLocator.load(resourceLoader.getResource(boundaries), jsonMapper));
        return new SensorAlertEvaluator(locator);
    }

    @Bean
    SensorAlertConsumer sensorAlertConsumer(
            JsonMapper jsonMapper,
            SensorAlertEvaluator sensorAlertEvaluator,
            IncidentEventPublisher incidentEventPublisher,
            MeterRegistry meterRegistry) {

        // Not a bean: the hotspot detector already has one of this type.
        DetectionMetrics metrics = DetectionMetrics.forAlerts(meterRegistry);
        return new SensorAlertConsumer(jsonMapper, sensorAlertEvaluator, incidentEventPublisher, metrics);
    }
}
