package com.emergencias.emergency_sensors.messaging.event;

/**
 * Origin of an incident event. Same values as the enum of the core service,
 * which rejects any other.
 */
public enum IncidentSource {

    /** Report registered by an operator through the API of the core. */
    MANUAL,

    /** Active fire hotspot detected by a satellite (NASA FIRMS). */
    FIRMS,

    /**
     * Alarm of a sensor network. The same value whether the network is real
     * or simulated: the simulator only stands in for the physical network.
     */
    SENSOR
}
