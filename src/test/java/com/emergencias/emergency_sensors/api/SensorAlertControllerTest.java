package com.emergencias.emergency_sensors.api;

import com.emergencias.emergency_sensors.messaging.event.SensorAlert;
import com.emergencias.emergency_sensors.messaging.event.SensorKind;
import com.emergencias.emergency_sensors.messaging.producer.SensorAlertPublisher;
import com.emergencias.emergency_sensors.messaging.producer.SensorAlertPublishingException;
import com.emergencias.emergency_sensors.messaging.producer.SensorAlertRejectedException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Checks the HTTP contract of the entry point: 202 with the ids, 400 in
 * Problem Details and in Spanish for anything invalid, 503 when Kafka does not
 * confirm. Kafka is replaced by a mock; the real publication is covered by the
 * integration tests.
 */
@WebMvcTest(SensorAlertController.class)
@Import(SensorAlertApiConfig.class)
class SensorAlertControllerTest {

    private static final String FOREST = """
            {"alertId": "A-1", "sensorId": "FG-1", "sensorKind": "FOREST_GAS",
             "incidentType": "FOREST_FIRE", "latitude": 43.10741, "longitude": -4.19757,
             "alertAt": "2026-03-21T00:24:46Z", "readings": {"co_ppm": 41.5}}""";

    private static final String SMOKE = """
            {"alertId": "A-2", "sensorId": "SM-1", "sensorKind": "SMOKE",
             "incidentType": "STRUCTURE_FIRE", "latitude": 43.4623, "longitude": -3.81,
             "alertAt": "2026-03-21T01:00:00+01:00"}""";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private SensorAlertPublisher publisher;

    @Test
    void validAlarmIsPublishedAndAccepted() throws Exception {
        send("[" + FOREST + "]")
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted[0]").value("A-1"))
                .andExpect(jsonPath("$.message").value("Alarma enviada a Kafka"));

        ArgumentCaptor<SensorAlert> alert = ArgumentCaptor.forClass(SensorAlert.class);
        verify(publisher).publish(alert.capture());
        assertAlert(alert.getValue());
    }

    @Test
    void severalAlarmsArePublishedInTheOrderReceived() throws Exception {
        send("[" + FOREST + "," + SMOKE + "]")
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted", hasSize(2)))
                .andExpect(jsonPath("$.message").value("2 alarmas enviadas a Kafka"));

        // The captor keeps the calls in the order they were made.
        ArgumentCaptor<SensorAlert> alerts = ArgumentCaptor.forClass(SensorAlert.class);
        verify(publisher, times(2)).publish(alerts.capture());
        assertThat(alerts.getAllValues()).extracting(SensorAlert::alertId).containsExactly("A-1", "A-2");
        // An offset is read as the same instant in UTC.
        assertThat(alerts.getAllValues().get(1).alertAt())
                .isEqualTo(Instant.parse("2026-03-21T00:00:00Z"));
    }

    @Test
    void invalidAlarmGives400WithEveryProblemAndPublishesNothing() throws Exception {
        String missing = """
                {"alertId": "A-3", "sensorKind": "HEAT", "incidentType": "STRUCTURE_FIRE",
                 "longitude": -3.81, "alertAt": "2026-03-21T00:00:00Z"}""";

        send("[" + FOREST + "," + missing + "]")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Alarmas no válidas"))
                .andExpect(jsonPath("$.detail").value("2 errores; el primero: [1].sensorId: es obligatorio"))
                .andExpect(jsonPath("$.errors", hasSize(2)))
                .andExpect(jsonPath("$.errors[1]").value("[1].latitude: es obligatoria"));

        verify(publisher, never()).publish(any());
    }

    @Test
    void unknownSensorKindNamesTheFieldAndTheValidValues() throws Exception {
        send("[" + FOREST.replace("FOREST_GAS", "LASER") + "]")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail")
                        .value("[0].sensorKind: valor no válido (FOREST_GAS, SMOKE, MULTI, HEAT)"));
    }

    @Test
    void unknownIncidentTypeIsInvalid() throws Exception {
        send("[" + FOREST.replace("\"FOREST_FIRE\"", "\"FLOOD\"") + "]")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail")
                        .value("[0].incidentType: valor no válido (FOREST_FIRE, STRUCTURE_FIRE)"));
    }

    @Test
    void dateThatIsNotIso8601IsInvalid() throws Exception {
        send("[" + FOREST.replace("2026-03-21T00:24:46Z", "21/03/2026 00:24") + "]")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail")
                        .value("[0].alertAt: fecha no válida (ISO 8601, por ejemplo 2026-03-21T10:15:00Z)"));
    }

    @Test
    void readingThatIsNotANumberIsInvalid() throws Exception {
        send("[" + FOREST.replace("41.5", "\"high\"") + "]")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("[0].readings.co_ppm: debe ser un número"));
    }

    @Test
    void objectWhereTextGoesIsInvalid() throws Exception {
        send("[" + FOREST.replace("\"A-1\"", "{\"id\": 1}") + "]")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("[0].alertId: valor no válido"));
    }

    @Test
    void textWhereACoordinateGoesIsInvalid() throws Exception {
        send("[" + FOREST.replace("43.10741", "\"north\"") + "]")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("[0].latitude: debe ser un número"));
    }

    @Test
    void singleObjectInsteadOfAListIsExplained() throws Exception {
        send(FOREST)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail", startsWith("Se espera una lista JSON de alarmas")));
    }

    @Test
    void brokenJsonAndMissingBodyAreInvalid() throws Exception {
        send("[{")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("El cuerpo de la petición no es un JSON válido"));
        mockMvc.perform(post("/api/sensor-alerts").contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Falta el cuerpo de la petición: una lista JSON de alarmas"));
    }

    @Test
    void emptyListIsInvalid() throws Exception {
        send("[]")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Hay que enviar al menos una alarma"));
    }

    @Test
    void kafkaDownGives503() throws Exception {
        doThrow(new SensorAlertPublishingException("A-1", new IllegalStateException("broker down")))
                .when(publisher).publish(any());

        send("[" + FOREST + "]")
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail", startsWith("No se han podido registrar las alarmas")));
    }

    @Test
    void alarmRejectedByKafkaGives400() throws Exception {
        doThrow(new SensorAlertRejectedException("A-1", new RecordTooLargeException("too large")))
                .when(publisher).publish(any());

        send("[" + FOREST + "]")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail")
                        .value("No se puede registrar la alarma A-1: es demasiado grande o no es válida."));
    }

    private ResultActions send(String body) throws Exception {
        return mockMvc.perform(post("/api/sensor-alerts")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private static void assertAlert(SensorAlert alert) {
        assertThat(alert.alertId()).isEqualTo("A-1");
        assertThat(alert.sensorId()).isEqualTo("FG-1");
        assertThat(alert.sensorKind()).isEqualTo(SensorKind.FOREST_GAS);
        assertThat(alert.alertAt())
                .isEqualTo(Instant.parse("2026-03-21T00:24:46Z"));
        assertThat(alert.readings()).containsEntry("co_ppm", 41.5);
    }
}
