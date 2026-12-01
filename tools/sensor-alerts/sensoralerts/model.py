"""Turns the sources into alarms: forest fires from the satellite, urban
fires from rates and real places, and false alarms of both."""

from __future__ import annotations

import hashlib
import math
from dataclasses import dataclass
from datetime import date, datetime, timedelta, timezone

from . import config, geo, sources

UTC = timezone.utc


@dataclass
class Alarm:
    alarm_at: datetime
    sensor_kind: str
    incident_type: str
    subtype: str
    latitude: float
    longitude: float
    zone_code: str
    ignition_at: datetime | None
    false_alarm: bool
    # Not written to the CSV: used for the summaries and the checks.
    scenario: str | None = None
    origin: str = ""
    first_observed_at: datetime | None = None
    fire_id: str | None = None
    sensor_id: str = ""
    alarm_id: str = ""


def day_start(day: date) -> datetime:
    return datetime(day.year, day.month, day.day, tzinfo=UTC)


def seconds(td: timedelta) -> float:
    return td.total_seconds()


def poisson(rng, mean: float) -> int:
    """Knuth's method for small means; the normal approximation above 50,
    where it is accurate enough and Knuth's product would underflow."""
    if mean <= 0:
        return 0
    if mean > 50:
        return max(0, round(rng.gauss(mean, math.sqrt(mean))))
    limit, k, product = math.exp(-mean), 0, rng.random()
    while product > limit:
        k += 1
        product *= rng.random()
    return k


def madrid_offset_hours(instant: datetime) -> int:
    """UTC offset of Spain's peninsular time: CEST from the last Sunday of
    March to the last Sunday of October, both at 01:00 UTC. Written out
    because Windows lacks the time zone database that zoneinfo needs."""
    def last_sunday(year, month):
        d = date(year, month, 31)
        return d - timedelta(days=(d.weekday() + 1) % 7)
    y = instant.year
    start = day_start(last_sunday(y, 3)) + timedelta(hours=1)
    end = day_start(last_sunday(y, 10)) + timedelta(hours=1)
    return 2 if start <= instant < end else 1


# --- Detection delays ------------------------------------------------------------------

class Delays:
    """Detection delay by scenario, drawn from measured values."""

    def __init__(self, params: config.Params):
        nist = sources.nist_alarm_times()
        self.nist = nist
        self.flaming = sorted(nist["times"]["Flaming Polyurethane Foam"])
        self.smoldering = sorted(nist["times"]["Smoldering Polyurethane Foam"])
        self.cagliari = sources.cagliari_delays(params.gas_alarm_ratio)
        self.gas = sorted(c["delay_s"] for c in self.cagliari)
        if not self.flaming or not self.smoldering or not self.gas:
            raise RuntimeError("Faltan retardos medidos: revisa la caché de NIST y Cagliari")
        self.params = params

    def building(self, rng) -> tuple[str, float]:
        if rng.random() < self.params.smoldering_share:
            return "latente", rng.choice(self.smoldering)
        return "con llama", rng.choice(self.flaming)

    def flaming_fire(self, rng) -> tuple[str, float]:
        return "con llama", rng.choice(self.flaming)

    def exterior(self, rng, distance_m: float) -> tuple[str, float]:
        """Cagliari delay at about 100 m, spread over its one-minute bucket,
        plus the time the smoke needs to cover the rest of the distance."""
        base = rng.choice(self.gas) + rng.uniform(0, 60)
        wind = rng.uniform(self.params.wind_min_ms, self.params.wind_max_ms)
        transport = max(0.0, distance_m - 100.0) / wind
        return "exterior", base + transport


# --- Forest fires seen by the satellite ------------------------------------------------------

@dataclass
class Fire:
    fire_id: str
    hotspots: list
    first: sources.Hotspot
    previous_pass_end: datetime | None

    @property
    def first_observed_at(self) -> datetime:
        return self.first.observed_at

    @property
    def last_observed_at(self) -> datetime:
        return max(h.observed_at for h in self.hotspots)


def accepted_in_cantabria(hotspots, municipalities: geo.Municipalities, settings) -> list:
    """The hotspots the detector would accept: confidence, static heat
    sources and inside one of its areas."""
    x0 = min(a.bbox[0] for a in municipalities.areas)
    y0 = min(a.bbox[1] for a in municipalities.areas)
    x1 = max(a.bbox[2] for a in municipalities.areas)
    y1 = max(a.bbox[3] for a in municipalities.areas)
    accepted = []
    for h in hotspots:
        if not (x0 <= h.longitude <= x1 and y0 <= h.latitude <= y1):
            continue
        if h.confidence not in settings["confidences"]:
            continue
        if any(geo.distance_m(h.latitude, h.longitude, lat, lon) <= r
               for lat, lon, r in settings["static_sources"]):
            continue
        if municipalities.locate(h.latitude, h.longitude) is None:
            continue
        accepted.append(h)
    return accepted


def overpass_windows(hotspots) -> list[tuple[datetime, datetime]]:
    """Windows in which the three satellites crossed the peninsula, read
    from the times of all its hotspots."""
    times = sorted({h.observed_at for h in hotspots})
    windows = []
    gap = timedelta(hours=config.OVERPASS_WINDOW_GAP_H)
    for t in times:
        if windows and t - windows[-1][1] <= gap:
            windows[-1][1] = t
        else:
            windows.append([t, t])
    return [(a, b) for a, b in windows]


def group_like_the_core(hotspots, windows) -> list[Fire]:
    """Groups hotspots with the rule of IncidentGraphService: two hotspots
    belong to the same fire if they are within 2 km and 24 h of each other.

    The core joins each hotspot to an open incident and never merges two
    incidents, so its result depends on the order in which the hotspots
    arrive: a fire can be split if the hotspots that link its two ends come
    last. That order (Kafka partitions) cannot be reproduced, so the fires
    are the connected groups of hotspots, which is what the core gets when
    the order does not split a fire.
    """
    radius = config.CLUSTER_RADIUS_M
    window = timedelta(hours=config.CLUSTER_WINDOW_H)
    ordered = sorted(hotspots, key=lambda x: (x.observed_at, x.source, x.latitude, x.longitude))
    parent = list(range(len(ordered)))

    def root(i):
        while parent[i] != i:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i

    for i, h in enumerate(ordered):
        for j in range(i - 1, -1, -1):
            d = ordered[j]
            if h.observed_at - d.observed_at > window:
                break
            if geo.distance_m(h.latitude, h.longitude, d.latitude, d.longitude) <= radius:
                parent[root(i)] = root(j)

    groups: dict[int, list] = {}
    for i, h in enumerate(ordered):
        groups.setdefault(root(i), []).append(h)
    fires = [Fire(f"F{n:04d}", members, members[0], None)
             for n, members in enumerate(sorted(groups.values(), key=lambda m: (
                 m[0].observed_at, m[0].latitude, m[0].longitude)), start=1)]
    starts = [w[0] for w in windows]
    for fire in fires:
        # The window that contains the first observation, and the one before.
        index = max(i for i, s in enumerate(starts) if s <= fire.first_observed_at)
        fire.previous_pass_end = windows[index - 1][1] if index > 0 else None
    return fires


class ForestModel:
    def __init__(self, params, municipalities, delays, fires):
        self.params = params
        self.municipalities = municipalities
        self.delays = delays
        self.fires = [f for f in fires if f.previous_pass_end is not None]

    def eligible(self, lo: datetime, hi: datetime) -> list[Fire]:
        """Fires whose possible ignition time (after the previous overpass,
        before the first observation) overlaps the period by at least an
        hour, longer than any exterior delay."""
        result = []
        for fire in self.fires:
            overlap = min(fire.first_observed_at, hi) - max(fire.previous_pass_end, lo)
            if overlap >= timedelta(hours=1):
                result.append(fire)
        return result

    def _node_near(self, rng, lat, lon):
        p = self.params
        for _ in range(200):
            distance = rng.uniform(p.sensor_min_distance_m, p.sensor_max_distance_m)
            node = geo.destination(lat, lon, rng.uniform(0, 360), distance)
            zone = self.municipalities.municipality_of(*node)
            if zone:
                return node, zone, distance
        return None

    def alarm_for(self, rng, fire: Fire, lo, hi, origin_lat=None, origin_lon=None):
        lat = fire.first.latitude if origin_lat is None else origin_lat
        lon = fire.first.longitude if origin_lon is None else origin_lon
        found = self._node_near(rng, lat, lon)
        if found is None:
            return None
        (node_lat, node_lon), zone, distance = found
        scenario, delay = self.delays.exterior(rng, distance)
        # The sensor smells the fire before the satellite sees it: a fire is
        # only visible from orbit once it has grown, which takes longer than
        # the exterior delay (minutes). See DATOS.md.
        start = max(fire.previous_pass_end, lo)
        end = min(fire.first_observed_at, hi) - timedelta(seconds=delay)
        if end <= start:
            return None
        ignition = start + timedelta(seconds=round(rng.uniform(0, seconds(end - start))))
        alarm_at = ignition + timedelta(seconds=round(delay))
        return Alarm(alarm_at, "FOREST_GAS", "FOREST_FIRE", "vegetation", node_lat, node_lon,
                     zone, ignition, False, scenario, "firms", fire.first_observed_at,
                     fire.fire_id)

    def real_alarms(self, rng, lo, hi, scale: int = 1) -> list[Alarm]:
        eligible = self.eligible(lo, hi)
        count = round(self.params.forest_coverage * len(eligible))
        covered = sorted(rng.sample(eligible, count), key=lambda f: f.fire_id)
        alarms = [a for a in (self.alarm_for(rng, f, lo, hi) for f in covered) if a]
        # Larger volumes: more fires like the real ones of the period, moved
        # a few kilometres so that each one is a separate incident.
        p = self.params
        for i in range((scale - 1) * len(covered)):
            fire = rng.choice(eligible)
            for _ in range(200):
                origin = geo.destination(fire.first.latitude, fire.first.longitude,
                                         rng.uniform(0, 360),
                                         rng.uniform(p.synthetic_fire_min_km, p.synthetic_fire_max_km) * 1000)
                if self.municipalities.municipality_of(*origin):
                    break
            else:
                continue
            alarm = self.alarm_for(rng, fire, lo, hi, *origin)
            if alarm:
                alarm.fire_id = f"{fire.fire_id}-S{i + 1}"
                alarm.origin = "firms-sintetico"
                alarms.append(alarm)
        return alarms

    def false_alarms(self, rng, lo, hi, real_count: int) -> list[Alarm]:
        """Nodes are placed where fires really happen, so a false alarm comes
        from a node near a real fire of the period, but not one burning that
        day: otherwise it would just join that fire."""
        share = self.params.false_share_forest_gas
        count = poisson(rng, real_count * share / (1 - share))
        day = timedelta(hours=config.CLUSTER_WINDOW_H)
        alarms = []
        for _ in range(count):
            at = lo + timedelta(seconds=round(rng.uniform(0, seconds(hi - lo))))
            # Hotspots the core could group the false alarm with.
            active = [h for f in self.fires for h in f.hotspots if abs(h.observed_at - at) <= day]
            for _ in range(200):
                fire = rng.choice(self.fires)
                found = self._node_near(rng, fire.first.latitude, fire.first.longitude)
                if found is None:
                    continue
                (lat, lon), zone, _ = found
                if all(geo.distance_m(lat, lon, h.latitude, h.longitude) > config.CLUSTER_RADIUS_M
                       for h in active):
                    alarms.append(Alarm(at, "FOREST_GAS", "FOREST_FIRE", "vegetation", lat, lon,
                                        zone, None, True, None, "firms"))
                    break
        return alarms


# --- Urban fires --------------------------------------------------------------------------------

class UrbanModel:
    def __init__(self, params, municipalities, delays):
        self.params = params
        self.municipalities = municipalities
        self.delays = delays

        population = sources.population()
        self.population = population
        ratio = population["cantabria"] / population["spain"]
        dwelling = config.SPAIN_DWELLING_FIRES_2024 * ratio
        non_dwelling = (config.SPAIN_BUILDING_FIRES_2024 - config.SPAIN_DWELLING_FIRES_2024) * ratio

        vitoria: dict[str, int] = {}
        for group, counts in config.VITORIA_FIRES.values():
            vitoria[group] = vitoria.get(group, 0) + sum(counts)
        self.vitoria = vitoria
        v_buildings = vitoria["dwelling"] + vitoria["industrial"] + vitoria["other_building"]
        v_non_dwelling = vitoria["industrial"] + vitoria["other_building"]
        buildings = dwelling + non_dwelling
        # Buildings from the national figures; the split of the non-dwelling
        # ones and the outdoor fires in proportion to the Vitoria series.
        self.annual = {
            "dwelling": dwelling,
            "industrial": non_dwelling * vitoria["industrial"] / v_non_dwelling,
            "other_building": non_dwelling * vitoria["other_building"] / v_non_dwelling,
            "container": buildings * vitoria["container"] / v_buildings,
            "vehicle": buildings * vitoria["vehicle"] / v_buildings,
            "street": buildings * vitoria["street"] / v_buildings,
        }
        hours = config.VITORIA_FIRES_BY_HOUR
        self.hour_share = [h / sum(hours) for h in hours]

        uk = sources.uk_false_alarm_ratio()
        self.uk = uk
        heat = params.false_share_heat
        self.false_ratio = {"SMOKE": uk["ratio"], "MULTI": uk["ratio"], "HEAT": heat / (1 - heat)}

        self._pickers = self._build_pickers()

    def _build_pickers(self):
        buildings = sources.buildings()
        self.building_count = len(buildings)
        pickers = {}
        for group, uses in config.CATASTRO_USES.items():
            chosen = [b for b in buildings if b[1] in uses]
            # Dwelling fires in proportion to the dwellings of each building;
            # the others to its floor area.
            weights = [b[2] if group == "dwelling" else b[3] for b in chosen]
            pairs = [(b, w) for b, w in zip(chosen, weights) if w > 0]
            pickers[group] = sources.WeightedPicker([(b[4], b[5]) for b, _ in pairs],
                                                    [w for _, w in pairs])
        self.containers = sources.containers()
        pickers["container"] = sources.WeightedPicker(self.containers, [1] * len(self.containers))
        for group, classes in (("vehicle", config.OSM_VEHICLE_ROADS),
                               ("street", config.OSM_STREET_ROADS)):
            segments = sources.road_segments(classes)
            pickers[group] = sources.WeightedPicker(segments, [s[4] for s in segments])
            setattr(self, f"{group}_segments", len(segments))
        return pickers

    def _place(self, rng, group):
        for _ in range(200):
            item = self._pickers[group].pick(rng)
            if len(item) == 5:  # road segment
                t = rng.random()
                lat, lon = item[0] + t * (item[2] - item[0]), item[1] + t * (item[3] - item[1])
            else:
                lat, lon = item
            zone = self.municipalities.municipality_of(lat, lon)
            if zone:
                return lat, lon, zone
        return None

    def _origin(self, group):
        return "catastro" if group in config.CATASTRO_USES else "osm"

    def alarms(self, rng, lo: datetime, hi: datetime, scale: int = 1) -> list[Alarm]:
        result = []
        hour = lo
        while hour < hi:
            local = hour + timedelta(hours=madrid_offset_hours(hour))
            share = self.hour_share[local.hour]
            for group, annual in self.annual.items():
                subtype, kind, scenario_kind = config.URBAN_GROUPS[group]
                expected = annual / 365.0 * share * scale
                for _ in range(poisson(rng, expected)):
                    ignition = hour + timedelta(seconds=round(rng.uniform(0, 3600)))
                    scenario, delay = (self.delays.building(rng) if scenario_kind == "building"
                                       else self.delays.flaming_fire(rng))
                    place = self._place(rng, group)
                    alarm_at = ignition + timedelta(seconds=round(delay))
                    if place is None or alarm_at >= hi:
                        continue
                    lat, lon, zone = place
                    result.append(Alarm(alarm_at, kind, "STRUCTURE_FIRE", subtype, lat, lon, zone,
                                        ignition, False, scenario, self._origin(group)))
            # False alarms: per sensor kind, from the real rate of the groups
            # that kind watches, and placed like one of their real alarms.
            for kind, ratio in self.false_ratio.items():
                groups = [g for g in self.annual if config.URBAN_GROUPS[g][1] == kind]
                rates = [self.annual[g] / 365.0 * share * scale for g in groups]
                for _ in range(poisson(rng, sum(rates) * ratio)):
                    pick = rng.random() * sum(rates)
                    group = groups[-1]
                    for g, r in zip(groups, rates):
                        if pick < r:
                            group = g
                            break
                        pick -= r
                    place = self._place(rng, group)
                    if place is None:
                        continue
                    lat, lon, zone = place
                    at = hour + timedelta(seconds=round(rng.uniform(0, 3600)))
                    if at >= hi:
                        continue
                    result.append(Alarm(at, kind, "STRUCTURE_FIRE", config.URBAN_GROUPS[group][0],
                                        lat, lon, zone, None, True, None, self._origin(group)))
            hour += timedelta(hours=1)
        return result


# --- Identifiers ---------------------------------------------------------------------------------

def finish(alarms: list[Alarm], prefix: str) -> list[Alarm]:
    """Sorts by alarm time and gives ids. A sensor keeps its id: the same
    building or forest node always reports with the same sensor_id."""
    for a in alarms:
        digest = hashlib.sha1(f"{a.sensor_kind}|{a.latitude:.5f}|{a.longitude:.5f}".encode()).hexdigest()
        a.sensor_id = f"{config.SENSOR_PREFIX[a.sensor_kind]}-{a.zone_code}-{digest[:6]}"
    alarms.sort(key=lambda a: (a.alarm_at, a.sensor_id, a.latitude, a.longitude))
    for i, a in enumerate(alarms, start=1):
        a.alarm_id = f"{prefix}-{i:06d}"
    return alarms
