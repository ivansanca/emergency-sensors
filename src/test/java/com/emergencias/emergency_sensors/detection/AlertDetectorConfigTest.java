package com.emergencias.emergency_sensors.detection;

import com.emergencias.emergency_sensors.messaging.consumer.HotspotConsumer;
import com.emergencias.emergency_sensors.messaging.consumer.SensorAlertConsumer;
import com.emergencias.emergency_sensors.messaging.producer.IncidentEventPublisher;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Checks when the alarm detector exists and that it works with or without the
 * hotspot detector.
 */
class AlertDetectorConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(DetectorConfig.class, AlertDetectorConfig.class)
            // Variables such as SENSORS_ALERTS_DETECTOR_ENABLED may be set on the developer's machine.
            .withInitializer(context -> context.getEnvironment().getPropertySources()
                    .remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME))
            .withBean(JsonMapper.class, () -> JsonMapper.builder().build())
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withBean(IncidentEventPublisher.class, () -> mock(IncidentEventPublisher.class))
            .withPropertyValues(
                    "sensors.detector.accepted-confidences=n,h",
                    "sensors.detector.municipalities=classpath:geo/cantabria-municipios.geojson");

    @Test
    void alarmDetectorIsOnByDefaultAndSharesTheBoundaries() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(SensorAlertConsumer.class);
            assertThat(context).hasSingleBean(HotspotConsumer.class);
            assertThat(context).hasSingleBean(MunicipalityLocator.class);
            assertThat(context.getBean(MeterRegistry.class).find("sensors.detector.alerts").counters())
                    .hasSize(2);
        });
    }

    @Test
    void alarmDetectorWorksWithoutTheHotspotDetector() {
        runner.withPropertyValues("sensors.detector.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(HotspotConsumer.class);
                    assertThat(context).hasSingleBean(SensorAlertConsumer.class);
                    // It loads the boundaries itself.
                    assertThat(context).hasSingleBean(SensorAlertEvaluator.class);
                });
    }

    @Test
    void alarmDetectorCanBeTurnedOff() {
        runner.withPropertyValues("sensors.alerts.detector.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(SensorAlertConsumer.class);
                    assertThat(context).hasSingleBean(HotspotConsumer.class);
                });
    }

    @Test
    void applicationPropertiesKeepTheAlarmEntryPointAndDetectorOn() throws IOException {
        Properties properties = PropertiesLoaderUtils.loadProperties(
                new ClassPathResource("application.properties"));

        assertThat(properties.getProperty("sensors.alerts.api.enabled")).isEqualTo("true");
        assertThat(properties.getProperty("sensors.alerts.detector.enabled")).isEqualTo("true");
        assertThat(properties.getProperty("sensors.kafka.alert-partitions")).isEqualTo("6");
    }
}
