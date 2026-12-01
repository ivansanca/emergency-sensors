package com.emergencias.emergency_sensors.messaging.producer;

import com.emergencias.emergency_sensors.messaging.config.KafkaTopics;
import com.emergencias.emergency_sensors.messaging.event.IncidentEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends incident events to {@code emergency-events}, the topic read by the
 * core service, and waits until Kafka confirms each one.
 * <p>
 * The key is the event id, as in the core's own producer. Waiting for the
 * confirmation means that a detector only moves on to the next hotspot or
 * alarm once the event is safely in Kafka; if it fails, the message is
 * processed again.
 * <p>
 * A failure is reported as {@link IncidentEventRejectedException} only when
 * it comes from the event itself and can never work; any other failure,
 * authorisation errors included, is {@link IncidentEventPublishingException}.
 */
@Component
@RequiredArgsConstructor
public class IncidentEventPublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final JsonMapper jsonMapper;

    public void publish(IncidentEvent event) {
        String message = jsonMapper.writeValueAsString(event);

        ConfirmedSend.sendAndWait(
                kafkaTemplate,
                KafkaTopics.EMERGENCY_EVENTS,
                event.id(),
                message,
                cause -> ConfirmedSend.isMessageFailure(cause)
                        ? new IncidentEventRejectedException(event.id(), cause)
                        : new IncidentEventPublishingException(event.id(), cause));
    }
}
