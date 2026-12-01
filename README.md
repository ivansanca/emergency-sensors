# emergency-sensors

Fuentes automáticas de incendios para el servicio
[emergency-management](https://github.com/ivansanca/emergency-management-back).
Consulta los focos de calor que detectan los satélites (NASA FIRMS), descarta
los que no son incendios y envía el resto al núcleo como eventos de incidente.
También recibe las alarmas de una red de sensores (nodos de gas forestales,
detectores de humo…) y las envía al núcleo de la misma forma.

## Cómo funciona

```
NASA FIRMS ──> ingesta ──> sensor-satellite-hotspots ──> detector de focos ──┐
                                                            │                 ├──> emergency-events ──> emergency-management
                                                            └──> ...-dlt      │
red de sensores ──> POST /api/sensor-alerts ──> sensor-iot-alerts ──> detector de alarmas
                                                                        │
                                                                        └──> sensor-iot-alerts-dlt
```

1. **Ingesta.** Cada 15 minutos consulta la API de FIRMS (VIIRS NOAA-20 y
   NOAA-21) para un rectángulo alrededor de Cantabria y publica los focos
   nuevos, sin filtrar, en `sensor-satellite-hotspots`. Recuerda durante 48 h
   los focos ya enviados para no repetirlos en cada consulta.
2. **Detector.** Lee los focos y aplica los filtros, del más barato al más
   caro:
   - confianza baja (`l`);
   - observados hace más de 24 h;
   - cerca de una fuente de calor fija (las acerías de Santander y El
     Astillero);
   - fuera de los municipios de Cantabria.

   Los que pasan se envían a `emergency-events` como incendio forestal de
   gravedad 0 (IGP 0): un satélite no puede valorar la gravedad, así que el
   evento solo da la alerta y la gravedad la fijan los operadores.

El id del evento es el de la detección, así que si un foco se procesa dos veces
el núcleo ignora la copia.

3. **Alarmas de sensores.** Ver [Alarmas de una red de sensores](#alarmas-de-una-red-de-sensores).

## Alarmas de una red de sensores

El sistema recibe **alarmas**, no lecturas: el sensor ya ha decidido que hay
fuego. `POST /api/sensor-alerts` es la URL a la que llamaría la plataforma de
una red real cuando uno de sus sensores da la alarma. La aplicación no sabe si
la red es real o simulada.

### Punto de entrada

El cuerpo es siempre una lista JSON. Una alarma suelta va como lista de un
elemento; la red puede enviar varias juntas, hasta 500 por petición.

```json
[
  {
    "alertId": "MANUAL-FG-1",
    "sensorId": "FG-39086-demo",
    "sensorKind": "FOREST_GAS",
    "incidentType": "FOREST_FIRE",
    "latitude": 43.10741,
    "longitude": -4.19757,
    "alertAt": "2026-03-21T10:15:00Z",
    "readings": { "co_ppm": 41.5 }
  }
]
```

| Campo          | Obligatorio | Descripción                                                          |
|----------------|-------------|----------------------------------------------------------------------|
| `alertId`      | sí          | Id único de la alarma. Es el id del evento, así que el núcleo ignora los reenvíos |
| `sensorId`     | sí          | Sensor que da la alarma; también es la clave en Kafka                |
| `sensorKind`   | sí          | `FOREST_GAS`, `SMOKE`, `MULTI` o `HEAT`                              |
| `incidentType` | sí          | `FOREST_FIRE` o `STRUCTURE_FIRE`                                     |
| `latitude`, `longitude` | sí | Posición del sensor (WGS84)                                         |
| `alertAt`      | sí          | Hora de la alarma, ISO 8601                                          |
| `readings`     | no          | Valores medidos en el momento de la alarma (nombre → número), solo informativos |

No lleva municipio, que lo calcula el detector, ni gravedad.

Respuestas:

- **202.** Todas las alarmas están guardadas en `sensor-iot-alerts` (Kafka ha
  confirmado cada una). Devuelve los ids aceptados.
- **400 en Problem Details, en español.** La petición no es válida. Se devuelven
  todos los problemas a la vez, con la posición de la alarma (por ejemplo
  `[1].sensorId: es obligatorio`), y no se publica ninguna alarma. También se
  devuelve 400 si Kafka rechaza la alarma en sí (por ejemplo, por demasiado grande).
- **503.** Kafka no ha confirmado alguna alarma. Se puede reenviar la lista
  entera: las que ya se guardaron no se duplican, porque el núcleo ignora un
  id que ya tiene.

Como la API del núcleo, no tiene autenticación (limitación conocida del
prototipo).

### Topic y detector

- Cada alarma se publica en `sensor-iot-alerts` (6 particiones) con el
  `sensorId` como clave, así que las alarmas de un mismo sensor se procesan en
  orden.
- El **detector de alarmas** lee ese topic con su propio grupo de consumidores
  (`emergency-sensors-alert-detector`), independiente del detector de focos.
- Comprueba con los recintos municipales del IGN que la alarma está en
  Cantabria y en qué municipio. Si está fuera, la descarta y la cuenta. En la
  Comunidad de Campoo y Cabuérniga, como con los focos, el evento va sin código
  de zona y el núcleo la sitúa por sus coordenadas.
- Envía a `emergency-events` un evento con `source=SENSOR`, el `alertId` como id,
  `occurredAt` = `alertAt`, gravedad 0 para `FOREST_FIRE` (IGP 0) y 1 para
  `STRUCTURE_FIRE` (el nivel más bajo de su escala), y una descripción como
  «Alarma de detector de humo SM-39075-11867c en Santander.».
- No hay filtro de antigüedad: las pruebas reproducen alarmas de fechas pasadas.
- Los errores se tratan como en el detector de focos:
  - un mensaje ilegible o al que le faltan campos va a `sensor-iot-alerts-dlt`
    al primer intento;
  - si no se puede publicar en el núcleo, se reintenta sin límite, salvo que
    Kafka rechace el evento en sí;
  - un fallo de programación se reintenta dos veces y va a la DLT.

El punto de entrada y el detector están activos por defecto
(`sensors.alerts.api.enabled`, `sensors.alerts.detector.enabled`): no consultan
nada externo y pueden ejecutarse en varias instancias.

### Probarlo

- A mano: [`http/sensor-alerts.http`](http/sensor-alerts.http) tiene una alarma
  forestal, una estructural y una no válida.
- Con datos realistas: el reproductor
  [`tools/sensor-alerts/replay.py`](tools/sensor-alerts/replay.py) lee los CSV de
  `tools/sensor-alerts/out/` y envía cada alarma en su momento. Los CSV y cómo
  se generan están explicados en
  [`tools/sensor-alerts/DATOS.md`](tools/sensor-alerts/DATOS.md).

```bash
# El 21/03/2026 de golpe, con sus fechas originales (encaja con el perfil replay de FIRMS)
python tools/sensor-alerts/replay.py out/demo-2026-03-21.csv --speed 0
# 30 días a 60x (un día en 24 minutos), con las fechas desplazadas a ahora
python tools/sensor-alerts/replay.py out/load-30d.csv --speed 60 --shift-to-now
```

`--speed 1` es tiempo real, `--speed 60` pasa un día en 24 minutos y
`--speed 0` lo envía todo seguido, lo más rápido posible. `--url` cambia el
punto de entrada.

El reproductor nunca envía `false_alarm` ni `ignition_at`: son campos para
evaluar los resultados. Si recibe 503 o no conecta, reintenta la petición. Al
final da un resumen con las alarmas enviadas, aceptadas y rechazadas y el tiempo.

## Tecnologías

- Java 21 y Spring Boot 4
- Kafka
- JTS para localizar cada foco en su municipio (recintos municipales del IGN)
- Testcontainers y WireMock en los tests

## Requisitos

- JDK 21
- Kafka en `localhost:9092`. Se levanta con el `docker-compose.yml` de
  emergency-management.
- emergency-management arrancado al menos una vez, porque es quien crea el topic
  `emergency-events`.
- Para la ingesta, una clave de la API de FIRMS (MAP_KEY), que se pide gratis
  en https://firms.modaps.eosdis.nasa.gov/api/map_key/.

## Puesta en marcha

Los detectores y el punto de entrada de alarmas (configuración por defecto):

```bash
./mvnw spring-boot:run
```

Con la ingesta de FIRMS activada:

```bash
export FIRMS_MAP_KEY=tu-clave
./mvnw spring-boot:run -Dspring-boot.run.arguments=--sensors.ingestion.enabled=true
```

La aplicación escucha en http://localhost:8082 (el 8080 lo usa
emergency-management y el 8081 Redpanda Console).

La ingesta está desactivada por defecto porque solo una instancia debe consultar
FIRMS. El detector, en cambio, puede ejecutarse en varias instancias: se reparten
las 6 particiones de `sensor-satellite-hotspots`.

### Reproducir un día pasado (perfil `replay`)

El perfil [`replay`](src/main/resources/application-replay.properties) vuelve a
pasar por toda la cadena los focos del 21 y 22 de marzo de 2026, un caso con
varios incendios forestales en Cantabria:

```bash
export FIRMS_MAP_KEY=tu-clave
./mvnw clean package
java -jar target/emergency-sensors-0.0.1-SNAPSHOT.jar --spring.profiles.active=replay
```

El perfil activa la ingesta, fija `sensors.firms.date=2026-03-21` con
`sensors.firms.day-range=2` y consulta las fuentes de calidad estándar (SP) de los
tres satélites VIIRS, porque FIRMS solo guarda los datos casi en tiempo real (NRT)
unos meses. También quita el límite de antigüedad del detector, que si no
descartaría todos los focos. Para otro día basta con cambiar la fecha, por ejemplo
`--sensors.firms.date=2026-08-15`, comprobando antes que las fuentes cubren ese día
(`/api/data_availability` de FIRMS).

## Configuración

Todo está en [`application.properties`](src/main/resources/application.properties).
Lo más habitual:

| Propiedad                               | Por defecto           | Descripción                                        |
|-----------------------------------------|-----------------------|----------------------------------------------------|
| `sensors.ingestion.enabled`             | `false`               | Activa la consulta a FIRMS                         |
| `sensors.detector.enabled`              | `true`                | Activa el detector                                 |
| `FIRMS_MAP_KEY` (variable de entorno)   | —                     | Clave de FIRMS; sin ella no se consulta            |
| `sensors.firms.datasets`                | NOAA-20 y NOAA-21 NRT | Satélites consultados                              |
| `sensors.firms.poll-interval`           | `PT15M`               | Intervalo entre consultas                          |
| `sensors.firms.date`                    | vacío                 | Primer día a consultar (`yyyy-MM-dd`); vacío = los últimos `day-range` días |
| `sensors.detector.accepted-confidences` | `n,h`                 | Confianzas VIIRS aceptadas                         |
| `sensors.detector.max-age`              | `PT24H`               | Antigüedad máxima de un foco (vacío = sin límite)  |
| `sensors.detector.static-heat-sources`  | 2 fuentes             | Fuentes de calor fijas y su radio                  |
| `sensors.alerts.api.enabled`            | `true`                | Activa `POST /api/sensor-alerts`                   |
| `sensors.alerts.detector.enabled`       | `true`                | Activa el detector de alarmas                      |
| `sensors.alerts.max-batch-size`         | `500`                 | Máximo de alarmas por petición                     |

## Topics de Kafka

| Topic                           | Uso                                                       |
|---------------------------------|-----------------------------------------------------------|
| `sensor-satellite-hotspots`     | Focos sin filtrar de FIRMS (6 particiones)                |
| `sensor-satellite-hotspots-dlt` | Focos que no se pueden procesar (ilegibles o rechazados)  |
| `sensor-iot-alerts`             | Alarmas de la red de sensores (6 particiones, clave = sensor) |
| `sensor-iot-alerts-dlt`         | Alarmas que no se pueden procesar (ilegibles o rechazadas) |
| `emergency-events`              | Eventos de incidente para el núcleo (lo crea el núcleo)   |

Si Kafka no confirma un evento, los detectores lo reintentan sin límite: un
posible incendio no se descarta por una caída del broker.

## Monitorización

Por `/actuator/metrics`:

- `sensors.firms.last.success`: hora de la última consulta correcta a cada
  satélite. Distingue un día sin incendios de unas consultas que llevan horas
  fallando.
- `sensors.detector.hotspots`: focos evaluados, por resultado (`accepted` o el
  motivo del descarte).
- `sensors.detector.alerts`: alarmas evaluadas, por resultado (`accepted` u
  `outside_cantabria`).

## Tests

```bash
./mvnw verify
```

Ejecuta los tests unitarios y los de integración, que levantan Kafka con
Testcontainers (requiere Docker). La API de FIRMS se simula con WireMock y CSV
reales de [`src/test/resources/firms`](src/test/resources/firms). El informe de
cobertura de JaCoCo queda en `target/site/jacoco/index.html`.
