"""Readers of the downloaded sources. Each returns plain Python values."""

from __future__ import annotations

import bisect
import csv
import glob
import json
import re
import statistics
import xml.etree.ElementTree as ET
import zipfile
from dataclasses import dataclass
from datetime import datetime, timezone

from . import config, download, geo

# --- Spreadsheets (xlsx is a zip of XML files) -----------------------------------

_NS = {"m": "http://schemas.openxmlformats.org/spreadsheetml/2006/main",
       "r": "http://schemas.openxmlformats.org/officeDocument/2006/relationships"}


def read_xlsx(path) -> dict[str, dict[int, dict[int, str]]]:
    """{sheet: {row: {column: text}}}, rows and columns from 1."""
    book = zipfile.ZipFile(path)
    shared = []
    if "xl/sharedStrings.xml" in book.namelist():
        for item in ET.fromstring(book.read("xl/sharedStrings.xml")).findall("m:si", _NS):
            shared.append("".join(t.text or "" for t in item.iter("{%s}t" % _NS["m"])))
    workbook = ET.fromstring(book.read("xl/workbook.xml"))
    rels = ET.fromstring(book.read("xl/_rels/workbook.xml.rels"))
    targets = {r.get("Id"): r.get("Target") for r in rels}
    sheets = {}
    for sheet in workbook.find("m:sheets", _NS):
        target = targets[sheet.get("{%s}id" % _NS["r"])].lstrip("/")
        target = target if target.startswith("xl/") else "xl/" + target
        rows: dict[int, dict[int, str]] = {}
        for cell in ET.fromstring(book.read(target)).iter("{%s}c" % _NS["m"]):
            match = re.match(r"([A-Z]+)(\d+)", cell.get("r"))
            column = 0
            for letter in match.group(1):
                column = column * 26 + ord(letter) - 64
            value = cell.find("m:v", _NS)
            if value is None:
                continue
            text = shared[int(value.text)] if cell.get("t") == "s" else value.text
            rows.setdefault(int(match.group(2)), {})[column] = text
        sheets[sheet.get("name")] = rows
    return sheets


# --- Detection delays ----------------------------------------------------------------

def nist_alarm_times() -> dict[str, list[float]]:
    """Alarm times (s) of real smoke alarms in the NIST TN 1947 room tests.

    Flaming foam is timed from the torch ignition, smouldering foam from the
    moment the lit cigarette is placed. Tests in which the alarm did not
    sound ("NA") are counted apart. Cooking tests are nuisance sources.
    """
    sheets = read_xlsx(download.nist_summary())
    times: dict[str, list[float]] = {}
    missing: dict[str, int] = {}
    for name, rows in sheets.items():
        if not name.startswith("Room"):
            continue
        header = rows.get(2, {})
        scenario, by_column = None, {}
        for column in range(1, max(max(r) for r in rows.values()) + 1):
            if header.get(column, "").strip():
                scenario = header[column].strip()
            by_column[column] = scenario
        for row in rows.values():
            if not row.get(2, "").strip().startswith("Alarm Time"):
                continue
            for column, value in row.items():
                scenario = by_column.get(column)
                if column <= 2 or not scenario:
                    continue
                value = value.strip()
                if value.upper() == "NA":
                    missing[scenario] = missing.get(scenario, 0) + 1
                else:
                    try:
                        times.setdefault(scenario, []).append(float(value))
                    except ValueError:
                        pass
    return {"times": times, "missing": missing}


def cagliari_delays(threshold: float) -> list[dict]:
    """Delays (s) from the first annotated burn of each recording to the
    first minute in which the gas resistance of a BME688/BME690 sensor about
    100 m away falls below `threshold` times its baseline.

    The baseline is the median resistance of each heater step in the 15 min
    of background (label 0) before the burn. Recordings without 10 min of
    background are skipped. The resolution is one minute.
    """
    results = []
    for path in sorted(glob.glob(str(download.cagliari_dir() / "NODE*" / "*.csv"))):
        with open(path, encoding="utf-8-sig", newline="") as f:
            rows = [r for r in csv.DictReader(f) if r["error_code"] == "0"]
        rows.sort(key=lambda r: (int(r["real_time_clock"]), int(r["timestamp_since_poweron"])))
        onset = next((int(r["real_time_clock"]) for r in rows if r["label_tag"] != "0"), None)
        if onset is None:
            continue
        background = [r for r in rows if r["label_tag"] == "0"
                      and onset - 900 <= int(r["real_time_clock"]) < onset]
        if not background or int(background[0]["real_time_clock"]) > onset - 600:
            continue
        for sensor in sorted({r["sensor_id"] for r in rows}):
            baseline: dict[str, list[float]] = {}
            for r in background:
                if r["sensor_id"] == sensor:
                    baseline.setdefault(r["heater_profile_step_index"], []).append(
                        float(r["resistance_gassensor"]))
            reference = {k: statistics.median(v) for k, v in baseline.items()}
            minutes: dict[int, list[float]] = {}
            for r in rows:
                t, step = int(r["real_time_clock"]), r["heater_profile_step_index"]
                if r["sensor_id"] == sensor and onset <= t < onset + 3600 and step in reference:
                    minutes.setdefault((t - onset) // 60, []).append(
                        float(r["resistance_gassensor"]) / reference[step])
            alarm = next((m for m in sorted(minutes)
                          if statistics.median(minutes[m]) <= threshold), None)
            if alarm is not None:
                results.append({"file": path.split("NODE")[-1], "sensor": sensor,
                                "delay_s": alarm * 60.0})
    return results


# --- False alarms and population ---------------------------------------------------------

def uk_false_alarm_ratio() -> dict:
    """False alarms due to apparatus per primary fire in a building (England)."""
    rows = read_xlsx(download.uk_fire0102())["FIRE0102"]
    header = rows[5]
    column = {header[c].strip(): c for c in header}
    row = next(r for r in rows.values() if r.get(1, "").strip() == config.UK_FIRE_YEAR)
    dwellings = int(row[column["Dwellings"]])
    other = int(row[column["Other Buildings"]])
    apparatus = int(row[column["Due to apparatus"]])
    return {"year": config.UK_FIRE_YEAR, "dwellings": dwellings, "other_buildings": other,
            "apparatus": apparatus, "ratio": apparatus / (dwellings + other)}


def population() -> dict:
    with open(download.ine_population(), encoding="utf-8") as f:
        series = json.load(f)
    values = {}
    for s in series:
        name = s["Nombre"]
        point = next((d for d in s["Data"] if d["Fecha"].startswith(config.INE_DATE)), None)
        if point is None:
            continue
        if name.startswith("Total Nacional. Todas las edades. Total. Población"):
            values["spain"] = int(point["Valor"])
        elif name.startswith("Total. Todas las edades. Cantabria. Población"):
            values["cantabria"] = int(point["Valor"])
    return values


# --- Satellite hotspots -------------------------------------------------------------------

@dataclass(frozen=True)
class Hotspot:
    source: str
    satellite: str
    observed_at: datetime
    latitude: float
    longitude: float
    confidence: str
    type: str


def hotspots(first, last) -> list[Hotspot]:
    """SP hotspots of the three VIIRS satellites over the Iberian Peninsula."""
    result = []
    for source in config.FIRMS_SOURCES:
        for start, days in download.firms_chunks(first, last):
            path = download.firms_csv(source, start, days)
            with open(path, encoding="utf-8", newline="") as f:
                for row in csv.DictReader(f):
                    observed = datetime.strptime(row["acq_date"] + row["acq_time"].zfill(4),
                                                 "%Y-%m-%d%H%M").replace(tzinfo=timezone.utc)
                    result.append(Hotspot(source, row["satellite"], observed,
                                          float(row["latitude"]), float(row["longitude"]),
                                          row["confidence"].strip().lower(), row.get("type", "")))
    result.sort(key=lambda h: (h.observed_at, h.source, h.latitude, h.longitude))
    return result


def detector_settings() -> dict:
    """Accepted confidences and static heat sources, read from the
    application's own properties so that both filter the same way."""
    text = config.APPLICATION_PROPERTIES.read_text(encoding="utf-8")
    props = {}
    for line in text.splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            props[key.strip()] = value.strip()
    confidences = {c.strip().lower() for c in props["sensors.detector.accepted-confidences"].split(",")}
    sources = []
    i = 0
    prefix = "sensors.detector.static-heat-sources[{}]."
    while prefix.format(i) + "latitude" in props:
        p = prefix.format(i)
        sources.append((float(props[p + "latitude"]), float(props[p + "longitude"]),
                        float(props[p + "radius-meters"])))
        i += 1
    return {"confidences": confidences, "static_sources": sources}


# --- Buildings (Catastro) ---------------------------------------------------------------------

BUILDINGS_CACHE = config.CACHE_DIR / "catastro" / "buildings.csv"


def _local(tag: str) -> str:
    return tag.rsplit("}", 1)[-1]


def _parse_buildings(code: str, zip_path) -> list[tuple]:
    """(code, use, dwellings, area m2, lat, lon) of each functional building.

    The position is the centroid of the footprint, converted to WGS84: the
    original geometry is not kept anywhere outside the cache.
    """
    rows = []
    with zipfile.ZipFile(zip_path) as archive:
        name = next(n for n in archive.namelist() if n.endswith(".building.gml"))
        with archive.open(name) as stream:
            use = dwellings = area = condition = None
            rings = []
            for event, element in ET.iterparse(stream, events=("end",)):
                tag = _local(element.tag)
                if tag == "currentUse":
                    use = (element.text or "").strip()
                elif tag == "numberOfDwellings":
                    dwellings = int(element.text) if (element.text or "").strip().isdigit() else 0
                elif tag == "value" and area is None and (element.text or "").strip():
                    try:
                        area = float(element.text)
                    except ValueError:
                        pass
                elif tag == "conditionOfConstruction":
                    condition = (element.text or "").strip()
                elif tag == "posList" and rings is not None:
                    numbers = [float(v) for v in (element.text or "").split()]
                    rings.append(list(zip(numbers[0::2], numbers[1::2])))
                elif tag == "exterior":
                    pass
                elif tag == "Building":
                    if use and condition == "functional" and rings:
                        x, y = geo.polygon_centroid(rings[0])
                        lat, lon = geo.utm_to_wgs84(x, y)
                        rows.append((code, use, dwellings or 0, area or 0.0,
                                     round(lat, 6), round(lon, 6)))
                    use = dwellings = area = condition = None
                    rings = []
                    element.clear()
    return rows


def buildings() -> list[tuple]:
    if not BUILDINGS_CACHE.exists():
        print("  leyendo los edificios del Catastro (una vez)")
        rows = []
        for code, path in download.catastro_zips():
            rows.extend(_parse_buildings(code, path))
        tmp = BUILDINGS_CACHE.with_suffix(".part")
        with open(tmp, "w", encoding="utf-8", newline="") as f:
            writer = csv.writer(f, lineterminator="\n")
            writer.writerow(("code", "use", "dwellings", "area_m2", "lat", "lon"))
            writer.writerows(rows)
        tmp.replace(BUILDINGS_CACHE)
    with open(BUILDINGS_CACHE, encoding="utf-8", newline="") as f:
        reader = csv.reader(f)
        next(reader)
        return [(r[0], r[1], int(r[2]), float(r[3]), float(r[4]), float(r[5])) for r in reader]


# --- OpenStreetMap ---------------------------------------------------------------------------------

def _overpass_elements(path) -> list[dict]:
    with open(path, encoding="utf-8") as f:
        data = json.load(f)
    remark = data.get("remark", "")
    if "error" in remark.lower() or "timed out" in remark.lower():
        raise RuntimeError(f"Overpass devolvió un error en {path.name}: {remark}")
    return data["elements"]


def containers() -> list[tuple[float, float]]:
    points = []
    for e in _overpass_elements(download.osm_containers()):
        if e["type"] == "node":
            points.append((e["lat"], e["lon"]))
        elif "center" in e:
            points.append((e["center"]["lat"], e["center"]["lon"]))
    return sorted(set(points))


def road_segments(classes) -> list[tuple]:
    """Straight segments (lat0, lon0, lat1, lon1, length m) of the roads."""
    wanted = set(classes)
    segments = []
    for e in _overpass_elements(download.osm_roads()):
        if e.get("tags", {}).get("highway") not in wanted or "geometry" not in e:
            continue
        points = e["geometry"]
        for p, q in zip(points, points[1:]):
            length = geo.distance_m(p["lat"], p["lon"], q["lat"], q["lon"])
            if length > 0:
                segments.append((p["lat"], p["lon"], q["lat"], q["lon"], length))
    segments.sort()
    return segments


class WeightedPicker:
    """Draws items with probability proportional to their weight."""

    def __init__(self, items, weights):
        self.items = list(items)
        self.cumulative = []
        total = 0.0
        for w in weights:
            total += w
            self.cumulative.append(total)
        self.total = total

    def pick(self, rng):
        return self.items[bisect.bisect_right(self.cumulative, rng.random() * self.total)]
