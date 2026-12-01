# Fuentes de calor fijas

Script que busca en un año de datos del satélite los sitios de Cantabria que
siempre están calientes (industrias), para que el detector no los tome por
incendios.

## Qué calcula

`fuentes-fijas.ps1` descarga de NASA FIRMS un año de focos de calidad estándar
(SP) de los tres satélites VIIRS (S-NPP, NOAA-20 y NOAA-21) en el rectángulo de
Cantabria. Se queda con los que la NASA marca como `type=2` («other static land
source»).

Después los agrupa: cada foco se une al grupo cuyo centro está a menos de 1 km,
o abre uno nuevo. El centro es la media de sus focos. El radio propuesto es la
distancia del foco más alejado más 375 m (el tamaño del píxel de VIIRS),
redondeado a 100 m por arriba, con un mínimo de 500 m.

## Cómo se ejecuta

Necesita la clave de FIRMS en la variable de entorno `FIRMS_MAP_KEY`. La clave no
se escribe en ningún fichero ni en la consola.

```powershell
.\fuentes-fijas.ps1
```

Tarda un rato: descarga un año por satélite en bloques de 5 días, el máximo de
la API. Escribe junto al script:

| fichero | contenido |
|---|---|
| `fuentes-fijas-focos.csv` | Cada foco `type=2` |
| `fuentes-fijas-grupos.csv` | Los grupos, con centro, radio propuesto, número de focos y días |
| `fuentes-fijas-resumen.txt` | Recuento por satélite y tipo |

## Resultado

Con los datos del 01/09/2025 al 31/08/2026, los 226 focos `type=2` caen en dos
sitios:

| sitio | latitud | longitud | radio | focos | días |
|---|---|---|---|---|---|
| Ferroaleaciones de Boo (El Astillero) | 43.41073 | -3.84000 | 900 m | 122 | 83 |
| Acería de Nueva Montaña (Santander) | 43.44226 | -3.84419 | 700 m | 104 | 74 |

Los nombres de los sitios se han puesto a mano según su posición; el script solo
da las coordenadas.

Esta lista está copiada en `sensors.detector.static-heat-sources` de
`src/main/resources/application.properties`. Los centros y los radios coinciden.
El detector descarta los focos que caen dentro de esos radios, porque los datos
casi en tiempo real (NRT) que usa no traen la marca `type`. Si se vuelve a
ejecutar el script y cambian los grupos, hay que actualizar
`application.properties` a mano.

Datos: NASA FIRMS (CC0; la NASA pide citar «NASA FIRMS»).
