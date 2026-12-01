package com.emergencias.emergency_sensors.messaging.consumer;

import com.emergencias.emergency_sensors.detection.Decision;
import com.emergencias.emergency_sensors.detection.DetectionMetrics;
import com.emergencias.emergency_sensors.detection.DiscardReason;
import com.emergencias.emergency_sensors.detection.SensorAlertEvaluator;
import com.emergencias.emergency_sensors.messaging.event.IncidentEvent;
import com.emergencias.emergency_sensors.messaging.event.IncidentSource;
import com.emergencias.emergency_sensors.messaging.event.SensorAlert;
import com.emergencias.emergency_sensors.messaging.event.SensorKind;
import com.emergencias.emergency_sensors.messaging.producer.IncidentEventPublisher;
import com.emergencias.emergency_sensors.messaging.producer.IncidentEventPublishingException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import static com.emergencias.emergency_sensors.messaging.event.TestAlerts.ALERT_AT;
import static com.emergencias.emergency_sensors.messaging.event.TestAlerts.SANTANDER;
import static com.emergencias.emergency_sensors.messaging.event.TestAlerts.smoke;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Checks what the alarm detector does with each decision. The decision
 * itself is tested in {@code SensorAlertEvaluatorTest}.
 */
class SensorAlertConsumerTest {

    private static final IncidentEvent EVENT = new IncidentEvent(
            1, "A-1", "STRUCTURE_FIRE", 1, "39075", SANTANDER.latitude(), SANTANDER.longitude(),
            ALERT_AT, IncidentSource.SENSOR, "Alarma");

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final SensorAlertEvaluator evaluator = mock(SensorAlertEvaluator.class);
    private final IncidentEventPublisher publisher = mock(IncidentEventPublisher.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private final SensorAlertConsumer consumer = new SensorAlertConsumer(
            jsonMapper, evaluator, publisher, DetectionMetrics.forAlerts(registry));

    private final String message = jsonMapper.writeValueAsString(smoke("A-1", SANTANDER));

    @Test
    void acceptedAlarmIsSentToTheCoreAndCounted() {
        when(evaluator.evaluate(any())).thenReturn(new Decision.Accepted(EVENT));

        consumer.consume(message);

        verify(publisher).publish(EVENT);
        assertThat(count("accepted")).isEqualTo(1);
    }

    @Test
    void alarmIsReadFromTheMessage() {
        when(evaluator.evaluate(any()))
                .thenReturn(new Decision.Discarded(DiscardReason.OUTSIDE_CANTABRIA, null));

        consumer.consume(message);

        ArgumentCaptor<SensorAlert> alert = ArgumentCaptor.forClass(SensorAlert.class);
        verify(evaluator).evaluate(alert.capture());
        assertThat(alert.getValue().alertId()).isEqualTo("A-1");
        assertThat(alert.getValue().sensorKind()).isEqualTo(SensorKind.SMOKE);
        assertThat(alert.getValue().alertAt()).isEqualTo(ALERT_AT);
    }

    @Test
    void alarmOutsideCantabriaIsOnlyCounted() {
        when(evaluator.evaluate(any()))
                .thenReturn(new Decision.Discarded(DiscardReason.OUTSIDE_CANTABRIA, null));

        consumer.consume(message);

        verifyNoInteractions(publisher);
        assertThat(count("outside_cantabria")).isEqualTo(1);
        assertThat(count("accepted")).isZero();
    }

    @Test
    void unreadableMessageIsLeftToTheErrorHandler() {
        assertThatThrownBy(() -> consumer.consume("{not json"))
                .isInstanceOf(JacksonException.class);

        verifyNoInteractions(evaluator, publisher);
    }

    @Test
    void unknownSensorKindIsLeftToTheErrorHandler() {
        String unknownKind = message.replace("\"SMOKE\"", "\"LASER\"");

        assertThatThrownBy(() -> consumer.consume(unknownKind))
                .isInstanceOf(JacksonException.class);
    }

    @Test
    void failedSendIsLeftToTheErrorHandlerAndNotCounted() {
        when(evaluator.evaluate(any())).thenReturn(new Decision.Accepted(EVENT));
        doThrow(new IncidentEventPublishingException("A-1", new IllegalStateException()))
                .when(publisher).publish(EVENT);

        assertThatThrownBy(() -> consumer.consume(message))
                .isInstanceOf(IncidentEventPublishingException.class);

        assertThat(count("accepted")).isZero();
    }

    private double count(String result) {
        return registry.get("sensors.detector.alerts").tag("result", result).counter().count();
    }
}
