package com.emergencias.emergency_sensors.messaging.event;

/**
 * Types of sensor that can send alarms, with the name shown to the operators.
 */
public enum SensorKind {

    /** Gas sensor node in the forest (CO, H2, VOC), such as Dryad Silvanet. */
    FOREST_GAS("sensor de gas forestal"),

    /** Smoke detector in a building. */
    SMOKE("detector de humo"),

    /** Multi-criteria detector (smoke and CO), usual in industrial buildings. */
    MULTI("detector multicriterio"),

    /** Temperature sensor, e.g. inside a waste container or along a street. */
    HEAT("sensor de temperatura");

    private final String spanishName;

    SensorKind(String spanishName) {
        this.spanishName = spanishName;
    }

    public String spanishName() {
        return spanishName;
    }
}
