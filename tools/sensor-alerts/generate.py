"""Generates the sensor alarm CSV files (see DATOS.md).

    python tools/sensor-alerts/generate.py              # demo + 30 days, updates DATOS.md
    python tools/sensor-alerts/generate.py --scale 10   # only out/load-30d-x10.csv

The first run downloads the sources into tools/sensor-alerts/cache (it needs
FIRMS_MAP_KEY for the satellite data); later runs work offline.
"""

from __future__ import annotations

import argparse
import random
import statistics
import sys
from datetime import timedelta

from sensoralerts import config, geo, model, output, sources


def build(params, data):
    """All alarms of both files. Each part has its own random stream, so
    changing one part does not move the others."""
    seed = params.seed
    demo_lo = model.day_start(params.demo_date)
    demo_hi = demo_lo + timedelta(days=1)
    load_lo = model.day_start(params.load_start)
    load_hi = load_lo + timedelta(days=params.load_days)
    forest, urban = data["forest"], data["urban"]

    def rng(name):
        return random.Random(f"{seed}-{name}")

    result = {}
    if params.scale == 1:
        real = forest.real_alarms(rng("demo-forest"), demo_lo, demo_hi)
        demo = (real + forest.false_alarms(rng("demo-forest-false"), demo_lo, demo_hi, len(real))
                + urban.alarms(rng("demo-urban"), demo_lo, demo_hi))
        result["demo"] = (model.finish(demo, f"DEMO{params.demo_date:%Y%m%d}"), demo_lo, demo_hi)

    real = forest.real_alarms(rng("load-forest"), load_lo, load_hi, params.scale)
    load = (real + forest.false_alarms(rng("load-forest-false"), load_lo, load_hi, len(real))
            + urban.alarms(rng("load-urban"), load_lo, load_hi, params.scale))
    prefix = "LOAD30D" if params.scale == 1 else f"LOAD30DX{params.scale}"
    result["load"] = (model.finish(load, prefix), load_lo, load_hi)
    return result


def load_data(params):
    municipalities = geo.Municipalities(config.MUNICIPALITIES_GEOJSON)
    delays = model.Delays(params)
    settings = sources.detector_settings()

    first = min(params.load_start, params.demo_date) - timedelta(days=config.FIRMS_DAYS_BEFORE)
    last = max(params.load_start + timedelta(days=params.load_days - 1),
               params.demo_date + timedelta(days=1))
    hotspots = sources.hotspots(first, last)
    windows = model.overpass_windows(hotspots)
    accepted = model.accepted_in_cantabria(hotspots, municipalities, settings)
    fires = model.group_like_the_core(accepted, windows)

    # Check against the FIRMS replay of the application (21-22/03/2026):
    # only the hotspots of those two days, grouped like the core.
    replay_days = {params.demo_date, params.demo_date + timedelta(days=1)}
    replay = [h for h in accepted if h.observed_at.date() in replay_days]
    replay_fires = model.group_like_the_core(replay, windows)

    return {
        "municipalities": municipalities, "delays": delays, "hotspots": hotspots,
        "windows": windows, "accepted": accepted, "fires": fires,
        "replay": (len(replay), len(replay_fires)),
        "forest": model.ForestModel(params, municipalities, delays, fires),
        "urban": model.UrbanModel(params, municipalities, delays),
    }


def computed_figures(params, data) -> str:
    """The figures the generator derived from the sources, for DATOS.md."""
    d, u = data["delays"], data["urban"]
    nist = d.nist
    lines = ["| cifra | valor |", "|---|---|"]

    def add(name, value):
        lines.append(f"| {name} | {value} |")

    def stats(values):
        return (f"n = {len(values)}, mín. {min(values):.0f} s, mediana {statistics.median(values):.0f} s, "
                f"máx. {max(values):.0f} s")

    add("NIST TN 1947, fuego con llama (FFoam)", stats(d.flaming)
        + f"; sin alarma en {nist['missing'].get('Flaming Polyurethane Foam', 0)} ensayos")
    add("NIST TN 1947, fuego latente (SFoam)", stats(d.smoldering)
        + f"; sin alarma en {nist['missing'].get('Smoldering Polyurethane Foam', 0)} ensayos")
    for scenario, times in sorted(nist["times"].items()):
        if "Foam" not in scenario:
            missing = nist["missing"].get(scenario, 0)
            add(f"NIST TN 1947, cocina «{scenario}» (molestia)",
                f"saltó la alarma en {len(times)} de {len(times) + missing} ensayos")
    gas = d.gas
    add("Cagliari, sensor de gas a unos 100 m", f"{len(gas)} sensores-grabación con alarma; "
        f"retardo de {min(gas) / 60:.0f} a {max(gas) / 60:.0f} min (mediana {statistics.median(gas) / 60:.0f} min)")
    p = u.population
    add("INE, población a 1/7/2024", f"España {p['spain']:,}; Cantabria {p['cantabria']:,}".replace(",", "."))
    add("Incendios al año en Cantabria por población (todos)",
        f"{config.SPAIN_FIRES_2024 * p['cantabria'] / p['spain']:.0f}")
    for group, value in u.annual.items():
        add(f"Incendios urbanos al año en Cantabria: {group}", f"{value:.1f}")
    add("Incendios urbanos al año en Cantabria: total", f"{sum(u.annual.values()):.1f} "
        f"({sum(u.annual.values()) / 365:.2f} al día)")
    uk = u.uk
    add(f"Inglaterra ({uk['year']}): falsas alarmas por aparatos / incendios en edificios",
        f"{uk['apparatus']:,} / {uk['dwellings'] + uk['other_buildings']:,} = "
        f"{uk['ratio']:.2f} falsas por incendio real".replace(",", "."))
    add("Edificios del Catastro leídos (en uso)", f"{u.building_count:,}".replace(",", "."))
    add("Contenedores de OpenStreetMap", f"{len(u.containers):,}".replace(",", "."))
    add("Tramos de carretera de OpenStreetMap (vehículos / vía pública)",
        f"{u.vehicle_segments:,} / {u.street_segments:,}".replace(",", "."))
    add("Focos SP de FIRMS descargados (península)", f"{len(data['hotspots']):,}".replace(",", "."))
    add("Ventanas de paso de los satélites", str(len(data["windows"])))
    add("Focos aceptados en Cantabria (filtros del detector)", str(len(data["accepted"])))
    add("Incendios en Cantabria agrupados como el núcleo", str(len(data["fires"])))
    focos, incendios = data["replay"]
    add(f"Comprobación: réplica del {params.demo_date:%d}-{params.demo_date + timedelta(days=1):%d/%m/%Y}",
        f"{focos} focos aceptados, {incendios} incendios")
    return "\n".join(lines)


def forest_checks(alarms, fires) -> list[str]:
    """A real forest alarm must be close enough to its fire for the core to
    join them (2 km and 24 h); a false one must not be close to any fire."""
    problems = []
    by_id = {f.fire_id: f for f in fires}
    radius = config.CLUSTER_RADIUS_M
    window = timedelta(hours=config.CLUSTER_WINDOW_H)
    for a in alarms:
        if a.sensor_kind != "FOREST_GAS":
            continue
        if not a.false_alarm and a.fire_id in by_id:
            fire = by_id[a.fire_id]
            if not any(geo.distance_m(a.latitude, a.longitude, h.latitude, h.longitude) <= radius
                       and abs(h.observed_at - a.alarm_at) <= window for h in fire.hotspots):
                problems.append(f"{a.alarm_id}: el núcleo no la uniría a su incendio {a.fire_id}")
        elif a.false_alarm:
            near = [f.fire_id for f in fires for h in f.hotspots
                    if abs(h.observed_at - a.alarm_at) <= window
                    and geo.distance_m(a.latitude, a.longitude, h.latitude, h.longitude) <= radius]
            if near:
                problems.append(f"{a.alarm_id}: falsa alarma a menos de 2 km del incendio {near[0]}")
    return problems


def parameters_table(params) -> str:
    lines = ["| parámetro | valor por defecto | qué es | origen |", "|---|---|---|---|"]
    for name, value, description, origin in params.describe():
        shown = "**suposición**" if origin == "suposición" else origin
        lines.append(f"| `{name}` | {value} | {description} | {shown} |")
    return "\n".join(lines)


def north_table(urban) -> str:
    """The share of outdoor fires (containers, vehicles, street) against
    building fires, in Vitoria and in the other northern services."""
    v = urban.vitoria
    outdoor = v["container"] + v["vehicle"] + v["street"]
    buildings = v["dwelling"] + v["industrial"] + v["other_building"]
    rows = [
        ("Vitoria-Gasteiz 2022-2024 (modelo)", f"{outdoor} / {buildings}", outdoor / buildings,
         f"{v['container']} / {v['dwelling']}", v["container"] / v["dwelling"]),
        ("Bilbao 2024", "(377 + 7) / (324 + 12)", 384 / 336, "-", None),
        ("Bizkaia 2025", "508 / (398 + 68)", 508 / 466, "-", None),
        ("Logroño 2024", "-", None, "95 / 100", 0.95),
    ]
    lines = ["| servicio | exteriores / edificios | cociente | contenedores / viviendas | cociente |",
             "|---|---|--:|---|--:|"]
    for name, a, ra, b, rb in rows:
        fa = f"{ra:.2f}".replace(".", ",") if ra is not None else "-"
        fb = f"{rb:.2f}".replace(".", ",") if rb is not None else "-"
        lines.append(f"| {name} | {a} | {fa} | {b} | {fb} |")
    lines += ["", "Cifras de prensa: " + "; ".join(f"{k}: {v}" for k, v in config.NORTH_CHECKS.items()) + "."]
    return "\n".join(lines)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--scale", type=int, default=1, help="multiplica los ritmos del CSV de 30 días")
    parser.add_argument("--seed", type=int, default=config.Params.seed)
    args = parser.parse_args(argv)
    params = config.Params(seed=args.seed, scale=args.scale)

    print("Leyendo fuentes…")
    data = load_data(params)
    print("Generando alarmas…")
    result = build(params, data)
    # Same seed, second run: the files must come out identical.
    again = build(params, data)

    municipalities = data["municipalities"]
    names = {"demo": f"demo-{params.demo_date.isoformat()}.csv",
             "load": "load-30d.csv" if params.scale == 1 else f"load-30d-x{params.scale}.csv"}
    failed = False
    summaries = []
    for key, (alarms, lo, hi) in result.items():
        rows = output.to_rows(alarms)
        path = config.OUT_DIR / names[key]
        digest = output.write(path, rows)
        problems = output.validate(path, rows, municipalities, lo, hi)
        problems += forest_checks(alarms, data["fires"])
        if output.csv_text(output.to_rows(again[key][0])) != output.csv_text(rows):
            problems.append("con la misma semilla la segunda generación es distinta")
        status = "correcto" if not problems else f"{len(problems)} problemas"
        print(f"{path.name}: {len(rows)} filas, sha256 {digest[:16]}…, validación: {status}")
        for problem in problems[:20]:
            print("   -", problem)
        failed |= bool(problems)
        title = (f"`out/{names[key]}` ({len(rows)} filas)")
        summaries.append(output.summary(title, alarms, municipalities, key == "demo"))

    if params.scale == 1 and params.seed == config.Params.seed:
        output.replace_section(config.DATOS_MD, "<!-- PARAMETROS:INICIO -->",
                               "<!-- PARAMETROS:FIN -->", parameters_table(params))
        output.replace_section(config.DATOS_MD, "<!-- NORTE:INICIO -->", "<!-- NORTE:FIN -->",
                               north_table(data["urban"]))
        output.replace_section(config.DATOS_MD, "<!-- CIFRAS:INICIO -->", "<!-- CIFRAS:FIN -->",
                               computed_figures(params, data))
        output.replace_section(config.DATOS_MD, "<!-- RESUMEN:INICIO -->", "<!-- RESUMEN:FIN -->",
                               "\n".join(summaries))
        print("DATOS.md actualizado")
    else:
        print("\n".join(summaries))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
