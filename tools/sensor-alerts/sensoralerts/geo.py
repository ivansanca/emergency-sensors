"""Geometry helpers: distances, the municipal polygons and UTM coordinates."""

from __future__ import annotations

import json
import math
import pathlib
from dataclasses import dataclass

# Mean Earth radius (IUGG), the same the detector uses.
EARTH_RADIUS_M = 6_371_008.8


def distance_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    """Haversine distance. At a few kilometres it differs from the core's
    WGS-84 distance by well under 1 %, far below the grouping radius."""
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp, dl = p2 - p1, math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * EARTH_RADIUS_M * math.asin(math.sqrt(a))


def destination(lat: float, lon: float, bearing_deg: float, distance: float) -> tuple[float, float]:
    """Point at the given distance (m) and bearing from a start point."""
    d = distance / EARTH_RADIUS_M
    b = math.radians(bearing_deg)
    p1, l1 = math.radians(lat), math.radians(lon)
    p2 = math.asin(math.sin(p1) * math.cos(d) + math.cos(p1) * math.sin(d) * math.cos(b))
    l2 = l1 + math.atan2(math.sin(b) * math.sin(d) * math.cos(p1),
                         math.cos(d) - math.sin(p1) * math.sin(p2))
    return math.degrees(p2), math.degrees(l2)


@dataclass(frozen=True)
class Area:
    code: str
    name: str
    municipality: bool
    bbox: tuple[float, float, float, float]  # min lon, min lat, max lon, max lat
    polygons: tuple  # of (exterior ring, holes...) as lists of (lon, lat)


def _ring_contains(ring, x: float, y: float) -> bool:
    inside = False
    j = len(ring) - 1
    for i in range(len(ring)):
        xi, yi = ring[i]
        xj, yj = ring[j]
        if (yi > y) != (yj > y) and x < (xj - xi) * (y - yi) / (yj - yi) + xi:
            inside = not inside
        j = i
    return inside


class Municipalities:
    """The IGN boundaries the detector loads (102 municipalities plus the
    shared Comunidad de Campoo y Cabuérniga)."""

    def __init__(self, path: pathlib.Path):
        with open(path, encoding="utf-8") as f:
            collection = json.load(f)
        self.attribution = collection.get("attribution", "")
        areas = []
        for feature in collection["features"]:
            props = feature["properties"]
            polygons = tuple(tuple([tuple(p) for p in ring] for ring in polygon)
                             for polygon in feature["geometry"]["coordinates"])
            xs = [p[0] for poly in polygons for p in poly[0]]
            ys = [p[1] for poly in polygons for p in poly[0]]
            areas.append(Area(props["ineCode"], props["name"], bool(props.get("municipality")),
                              (min(xs), min(ys), max(xs), max(ys)), polygons))
        self.areas = areas
        self.names = {a.code: a.name for a in areas}
        self.municipality_codes = sorted(a.code for a in areas if a.municipality)

    def locate(self, lat: float, lon: float) -> Area | None:
        """Area that contains the point, like MunicipalityLocator.locate."""
        for area in self.areas:
            x0, y0, x1, y1 = area.bbox
            if not (x0 <= lon <= x1 and y0 <= lat <= y1):
                continue
            for polygon in area.polygons:
                if _ring_contains(polygon[0], lon, lat) and not any(
                        _ring_contains(hole, lon, lat) for hole in polygon[1:]):
                    return area
        return None

    def municipality_of(self, lat: float, lon: float) -> str | None:
        """INE code when the point is in one of the 102 municipalities."""
        area = self.locate(lat, lon)
        return area.code if area is not None and area.municipality else None


def utm_to_wgs84(easting: float, northing: float, zone: int = 30) -> tuple[float, float]:
    """ETRS89 / UTM (EPSG:25830 for zone 30) to latitude and longitude.

    Krüger series on GRS80, accurate to well below a millimetre in the zone;
    ETRS89 and WGS84 differ by less than a metre, which is irrelevant here.
    """
    a = 6_378_137.0
    f = 1 / 298.257222101
    k0 = 0.9996
    e0 = 500_000.0
    n = f / (2 - f)
    big_a = a / (1 + n) * (1 + n ** 2 / 4 + n ** 4 / 64)
    beta = (n / 2 - 2 * n ** 2 / 3 + 37 * n ** 3 / 96,
            n ** 2 / 48 + n ** 3 / 15,
            17 * n ** 3 / 480)
    delta = (2 * n - 2 * n ** 2 / 3 - 2 * n ** 3,
             7 * n ** 2 / 3 - 8 * n ** 3 / 5,
             56 * n ** 3 / 15)
    xi = northing / (k0 * big_a)
    eta = (easting - e0) / (k0 * big_a)
    xi_p = xi - sum(b * math.sin(2 * j * xi) * math.cosh(2 * j * eta)
                    for j, b in enumerate(beta, start=1))
    eta_p = eta - sum(b * math.cos(2 * j * xi) * math.sinh(2 * j * eta)
                      for j, b in enumerate(beta, start=1))
    chi = math.asin(math.sin(xi_p) / math.cosh(eta_p))
    lat = chi + sum(d * math.sin(2 * j * chi) for j, d in enumerate(delta, start=1))
    lon0 = math.radians(zone * 6 - 183)
    lon = lon0 + math.atan(math.sinh(eta_p) / math.cos(xi_p))
    return math.degrees(lat), math.degrees(lon)


def polygon_centroid(points: list[tuple[float, float]]) -> tuple[float, float]:
    """Area centroid of a closed ring in projected coordinates."""
    area2 = cx = cy = 0.0
    for (x0, y0), (x1, y1) in zip(points, points[1:]):
        cross = x0 * y1 - x1 * y0
        area2 += cross
        cx += (x0 + x1) * cross
        cy += (y0 + y1) * cross
    if abs(area2) < 1e-9:
        xs, ys = zip(*points)
        return sum(xs) / len(xs), sum(ys) / len(ys)
    return cx / (3 * area2), cy / (3 * area2)
