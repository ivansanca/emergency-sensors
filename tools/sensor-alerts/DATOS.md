# Alarmas de sensores para pruebas

Generador de los CSV de alarmas que usará el reproductor para probar la entrada
de alarmas de una red de sensores. Es una herramienta de pruebas: no forma parte
de la aplicación ni la usa ninguna clase de `src/`.

La red de sensores es hipotética (no hay ninguna pública en Cantabria), pero las
posiciones, los ritmos, los retardos de detección y las falsas alarmas salen de
datos reales. Lo que es una suposición propia está marcado como **suposición**.

Ficheros generados:

- `out/demo-2026-03-21.csv`: el 21/03/2026 de 00:00 a 24:00 UTC, el mismo día
  que reproduce el perfil `replay` del satélite.
- `out/load-30d.csv`: 30 días (20/02/2026 a 21/03/2026) para los experimentos.
  Incluye el episodio del 24-25/02/2026.

## Cómo regenerarlo

```bash
python tools/sensor-alerts/generate.py              # los dos CSV y las tablas de este fichero
python tools/sensor-alerts/generate.py --scale 10   # solo out/load-30d-x10.csv (x100: --scale 100)
```

- Solo usa la librería estándar de Python (probado con Python 3.12), así que no
  hay `requirements.txt`.
- La primera vez descarga las fuentes en `tools/sensor-alerts/cache/`, que git
  ignora. Para los focos del satélite hace falta la variable de entorno
  `FIRMS_MAP_KEY`. La clave no se escribe en ningún fichero ni se muestra en los
  errores.
- El dataset de Cagliari viene en RAR. Se descomprime con `bsdtar`: el `tar` de
  Windows 10/11, o `libarchive-tools` en Linux.
- Las siguientes ejecuciones leen la caché y funcionan sin red.
- La semilla es fija (`seed`), así que con la misma caché y la misma versión de
  Python se obtienen exactamente los mismos ficheros.
- El generador valida cada CSV y lo genera dos veces para comprobar que sale
  idéntico. Si algo falla, termina con código 1.
- Las salidas con `--scale` (`out/load-30d-x*.csv`) no se suben al repositorio:
  están en el `.gitignore`.
- Si falta algún fichero de la caché (por ejemplo, porque se ha borrado a
  mano), se vuelve a descargar o a descomprimir. Con la caché borrada entera y
  descargada de nuevo, los CSV salieron idénticos.
- El generador respeta los finales de línea que ya tienen los ficheros, así
  que regenerarlos sin cambios no los marca como modificados en git.

## Cómo se usan con el reproductor

`replay.py` hace de plataforma de la red de sensores: lee un CSV de `out/` y
llama a `POST /api/sensor-alerts` de emergency-sensors con cada alarma en su
momento.

```bash
python tools/sensor-alerts/replay.py out/demo-2026-03-21.csv --speed 0
python tools/sensor-alerts/replay.py out/load-30d.csv --speed 60 --shift-to-now
```

| opción | por defecto | qué hace |
|---|---|---|
| `--speed` | `1` | `1` = tiempo real; `60` = un día en 24 min; `0` = todo seguido, lo más rápido posible |
| `--shift-to-now` | no | Desplaza todas las fechas para que la primera alarma sea ahora |
| `--url` | `http://localhost:8082/api/sensor-alerts` | Punto de entrada |
| `--batch` | `1` | Alarmas como mucho por petición cuando varias tocan a la vez |
| `--max-retries` | `30` | Reintentos de una petición que recibe 503 o no conecta |

- **Qué se envía.** De cada fila, `alertId` (= `alarm_id`), `sensorId`,
  `sensorKind`, `incidentType`, `latitude`, `longitude` y `alertAt`. Las columnas
  `false_alarm`, `ignition_at`, `subtype` y `zone_code` no se envían: sirven para
  evaluar lo que hace el sistema, que tiene que funcionar sin conocerlas.
- **Fechas.** Por defecto `alertAt` es el `alarm_at` del CSV, así que la demo
  encaja con la reproducción de FIRMS de esas fechas (perfil `replay` de
  emergency-sensors). Las alarmas forestales y los focos del satélite caen a
  menos de 2 km y 24 h, y el núcleo los une.
  - Con `--shift-to-now`, la primera alarma se envía con la hora actual y las
    demás mantienen su separación. Así ya no coinciden con los focos de esas
    fechas.
  - La velocidad solo cambia cuándo se envían, no las fechas: a `--speed 60` y
    con `--shift-to-now`, las fechas de 30 días se reparten en 30 días aunque se
    envíen en 12 horas.
- **Errores.**
  - Si recibe 503 o no conecta, reintenta la misma petición. Si agota los
    reintentos, se detiene y dice cuántas alarmas quedaron sin enviar.
  - Una respuesta 400 cuenta como rechazada y se muestra el motivo de las
    primeras.
  - Al final da un resumen: enviadas, aceptadas, rechazadas, sin respuesta,
    reintentos y tiempo. Termina con código 0 solo si se aceptaron todas.
- **Reenvíos.** Repetir una reproducción no crea incidentes nuevos: el `alertId`
  es el id del evento, y el núcleo ignora uno que ya tiene. Para repetir una
  prueba desde cero hay que vaciar los incidentes del grafo.

## Formato del CSV

Hay una fila por alarma, ordenadas por `alarm_at`.

| columna | contenido |
|---|---|
| `alarm_id` | Identificador único de la alarma (`DEMO20260321-000001`, `LOAD30D-000001`) |
| `alarm_at` | Hora de la alarma, ISO 8601 en UTC |
| `sensor_id` | Sensor que avisa. El mismo edificio o nodo forestal tiene siempre el mismo id |
| `sensor_kind` | Tipo de sensor (ver abajo) |
| `incident_type` | `FOREST_FIRE` o `STRUCTURE_FIRE` (nombres del núcleo) |
| `subtype` | `vegetation`, `dwelling`, `industrial`, `container`, `vehicle` u `other` |
| `latitude`, `longitude` | Posición del sensor (WGS84) |
| `zone_code` | Código INE del municipio, calculado con los mismos polígonos del IGN que usa el detector |
| `ignition_at` | Hora de inicio del incendio. Está vacía en las falsas alarmas: no hay incendio |
| `false_alarm` | `true` en las falsas alarmas. Solo sirve para evaluar y no se enviará al sistema |

La gravedad no va en el CSV: la pone el detector (IGP 0 para `FOREST_FIRE` y
nivel 1 para `STRUCTURE_FIRE`).

Tipos de sensor (**suposición**: la red es hipotética):

| subtype | sensor_kind | escenario de detección |
|---|---|---|
| `vegetation` | `FOREST_GAS`: nodo de gas forestal, como el BME688 de Dryad Silvanet | exterior |
| `dwelling` | `SMOKE`: detector de humo | con llama o latente |
| `industrial` | `MULTI`: detector multicriterio (humo y CO) | con llama o latente |
| `other` (otros edificios) | `SMOKE` | con llama o latente |
| `other` (vía pública), `container`, `vehicle` | `HEAT`: sensor de temperatura del contenedor o de la vía | con llama |

## Cómo se construye

### Incendios forestales (posiciones reales del satélite)

1. Se descargan los focos SP (calidad estándar) de NASA FIRMS de las tres fuentes
   VIIRS (S-NPP, NOAA-20 y NOAA-21), del 18/02 al 22/03/2026, de toda la
   península. Hace falta la península para saber cuándo pasaron los satélites,
   también en las pasadas sin focos en Cantabria.
2. Se aplican los mismos filtros que el detector, leídos de su
   `application.properties`: confianza `n` o `h`, fuentes fijas de calor (las
   acerías de Nueva Montaña y Boo) y dentro de los polígonos de Cantabria.
3. Se agrupan con la regla del núcleo: dos focos son el mismo incendio si están
   a menos de 2 km y 24 h. El núcleo nunca fusiona dos incidentes ya abiertos,
   así que su resultado depende del orden en que llegan los focos, y ese orden
   (particiones de Kafka) no se puede reproducir. Aquí un incendio es cada grupo
   conexo de focos, que es lo que obtiene el núcleo cuando el orden no parte un
   incendio. Comprobación: con los focos del 21-22/03 salen 151 focos aceptados
   y 29 incendios, con el mismo reparto de tamaños (de 1 a 39 focos) que la
   prueba real del núcleo con el perfil `replay`.
4. **Ventanas de paso**: los tres satélites cruzan la península en dos ventanas
   al día, hacia las 02 y las 13 UTC. Una ventana es un grupo de pasadas
   separado del siguiente por más de 3 h. Se leen de las horas de todos los focos
   de la península.
5. **Encendido** (`ignition_at`): entre el final de la ventana de paso anterior
   y la primera observación del incendio.
   - Si el incendio hubiera ardido durante la ventana anterior, alguno de los
     tres satélites lo habría visto: VIIRS detecta fuegos de unos cientos de m²
     y el incendio ya era visible en la ventana siguiente.
   - Dentro de un mismo paso no se usa la pasada de otro satélite como límite.
     Que un satélite no vea un fuego pequeño 25 minutos antes que otro no
     demuestra que no existiera.
   - **Suposición**: el encendido es equiprobable en ese intervalo, y la alarma
     del sensor llega antes que la observación del satélite (encendido ≤ primera
     observación − retardo). Un incendio solo se ve desde el satélite cuando ha
     crecido, y eso tarda más que el retardo del sensor, que es de minutos.
   - **Suposición**: en la demo el encendido se acota al día 21/03, porque el
     CSV es de ese día.
6. **Nodo de sensor**:
   - Solo entran los incendios cuyo intervalo de encendido se solapa con el
     periodo al menos 1 h.
   - De ellos, una parte tiene un nodo cerca (`forest_coverage`, por defecto
     50 %), elegida con la semilla fija.
   - El nodo está a 100-500 m del primer foco del incendio, en una dirección al
     azar y dentro de uno de los 102 municipios. Así el núcleo une la alarma y
     los focos del satélite, que están a menos de 2 km.
   - `alarm_at` es `ignition_at` más el retardo exterior.
7. Con `--scale` > 1 se añaden incendios como los reales del periodo, elegidos
   al azar entre ellos y desplazados 1-5 km para que cada uno sea un incidente
   distinto (**suposición**).

### Incendios urbanos (ritmos, repartos y posiciones reales)

- **Ritmo anual**:
  - Fundación MAPFRE y APTB contaron 133.417 incendios en España en 2024,
    30.824 de ellos en edificios y 19.411 en viviendas.
  - Se escalan con la población del INE a 1/7/2024. Las cifras exactas están en
    «Cifras calculadas».
  - Las viviendas y el resto de edificios salen directamente de esas cifras.
- **Reparto por tipo**:
  - Los edificios que no son viviendas se reparten entre industria y otros
    edificios según la serie 2022-2024 del SPEIS de Vitoria-Gasteiz, el único
    servicio del norte que publica el desglose completo.
  - Los incendios exteriores (contenedores, vehículos y vía pública) se calculan
    con la proporción exteriores/edificios de esa misma serie.
  - Se dejan fuera los de vegetación (son los forestales), los «sin
    intervención» y las inspecciones.
  - Bilbao, Bizkaia y Logroño sirven de comprobación (ver «Comprobación con
    otros servicios del norte»).
- **Hora del día**: incendios por hora local del SPEIS de Vitoria-Gasteiz 2024
  (641 incendios), pasada a UTC con el horario de verano.
  - La curva de la Comunidad de Madrid cuenta todos los servicios (rescates,
    avispas…), no solo incendios, así que se usa solo para comparar. Los picos
    coinciden: mediodía y primera hora de la noche.
  - El informe de Madrid de 2025 da 404, así que se usa el de 2024.
- **Mes y día de la semana**: no hay datos mensuales de incendios urbanos del
  norte en forma de tabla (Vitoria y Madrid solo publican el gráfico), así que no
  hay estacionalidad mensual (**suposición**). El día de la semana tampoco tiene
  efecto (**suposición**).
- **Incendios de cada hora**: se sortean con una distribución de Poisson de media
  ritmo anual / 365 × peso de esa hora × `scale`.
- **Posiciones**:
  - Viviendas: edificios residenciales del Catastro, con probabilidad
    proporcional a su número de viviendas.
  - Industria: edificios industriales, proporcional a su superficie.
  - Otros edificios: agrícolas, oficinas, comercio y servicios públicos,
    proporcional a su superficie.
  - La posición es el centroide de la huella del edificio.
  - Contenedores: un contenedor de OpenStreetMap al azar.
  - Vehículos: un punto al azar de las carreteras y calles de OpenStreetMap,
    proporcional a la longitud.
  - Vía pública: igual, en calles residenciales, peatonales y terciarias.
  - Si un punto cae fuera de los 102 municipios, se sortea otro.

### Retardo de detección (de `ignition_at` a `alarm_at`)

Por escenario. Los valores salen de datos en bruto, no de cifras redondeadas:

| escenario | fuente | cómo |
|---|---|---|
| con llama | NIST TN 1947, ensayos en sala de ANSI/UL 217 con espuma de poliuretano en llamas | Tiempo de alarma de cada detector real (iónico, fotoeléctrico, con CO…), medido desde la ignición con soplete. Se sortea uno de esos tiempos |
| latente | NIST TN 1947, espuma latente iniciada con un cigarrillo | Igual, desde que se coloca el cigarrillo |
| exterior | Dataset de Cagliari: quemas al aire libre de vegetación mediterránea con sensores BME688/BME690 a unos 100 m | Para cada grabación con al menos 10 min de fondo, primer minuto tras el inicio de la primera quema anotada en que la resistencia del sensor de gas baja del 70 % de su línea base (**suposición**: el umbral). A ese tiempo se suma el que tarda el humo en recorrer el resto de la distancia al nodo, con un viento de 1-3 m/s (**suposición**) |

En los edificios, el 25 % de los incendios empieza latente (**suposición**, sin
fuente). Contenedores, vehículos y vía pública usan el escenario con llama
(**suposición**: el sensor de temperatura reacciona como un detector ante un
fuego con llama).

Dryad publica que Silvanet detecta el fuego «en minutos desde la ignición» y
«en torno a 3 minutos». Son nodos bajo el dosel, cerca del fuego; las grabaciones
de Cagliari a 100 m dan más (ver «Cifras calculadas»). El rango de 1-60 min del
documento de investigación no aparece en las páginas públicas de Dryad, así que
no se usa.

### Falsas alarmas

- **`SMOKE` y `MULTI` (edificios)**: hay un dato real, de Inglaterra. Son las
  falsas alarmas por aparatos (detectores y sistemas de alarma) por cada
  incendio en edificios, según la tabla FIRE0102 del Home Office. Se aplica el
  mismo cociente a viviendas, industria y otros edificios, porque la tabla no los
  separa (**suposición**: el cociente de Inglaterra vale para Cantabria). La cifra
  está en «Cifras calculadas».
- **`HEAT` y `FOREST_GAS`**: no hay una fuente pública. Son el 10 % de sus
  alarmas (`false_share_heat` y `false_share_forest_gas`; **suposición**).
- **Posición**: como la de una alarma real de ese tipo.
  - Las urbanas, en los mismos edificios, contenedores o calles.
  - Las forestales, en un nodo a 100-500 m de un incendio real del periodo
    (los nodos se ponen donde arde), pero no de uno que esté ardiendo ese día,
    porque si no se uniría a él.
- **Hora**:
  - Las urbanas siguen la misma curva horaria que los incendios (**suposición**).
  - Las forestales se reparten de forma uniforme en el periodo (**suposición**).

## Parámetros

<!-- PARAMETROS:INICIO -->
| parámetro | valor por defecto | qué es | origen |
|---|---|---|---|
| `seed` | 20260321 | Semilla de todos los sorteos | elección |
| `demo_date` | 2026-03-21 | Día de la demo (00:00-24:00 UTC) | elección |
| `load_start` | 2026-02-20 | Primer día del CSV de experimentos | elección |
| `load_days` | 30 | Días del CSV de experimentos | elección |
| `scale` | 1 | Multiplica todos los ritmos del CSV de experimentos (x10, x100...) | elección |
| `forest_coverage` | 0.5 | Parte de los incendios forestales con un nodo de sensor cerca | **suposición** |
| `sensor_min_distance_m` | 100.0 | Distancia mínima del nodo forestal al primer foco | **suposición** |
| `sensor_max_distance_m` | 500.0 | Distancia máxima del nodo forestal al primer foco | **suposición** |
| `wind_min_ms` | 1.0 | Viento mínimo que lleva el humo al nodo (m/s) | **suposición** |
| `wind_max_ms` | 3.0 | Viento máximo que lleva el humo al nodo (m/s) | **suposición** |
| `gas_alarm_ratio` | 0.7 | Alarma forestal: resistencia del sensor de gas por debajo de esta fracción de la línea base | **suposición** |
| `smoldering_share` | 0.25 | Parte de los incendios en edificios que empiezan latentes | **suposición** |
| `false_share_heat` | 0.1 | Parte de falsas alarmas de los sensores HEAT (contenedores, vehículos, vía pública) | **suposición** |
| `false_share_forest_gas` | 0.1 | Parte de falsas alarmas de los nodos forestales FOREST_GAS | **suposición** |
| `synthetic_fire_min_km` | 1.0 | Con scale > 1: desplazamiento mínimo de los incendios forestales añadidos | **suposición** |
| `synthetic_fire_max_km` | 5.0 | Con scale > 1: desplazamiento máximo de los incendios forestales añadidos | **suposición** |
<!-- PARAMETROS:FIN -->

## Fuentes

| fuente | qué se usa | licencia | qué va al repositorio |
|---|---|---|---|
| [NASA FIRMS](https://firms.modaps.eosdis.nasa.gov/), VIIRS 375 m SP (S-NPP, NOAA-20, NOAA-21) | Focos del 18/02 al 22/03/2026 | Datos de misiones de NASA: CC0, sin restricciones ([política de uso](https://www.earthdata.nasa.gov/engage/open-data-services-software-policies/data-use-guidance)). Se pide citar «NASA FIRMS» ([FAQ](https://www.earthdata.nasa.gov/data/tools/firms/faq)) | Posiciones de los nodos derivadas de los focos |
| IGN, recintos municipales (BDLJE), ya en `src/main/resources/geo` | `zone_code` y la comprobación de que todo está en Cantabria | CC BY 4.0 | Nada nuevo |
| [Catastro, INSPIRE Buildings](https://www.catastro.hacienda.gob.es/webinspire/index.html), ATOM por municipio | Uso, viviendas, superficie y huella de los edificios de los 102 municipios. Son 103 ficheros: Santander tiene el código catastral 39900, y 39103 es la Comunidad de Campoo y Cabuérniga. Los códigos del Catastro no son los del INE, así que no se usan: el `zone_code` sale siempre de los polígonos del IGN | [Licencia de la DG del Catastro](https://www.catastro.hacienda.gob.es/webinspire/documentos/Licencia.pdf): se permite el uso público de la información transformada, citando a la DG del Catastro como autora y titular. No se puede difundir la información original | Solo puntos transformados (el centroide de la huella, convertido a WGS84) dentro de alarmas sintéticas. Los ficheros originales se quedan en la caché |
| [OpenStreetMap](https://www.openstreetmap.org/copyright) vía Overpass | Contenedores (`amenity=recycling` + `recycling_type=container`, `amenity=waste_disposal`) y carreteras y calles | ODbL 1.0, © colaboradores de OpenStreetMap | Pocos puntos por fichero (ver «Licencia de los CSV») |
| [Dataset Smoke Detection](https://data.mendeley.com/datasets/48j7mm8k56/1), Universidad de Cagliari (M. Anedda), Mendeley Data, DOI 10.17632/48j7mm8k56.1 | Respuesta del sensor de gas a quemas de vegetación a unos 100 m | CC BY 4.0 | Nada: solo los retardos calculados (ver «Cifras calculadas») |
| [Data on Smoke Alarm Performance](https://www.nist.gov/el/fire/engineered-fire-safety/data-smoke-alarm-performance), compilación de NIST TN 1947, DOI 10.18434/T4530X | Tiempos de alarma en sala: llama, latente y cocina | [NIST](https://www.nist.gov/open/license): uso libre | Nada: solo los tiempos resumidos |
| [Home Office, Fire statistics data tables, FIRE0102](https://www.gov.uk/government/statistical-data-sets/fire-statistics-data-tables) | Falsas alarmas por aparatos e incendios en edificios, Inglaterra | Open Government Licence v3.0 | Las cifras |
| [INE, Estadística Continua de Población, tabla 56940](https://www.ine.es/jaxiT3/Tabla.htm?t=56940) | Población de España y de Cantabria a 1/7/2024 | Reutilización permitida citando la fuente (INE) | Las cifras |
| Fundación MAPFRE y APTB, «Víctimas de incendios y explosiones en España 2024» (nov. 2025), según [Escudo Digital](https://www.escudodigital.com/interior/234-personas-murieron-en-2024-en-incendios-y-explosiones.html) | Incendios en España en 2024: total, en edificios y en viviendas | Cifras citadas | Las cifras |
| [SPEIS Vitoria-Gasteiz, Memoria 2024](https://www.vitoria-gasteiz.org/docs/wb021/contenidosEstaticos/adjuntos/es/72/96/107296.pdf) | Incendios por tipo de 2022 a 2024 (p. 9) e incendios por hora de 2024 (p. 12) | Cifras citadas | Las cifras (en `sensoralerts/config.py`) |
| [Comunidad de Madrid, Informe de datos del CBCM 2024](https://www.comunidad.madrid/docs/assets/2025/10/28/informe_datos_cbcm_2024_v1.pdf) | Servicios por hora (p. 11), solo para comparar | Cifras citadas | Las cifras |
| [Bilbao](https://www.deia.eus/bilbao/2025/03/25/bomberos-bilbao-aumentan-actividad-recibir-9439725.html), [Bizkaia](https://www.bizkaia.eus/es/web/comunicacion/noticias/-/news/detailView/bizkaiko-suhiltzaileek-6640-irteera-egin-zituzten-2025ean-egunean-12-eskuhartze-batez-beste) y [Logroño](https://nuevecuatrouno.com/2025/03/31/bomberos-logrono-balance-actuaciones-salvamentos-incendios/), balances en prensa | Comprobación del reparto por tipo | Cifras citadas | Las cifras |
| [Dryad](https://www.dryad.net/) | Lo que publica sobre el tiempo de detección de Silvanet | Cita | Nada |

### Comprobación con otros servicios del norte

<!-- NORTE:INICIO -->
| servicio | exteriores / edificios | cociente | contenedores / viviendas | cociente |
|---|---|--:|---|--:|
| Vitoria-Gasteiz 2022-2024 (modelo) | 803 / 796 | 1,01 | 335 / 472 | 0,71 |
| Bilbao 2024 | (377 + 7) / (324 + 12) | 1,14 | - | - |
| Bizkaia 2025 | 508 / (398 + 68) | 1,09 | - | - |
| Logroño 2024 | - | - | 95 / 100 | 0,95 |

Cifras de prensa: Bilbao 2024: 788 incendios: 377 en vía pública, 324 en viviendas, 12 en otros edificios, 7 en vehículos; Bizkaia 2025: 1.714 incendios: 508 exteriores (contenedores, vehículos, mobiliario), 398 en viviendas u otras edificaciones, 68 industriales; Logroño 2024: 383 incendios: 100 en viviendas, 95 en contenedores, 76 agrícolas o forestales.
<!-- NORTE:FIN -->

### Fuentes que no se han usado

| fuente | por qué |
|---|---|
| Informe del CBCM de Madrid de 2025 | La URL da 404. Se usa el de 2024 |
| PDF del informe de Fundación MAPFRE/APTB | El servidor responde 403 a los scripts. Las tres cifras se toman de la prensa |
| Curva horaria de Madrid como curva del modelo | Cuenta todos los servicios, no solo incendios. Vitoria publica incendios por hora y se usa la suya |
| Indoor Fire Dataset de la Universidad de Magdeburgo (OVGU) | Trae series de sensores, pero no la decisión de un detector real. Para sacar retardos habría que inventar un umbral, y NIST TN 1947 ya da tiempos de alarma medidos de detectores reales. Se descargó para revisarlo y se borró |
| NIST FR 4016, 4017 y 4019; UL FSRI | No se descargaron: TN 1947 cubre los escenarios con llama, latente y de molestia con tiempos de alarma medidos |
| Rango de 1-60 min de Dryad | No aparece en sus páginas públicas, que solo dicen «en minutos» y «en torno a 3 minutos» |
| EGIF y DGT DATEX II | No hacen falta: los incendios forestales salen de FIRMS y los vehículos se colocan en las carreteras de OpenStreetMap |

## Cifras calculadas

Estas cifras las escribe el generador en cada ejecución.

<!-- CIFRAS:INICIO -->
| cifra | valor |
|---|---|
| NIST TN 1947, fuego con llama (FFoam) | n = 130, mín. 99 s, mediana 170 s, máx. 263 s; sin alarma en 5 ensayos |
| NIST TN 1947, fuego latente (SFoam) | n = 121, mín. 590 s, mediana 821 s, máx. 1257 s; sin alarma en 14 ensayos |
| NIST TN 1947, cocina «Broiling Hamburgers» (molestia) | saltó la alarma en 110 de 135 ensayos |
| NIST TN 1947, cocina «Frying Hamburger» (molestia) | saltó la alarma en 91 de 135 ensayos |
| NIST TN 1947, cocina «Stir-frying Vegetables» (molestia) | saltó la alarma en 97 de 135 ensayos |
| NIST TN 1947, cocina «Toasting Bread» (molestia) | saltó la alarma en 21 de 66 ensayos |
| Cagliari, sensor de gas a unos 100 m | 32 sensores-grabación con alarma; retardo de 14 a 20 min (mediana 16 min) |
| INE, población a 1/7/2024 | España 48.821.936; Cantabria 591.395 |
| Incendios al año en Cantabria por población (todos) | 1616 |
| Incendios urbanos al año en Cantabria: dwelling | 235.1 |
| Incendios urbanos al año en Cantabria: industrial | 38.4 |
| Incendios urbanos al año en Cantabria: other_building | 99.8 |
| Incendios urbanos al año en Cantabria: container | 157.1 |
| Incendios urbanos al año en Cantabria: vehicle | 94.8 |
| Incendios urbanos al año en Cantabria: street | 124.8 |
| Incendios urbanos al año en Cantabria: total | 750.0 (2.05 al día) |
| Inglaterra (Year ending June 2026): falsas alarmas por aparatos / incendios en edificios | 178.003 / 39.478 = 4.51 falsas por incendio real |
| Edificios del Catastro leídos (en uso) | 142.768 |
| Contenedores de OpenStreetMap | 3.573 |
| Tramos de carretera de OpenStreetMap (vehículos / vía pública) | 572.929 / 304.530 |
| Focos SP de FIRMS descargados (península) | 9.949 |
| Ventanas de paso de los satélites | 66 |
| Focos aceptados en Cantabria (filtros del detector) | 1153 |
| Incendios en Cantabria agrupados como el núcleo | 95 |
| Comprobación: réplica del 21-22/03/2026 | 151 focos aceptados, 29 incendios |
<!-- CIFRAS:FIN -->

## Resumen de los CSV

<!-- RESUMEN:INICIO -->
### `out/demo-2026-03-21.csv` (14 filas)

14 alarmas: 9 de incendios reales y 5 falsas.

**Filas por tipo y subtipo**

| incident_type | subtype | reales | falsas | total |
|---|---|--:|--:|--:|
| FOREST_FIRE | vegetation | 8 | 1 | 9 |
| STRUCTURE_FIRE | container | 1 | 0 | 1 |
| STRUCTURE_FIRE | dwelling | 0 | 1 | 1 |
| STRUCTURE_FIRE | other | 0 | 3 | 3 |

**Municipios con más alarmas (10 primeros)**

| zone_code | municipio | alarmas |
|---|---|--:|
| 39004 | Arenas de Iguña | 2 |
| 39071 | San Pedro del Romeral | 2 |
| 39075 | Santander | 2 |
| 39018 | Cartes | 1 |
| 39020 | Castro-Urdiales | 1 |
| 39030 | Guriezo | 1 |
| 39069 | San Felices de Buelna | 1 |
| 39083 | Soba | 1 |
| 39087 | Torrelavega | 1 |
| 39091 | Valdáliga | 1 |

**Alarmas por hora del día (UTC)**

| hora | 00 | 01 | 02 | 03 | 04 | 05 | 06 | 07 | 08 | 09 | 10 | 11 |
|---|--:|--:|--:|--:|--:|--:|--:|--:|--:|--:|--:|--:|
| alarmas | 2 | 0 | 1 | 1 | 0 | 0 | 1 | 0 | 0 | 0 | 1 | 2 |
| hora | 12 | 13 | 14 | 15 | 16 | 17 | 18 | 19 | 20 | 21 | 22 | 23 |
| alarmas | 2 | 0 | 0 | 0 | 1 | 1 | 1 | 1 | 0 | 0 | 0 | 0 |

**Retardo de detección por escenario (minutos, de ignition_at a alarm_at)**

| escenario | alarmas | mín. | mediana | p90 | máx. |
|---|--:|--:|--:|--:|--:|
| con llama | 1 | 2,4 | 2,4 | 2,4 | 2,4 |
| latente | 0 | - | - | - | - |
| exterior | 8 | 16,4 | 18,2 | 20,9 | 20,9 |

**Falsas alarmas por tipo de sensor**

| sensor_kind | alarmas | falsas | % falsas |
|---|--:|--:|--:|
| FOREST_GAS | 9 | 1 | 11 % |
| SMOKE | 4 | 4 | 100 % |
| MULTI | 0 | 0 | - |
| HEAT | 1 | 0 | 0 % |

**Incendios forestales con sensor: alarma frente al satélite**

| incendio | municipio | encendido (UTC) | alarma del sensor (UTC) | primera observación del satélite (UTC) | adelanto (min) |
|---|---|---|---|---|--:|
| F0068 | San Pedro del Romeral | 21/03 00:07 | 21/03 00:24 | 21/03 01:29 | 64 |
| F0069 | Arenas de Iguña | 21/03 00:20 | 21/03 00:40 | 21/03 01:29 | 48 |
| F0072 | San Felices de Buelna | 21/03 01:55 | 21/03 02:15 | 21/03 02:19 | 4 |
| F0082 | Arenas de Iguña | 21/03 03:13 | 21/03 03:29 | 21/03 13:43 | 613 |
| F0080 | Guriezo | 21/03 05:53 | 21/03 06:14 | 21/03 12:54 | 400 |
| F0078 | Vega de Pas | 21/03 09:52 | 21/03 10:08 | 21/03 12:54 | 165 |
| F0074 | Soba | 21/03 11:18 | 21/03 11:37 | 21/03 12:03 | 25 |
| F0077 | Valdáliga | 21/03 11:47 | 21/03 12:04 | 21/03 12:33 | 29 |

Filas con la posición tomada de OpenStreetMap: 1.

### `out/load-30d.csv` (243 filas)

243 alarmas: 103 de incendios reales y 140 falsas.

**Filas por tipo y subtipo**

| incident_type | subtype | reales | falsas | total |
|---|---|--:|--:|--:|
| FOREST_FIRE | vegetation | 41 | 5 | 46 |
| STRUCTURE_FIRE | container | 16 | 1 | 17 |
| STRUCTURE_FIRE | dwelling | 18 | 85 | 103 |
| STRUCTURE_FIRE | industrial | 2 | 8 | 10 |
| STRUCTURE_FIRE | other | 20 | 38 | 58 |
| STRUCTURE_FIRE | vehicle | 6 | 3 | 9 |

**Municipios con más alarmas (10 primeros)**

| zone_code | municipio | alarmas |
|---|---|--:|
| 39075 | Santander | 50 |
| 39087 | Torrelavega | 12 |
| 39016 | Camargo | 10 |
| 39020 | Castro-Urdiales | 8 |
| 39035 | Laredo | 8 |
| 39008 | El Astillero | 6 |
| 39042 | Medio Cudeyo | 6 |
| 39097 | Vega de Pas | 5 |
| 39009 | Bárcena de Cicero | 4 |
| 39026 | Corvera de Toranzo | 4 |

**Alarmas por hora del día (UTC)**

| hora | 00 | 01 | 02 | 03 | 04 | 05 | 06 | 07 | 08 | 09 | 10 | 11 |
|---|--:|--:|--:|--:|--:|--:|--:|--:|--:|--:|--:|--:|
| alarmas | 6 | 9 | 3 | 2 | 3 | 3 | 10 | 9 | 3 | 12 | 9 | 9 |
| hora | 12 | 13 | 14 | 15 | 16 | 17 | 18 | 19 | 20 | 21 | 22 | 23 |
| alarmas | 14 | 17 | 21 | 17 | 13 | 9 | 18 | 7 | 13 | 13 | 13 | 10 |

**Retardo de detección por escenario (minutos, de ignition_at a alarm_at)**

| escenario | alarmas | mín. | mediana | p90 | máx. |
|---|--:|--:|--:|--:|--:|
| con llama | 55 | 1,9 | 2,8 | 3,4 | 3,7 |
| latente | 7 | 11,1 | 14,4 | 16,4 | 16,9 |
| exterior | 41 | 15,8 | 18,4 | 22,0 | 22,6 |

**Falsas alarmas por tipo de sensor**

| sensor_kind | alarmas | falsas | % falsas |
|---|--:|--:|--:|
| FOREST_GAS | 46 | 5 | 11 % |
| SMOKE | 147 | 121 | 82 % |
| MULTI | 10 | 8 | 80 % |
| HEAT | 40 | 6 | 15 % |

Filas con la posición tomada de OpenStreetMap: 40.
<!-- RESUMEN:FIN -->

## Licencia de los CSV

Los CSV son datos sintéticos construidos con las fuentes anteriores. Si se
publican, hay que mantener estas atribuciones:

- NASA FIRMS.
- IGN (CC BY 4.0).
- Dirección General del Catastro: autora y titular de la información de la que
  derivan las posiciones de los edificios. Los CSV no son cartografía ni
  información catastral.
- Universidad de Cagliari (CC BY 4.0).
- NIST.
- Home Office (Open Government Licence v3.0).
- INE.
- © colaboradores de OpenStreetMap (ODbL).

Las filas con posición de OpenStreetMap (contenedores, vehículos y vía pública)
son menos de 100 en cada CSV del repositorio; la cifra exacta está en el
resumen. Por debajo de 100 elementos y en una extracción única, la [guía de la
OSMF](https://osmfoundation.org/wiki/Licence/Community_Guidelines/Substantial_-_Guideline)
no lo considera una parte sustancial. Las salidas con `--scale` superan esa
cifra: si se publicaran, tendrían que ir con licencia ODbL.
