package com.emergencias.emergency_sensors.api;

import com.emergencias.emergency_sensors.messaging.producer.SensorAlertPublishingException;
import com.emergencias.emergency_sensors.messaging.producer.SensorAlertRejectedException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.exc.MismatchedInputException;

import java.time.temporal.Temporal;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Translates the errors of the API into Problem Details (RFC 9457) in
 * Spanish, as the core service does.
 * <p>
 * It extends {@link ResponseEntityExceptionHandler} so that the errors Spring
 * raises before the controller (unsupported media type, wrong method...) are
 * Problem Details too, and to replace the text of an unreadable body: the
 * Jackson message is in English and may quote the request, so the answer only
 * names the field and what was expected.
 */
@Slf4j
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    /** The list of problems is capped so that a huge request gets a small answer. */
    static final int MAX_ERRORS = 50;

    @ExceptionHandler(InvalidSensorAlertsException.class)
    public ProblemDetail handleInvalid(InvalidSensorAlertsException exception) {
        var errors = exception.getErrors();
        String detail = errors.size() == 1
                ? errors.getFirst()
                : errors.size() + " errores; el primero: " + errors.getFirst();

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
        problem.setTitle("Alarmas no válidas");
        problem.setProperty("errors", errors.subList(0, Math.min(errors.size(), MAX_ERRORS)));
        return problem;
    }

    @ExceptionHandler(SensorAlertPublishingException.class)
    public ProblemDetail handlePublishing(SensorAlertPublishingException exception) {
        log.error("Kafka no ha confirmado una alarma", exception);

        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "No se han podido registrar las alarmas. Inténtalo de nuevo: "
                        + "las que ya estuvieran registradas no se duplican.");
    }

    /**
     * Kafka rejected the alarm itself (too large, for instance): sending it
     * again would fail too, so it is the request that has to change.
     */
    @ExceptionHandler(SensorAlertRejectedException.class)
    public ProblemDetail handleRejected(SensorAlertRejectedException exception) {
        log.warn("Kafka ha rechazado la alarma {}", exception.getAlertId(), exception);

        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                "No se puede registrar la alarma " + exception.getAlertId()
                        + ": es demasiado grande o no es válida.");
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(
            HttpMessageNotReadableException exception, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, unreadable(exception));
        problem.setTitle("Alarmas no válidas");
        return handleExceptionInternal(exception, problem, headers, HttpStatus.BAD_REQUEST, request);
    }

    /** Spanish description of a body Jackson could not read. */
    static String unreadable(Throwable exception) {
        JacksonException jackson = find(exception, JacksonException.class);
        if (jackson == null) {
            return "Falta el cuerpo de la petición: una lista JSON de alarmas";
        }
        if (!(jackson instanceof MismatchedInputException mismatch)) {
            return "El cuerpo de la petición no es un JSON válido";
        }

        String field = path(mismatch);
        Class<?> target = mismatch.getTargetType();
        if (field.isEmpty() || target == null || Collection.class.isAssignableFrom(target)) {
            return "Se espera una lista JSON de alarmas, también para una sola: [ { ... } ]";
        }
        if (target.isEnum()) {
            String values = Arrays.stream(target.getEnumConstants())
                    .map(value -> ((Enum<?>) value).name())
                    .collect(Collectors.joining(", "));
            return field + ": valor no válido (" + values + ")";
        }
        if (Temporal.class.isAssignableFrom(target)) {
            return field + ": fecha no válida (ISO 8601, por ejemplo 2026-03-21T10:15:00Z)";
        }
        if (Number.class.isAssignableFrom(target) || target.isPrimitive()) {
            return field + ": debe ser un número";
        }
        return field + ": valor no válido";
    }

    /** JSON path of the value, e.g. {@code [0].sensorKind}. */
    private static String path(JacksonException exception) {
        StringBuilder path = new StringBuilder();
        for (JacksonException.Reference reference : exception.getPath()) {
            if (reference.getIndex() >= 0) {
                path.append('[').append(reference.getIndex()).append(']');
            } else if (reference.getPropertyName() != null) {
                path.append('.').append(reference.getPropertyName());
            }
        }
        return path.length() > 0 && path.charAt(0) == '.' ? path.substring(1) : path.toString();
    }

    private static <T extends Throwable> T find(Throwable failure, Class<T> type) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && visited.add(cause); cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return type.cast(cause);
            }
        }
        return null;
    }
}
