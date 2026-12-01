package com.emergencias.emergency_sensors.messaging.event;

/**
 * Incident types a sensor alarm can report. The names are the incident types
 * of the core service, so they are sent to it unchanged.
 */
public enum AlertIncidentType {
    FOREST_FIRE,
    STRUCTURE_FIRE
}
