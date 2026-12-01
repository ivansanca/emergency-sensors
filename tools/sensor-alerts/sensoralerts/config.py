"""Paths, parameters and the published figures the generator relies on.

Every number that is not computed from a downloaded file is written here
together with its source, so that DATOS.md and the code cannot drift apart.
"""

from __future__ import annotations

import pathlib
from dataclasses import dataclass, fields
from datetime import date

TOOL_DIR = pathlib.Path(__file__).resolve().parent.parent
REPO_DIR = TOOL_DIR.parent.parent
CACHE_DIR = TOOL_DIR / "cache"
OUT_DIR = TOOL_DIR / "out"
DATOS_MD = TOOL_DIR / "DATOS.md"

# The detector's own boundaries and settings: the alarms must be placed with
# exactly the polygons and filters the application uses.
MUNICIPALITIES_GEOJSON = REPO_DIR / "src/main/resources/geo/cantabria-municipios.geojson"
APPLICATION_PROPERTIES = REPO_DIR / "src/main/resources/application.properties"

# Identifies the script to the services that ask for a User-Agent (Overpass).
USER_AGENT = "sensor-alerts-generator/1.0 (test data tool)"


@dataclass(frozen=True)
class Param:
    value: object
    description: str
    source: str  # "dato", "suposición" or "núcleo"


@dataclass
class Params:
    """Generator parameters. Defaults reproduce the committed CSV files."""

    seed: int = 20260321
    demo_date: date = date(2026, 3, 21)
    load_start: date = date(2026, 2, 20)
    load_days: int = 30
    scale: int = 1
    forest_coverage: float = 0.5
    sensor_min_distance_m: float = 100.0
    sensor_max_distance_m: float = 500.0
    wind_min_ms: float = 1.0
    wind_max_ms: float = 3.0
    gas_alarm_ratio: float = 0.7
    smoldering_share: float = 0.25
    false_share_heat: float = 0.10
    false_share_forest_gas: float = 0.10
    synthetic_fire_min_km: float = 1.0
    synthetic_fire_max_km: float = 5.0

    def describe(self) -> list[tuple[str, object, str, str]]:
        """(name, value, description, origin) for DATOS.md."""
        info = PARAM_INFO
        return [(f.name, getattr(self, f.name), *info[f.name]) for f in fields(self)]


PARAM_INFO: dict[str, tuple[str, str]] = {
    "seed": ("Semilla de todos los sorteos", "elección"),
    "demo_date": ("Día de la demo (00:00-24:00 UTC)", "elección"),
    "load_start": ("Primer día del CSV de experimentos", "elección"),
    "load_days": ("Días del CSV de experimentos", "elección"),
    "scale": ("Multiplica todos los ritmos del CSV de experimentos (x10, x100...)", "elección"),
    "forest_coverage": ("Parte de los incendios forestales con un nodo de sensor cerca", "suposición"),
    "sensor_min_distance_m": ("Distancia mínima del nodo forestal al primer foco", "suposición"),
    "sensor_max_distance_m": ("Distancia máxima del nodo forestal al primer foco", "suposición"),
    "wind_min_ms": ("Viento mínimo que lleva el humo al nodo (m/s)", "suposición"),
    "wind_max_ms": ("Viento máximo que lleva el humo al nodo (m/s)", "suposición"),
    "gas_alarm_ratio": ("Alarma forestal: resistencia del sensor de gas por debajo de esta fracción de la línea base", "suposición"),
    "smoldering_share": ("Parte de los incendios en edificios que empiezan latentes", "suposición"),
    "false_share_heat": ("Parte de falsas alarmas de los sensores HEAT (contenedores, vehículos, vía pública)", "suposición"),
    "false_share_forest_gas": ("Parte de falsas alarmas de los nodos forestales FOREST_GAS", "suposición"),
    "synthetic_fire_min_km": ("Con scale > 1: desplazamiento mínimo de los incendios forestales añadidos", "suposición"),
    "synthetic_fire_max_km": ("Con scale > 1: desplazamiento máximo de los incendios forestales añadidos", "suposición"),
}

# ---------------------------------------------------------------------------
# Satellite data
# ---------------------------------------------------------------------------

FIRMS_BASE_URL = "https://firms.modaps.eosdis.nasa.gov"
FIRMS_SOURCES = ("VIIRS_SNPP_SP", "VIIRS_NOAA20_SP", "VIIRS_NOAA21_SP")
# Iberian Peninsula: wide enough that every overpass leaves some hotspot, so
# the pass times over Cantabria can be read from the data itself.
FIRMS_PASS_AREA = "-10,36,4,44.5"
FIRMS_MAX_DAYS_PER_REQUEST = 5
# Days before the first day of interest that are downloaded to know the
# previous overpass.
FIRMS_DAYS_BEFORE = 2

# Same grouping as the core (GroupingProperties: FOREST_FIRE 2000 m, 24 h).
CLUSTER_RADIUS_M = 2000.0
CLUSTER_WINDOW_H = 24.0
# Passes of one satellite are a few minutes long; two passes are at least an
# orbit (about 100 min) apart.
PASS_GAP_MIN = 20.0
# The three VIIRS satellites cross Cantabria within about an hour of each
# other twice a day (around 02 and 13 UTC); 3 h separates those windows.
OVERPASS_WINDOW_GAP_H = 3.0

# ---------------------------------------------------------------------------
# Urban fire rates
# ---------------------------------------------------------------------------

# Fundación MAPFRE and APTB, "Víctimas de incendios y explosiones en España
# 2024" (nov. 2025), as reported by Escudo Digital: the PDF of the foundation
# answers 403 to scripts.
SPAIN_FIRES_2024 = 133_417
SPAIN_BUILDING_FIRES_2024 = 30_824
SPAIN_DWELLING_FIRES_2024 = 19_411
# INE, Estadística Continua de Población, table 56940, 1 July 2024 (middle of
# the year of the fire figures).
INE_TABLE = 56940
INE_DATE = "2024-07-01"

# SPEIS Vitoria-Gasteiz, Memoria 2024, "Desglose de actuaciones" (p. 9), fires
# of 2022, 2023 and 2024. Vegetation fires (cultivos, matorral, monte), fires
# with no intervention and fire inspections are left out: forest fires come
# from FIRMS and the others are not fires a sensor would report.
VITORIA_FIRES = {
    "Viviendas": ("dwelling", (150, 159, 163)),
    "Industrias, almacenes y pabellones industriales": ("industrial", (24, 24, 42)),
    "Caseríos y edificaciones rurales": ("other_building", (23, 20, 11)),
    "Garajes y parkings": ("other_building", (11, 15, 20)),
    "Locales comerciales": ("other_building", (33, 35, 36)),
    "Lonjas vacías, obras": ("other_building", (7, 10, 6)),
    "Espectáculos públicos y actividades recreativas": ("other_building", (1, 2, 4)),
    "Incendio en contenedores": ("container", (133, 114, 88)),
    "Vehículos": ("vehicle", (60, 79, 63)),
    "Incendio en vía pública": ("street", (73, 80, 91)),
    "Basureros, solares, escombreras": ("street", (8, 9, 5)),
}
VITORIA_EXCLUDED = {
    "Cultivos, rastrojos, restos de podas, fardos": (31, 13, 21),
    "Matorral y ribazos": (31, 14, 6),
    "Monte": (15, 7, 4),
    "Otros incendios o sin intervención": (58, 68, 61),
    "Inspección de incendio": (14, 11, 16),
    "Intervención explosiones": (0, 1, 4),
}

# SPEIS Vitoria-Gasteiz, Memoria 2024, "Distribución horaria" (p. 12): fires
# by local hour, 641 in 2024.
VITORIA_FIRES_BY_HOUR = (22, 16, 18, 14, 12, 11, 13, 20, 18, 20, 36, 31,
                         28, 31, 43, 43, 34, 39, 36, 49, 20, 42, 25, 20)
# Comunidad de Madrid, Informe de datos del CBCM 2024 (p. 11): all services
# (not only fires) by hour, labelled 1 to 24. Only used as a comparison.
MADRID_SERVICES_BY_HOUR = (518, 378, 294, 282, 294, 361, 457, 538, 728, 799, 915, 1010,
                           1142, 1103, 1129, 1012, 1100, 1212, 1284, 1142, 1099, 1007, 837, 666)

# Cross-checks from other northern services (press reports, verified).
NORTH_CHECKS = {
    "Bilbao 2024": "788 incendios: 377 en vía pública, 324 en viviendas, 12 en otros edificios, 7 en vehículos",
    "Bizkaia 2025": "1.714 incendios: 508 exteriores (contenedores, vehículos, mobiliario), 398 en viviendas u otras edificaciones, 68 industriales",
    "Logroño 2024": "383 incendios: 100 en viviendas, 95 en contenedores, 76 agrícolas o forestales",
}

# Subtype of the CSV for each group of the urban model, the sensor that
# reports it and the fire scenario used for its detection delay.
URBAN_GROUPS = {
    "dwelling": ("dwelling", "SMOKE", "building"),
    "industrial": ("industrial", "MULTI", "building"),
    "other_building": ("other", "SMOKE", "building"),
    "container": ("container", "HEAT", "flaming"),
    "vehicle": ("vehicle", "HEAT", "flaming"),
    "street": ("other", "HEAT", "flaming"),
}

# Catastro uses (INSPIRE BU currentUse) of the buildings that hold each group.
CATASTRO_USES = {
    "dwelling": ("1_residential",),
    "industrial": ("3_industrial",),
    "other_building": ("2_agriculture", "4_1_office", "4_2_retail", "4_3_publicServices"),
}

# OpenStreetMap road classes for vehicle fires and for fires in the street.
OSM_VEHICLE_ROADS = ("motorway", "motorway_link", "trunk", "trunk_link", "primary",
                     "primary_link", "secondary", "secondary_link", "tertiary",
                     "tertiary_link", "unclassified", "residential")
OSM_STREET_ROADS = ("residential", "living_street", "pedestrian", "tertiary")

# UK Home Office, FIRE0102 (England): the 12 months used for the false
# alarm ratio of building sensors.
UK_FIRE_YEAR = "Year ending June 2026"

SENSOR_PREFIX = {"FOREST_GAS": "FG", "SMOKE": "SM", "MULTI": "MU", "HEAT": "HT"}

CSV_COLUMNS = ("alarm_id", "alarm_at", "sensor_id", "sensor_kind", "incident_type",
               "subtype", "latitude", "longitude", "zone_code", "ignition_at", "false_alarm")
