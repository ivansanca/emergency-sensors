"""CSV files, their checks and the summaries written to DATOS.md."""

from __future__ import annotations

import csv
import hashlib
import io
import statistics
from collections import Counter
from datetime import datetime, timezone

from . import config

UTC = timezone.utc


def iso(t: datetime | None) -> str:
    return "" if t is None else t.astimezone(UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


def to_rows(alarms) -> list[dict]:
    return [{
        "alarm_id": a.alarm_id,
        "alarm_at": iso(a.alarm_at),
        "sensor_id": a.sensor_id,
        "sensor_kind": a.sensor_kind,
        "incident_type": a.incident_type,
        "subtype": a.subtype,
        "latitude": f"{a.latitude:.6f}",
        "longitude": f"{a.longitude:.6f}",
        "zone_code": a.zone_code,
        "ignition_at": iso(a.ignition_at),
        "false_alarm": "true" if a.false_alarm else "false",
    } for a in alarms]


def csv_text(rows) -> str:
    buffer = io.StringIO()
    writer = csv.DictWriter(buffer, fieldnames=config.CSV_COLUMNS, lineterminator="\n")
    writer.writeheader()
    writer.writerows(rows)
    return buffer.getvalue()


def _newline_of(path) -> str:
    """Line ending the file already uses: with core.autocrlf a Windows
    checkout has CRLF, and rewriting it with LF would show it as modified."""
    try:
        with open(path, "rb") as f:
            return "\r\n" if b"\r\n" in f.read(4096) else "\n"
    except FileNotFoundError:
        return "\n"


def write(path, rows) -> str:
    """Writes the CSV and returns the SHA-256 of its text with LF endings,
    which does not depend on the line endings of the checkout."""
    text = csv_text(rows)
    path.parent.mkdir(parents=True, exist_ok=True)
    newline = _newline_of(path)
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write(text.replace("\n", newline))
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def read(path) -> list[dict]:
    with open(path, encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def parse_time(text: str) -> datetime | None:
    return datetime.strptime(text, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=UTC) if text else None


def validate(path, rows_in_memory, municipalities, lo: datetime, hi: datetime) -> list[str]:
    """Returns the problems found; an empty list means the file is valid."""
    problems = []
    rows = read(path)
    if rows != rows_in_memory:
        problems.append("el CSV leído de nuevo no coincide con lo generado")
    if list(rows[0].keys()) != list(config.CSV_COLUMNS) if rows else False:
        problems.append("las columnas no son las esperadas")
    ids = Counter(r["alarm_id"] for r in rows)
    repeated = [i for i, n in ids.items() if n > 1]
    if repeated:
        problems.append(f"ids repetidos: {repeated[:5]}")
    valid_codes = set(municipalities.municipality_codes)
    previous = None
    for r in rows:
        lat, lon = float(r["latitude"]), float(r["longitude"])
        located = municipalities.municipality_of(lat, lon)
        if r["zone_code"] not in valid_codes or located != r["zone_code"]:
            problems.append(f"{r['alarm_id']}: fuera de Cantabria o zone_code {r['zone_code']} "
                            f"distinto del polígono ({located})")
        alarm_at = parse_time(r["alarm_at"])
        ignition = parse_time(r["ignition_at"])
        if not lo <= alarm_at < hi:
            problems.append(f"{r['alarm_id']}: alarm_at fuera del periodo")
        if r["false_alarm"] == "false" and (ignition is None or alarm_at < ignition):
            problems.append(f"{r['alarm_id']}: alarm_at anterior a ignition_at")
        if r["false_alarm"] == "true" and ignition is not None:
            problems.append(f"{r['alarm_id']}: una falsa alarma no tiene ignition_at")
        if previous and alarm_at < previous:
            problems.append(f"{r['alarm_id']}: no está ordenado por alarm_at")
        previous = alarm_at
    return problems


# --- Summaries --------------------------------------------------------------------------------

def _q(values, p):
    values = sorted(values)
    if not values:
        return float("nan")
    k = (len(values) - 1) * p
    lo, hi = int(k), min(int(k) + 1, len(values) - 1)
    return values[lo] + (values[hi] - values[lo]) * (k - lo)


def _min(x):
    return f"{x:.1f}".replace(".", ",")


def summary(title: str, alarms, municipalities, demo: bool) -> str:
    real = [a for a in alarms if not a.false_alarm]
    false = [a for a in alarms if a.false_alarm]
    lines = [f"### {title}", "",
             f"{len(alarms)} alarmas: {len(real)} de incendios reales y {len(false)} falsas.", ""]

    lines += ["**Filas por tipo y subtipo**", "",
              "| incident_type | subtype | reales | falsas | total |",
              "|---|---|--:|--:|--:|"]
    groups = Counter((a.incident_type, a.subtype, a.false_alarm) for a in alarms)
    for itype, subtype in sorted({(a.incident_type, a.subtype) for a in alarms}):
        r, f = groups[(itype, subtype, False)], groups[(itype, subtype, True)]
        lines.append(f"| {itype} | {subtype} | {r} | {f} | {r + f} |")
    lines.append("")

    lines += ["**Municipios con más alarmas (10 primeros)**", "",
              "| zone_code | municipio | alarmas |", "|---|---|--:|"]
    for code, n in sorted(Counter(a.zone_code for a in alarms).items(),
                          key=lambda x: (-x[1], x[0]))[:10]:
        lines.append(f"| {code} | {municipalities.names.get(code, '?')} | {n} |")
    lines.append("")

    by_hour = Counter(a.alarm_at.hour for a in alarms)
    lines += ["**Alarmas por hora del día (UTC)**", "",
              "| hora | " + " | ".join(f"{h:02d}" for h in range(12)) + " |",
              "|---|" + "--:|" * 12,
              "| alarmas | " + " | ".join(str(by_hour[h]) for h in range(12)) + " |",
              "| hora | " + " | ".join(f"{h:02d}" for h in range(12, 24)) + " |",
              "| alarmas | " + " | ".join(str(by_hour[h]) for h in range(12, 24)) + " |", ""]

    lines += ["**Retardo de detección por escenario (minutos, de ignition_at a alarm_at)**", "",
              "| escenario | alarmas | mín. | mediana | p90 | máx. |", "|---|--:|--:|--:|--:|--:|"]
    for scenario in ("con llama", "latente", "exterior"):
        delays = [(a.alarm_at - a.ignition_at).total_seconds() / 60 for a in real
                  if a.scenario == scenario]
        if delays:
            lines.append(f"| {scenario} | {len(delays)} | {_min(min(delays))} | "
                         f"{_min(statistics.median(delays))} | {_min(_q(delays, 0.9))} | "
                         f"{_min(max(delays))} |")
        else:
            lines.append(f"| {scenario} | 0 | - | - | - | - |")
    lines.append("")

    lines += ["**Falsas alarmas por tipo de sensor**", "",
              "| sensor_kind | alarmas | falsas | % falsas |", "|---|--:|--:|--:|"]
    for kind in ("FOREST_GAS", "SMOKE", "MULTI", "HEAT"):
        total = sum(1 for a in alarms if a.sensor_kind == kind)
        f = sum(1 for a in false if a.sensor_kind == kind)
        pct = f"{100 * f / total:.0f} %" if total else "-"
        lines.append(f"| {kind} | {total} | {f} | {pct} |")
    lines.append("")

    if demo:
        forest = sorted((a for a in real if a.incident_type == "FOREST_FIRE"),
                        key=lambda a: a.alarm_at)
        lines += ["**Incendios forestales con sensor: alarma frente al satélite**", "",
                  "| incendio | municipio | encendido (UTC) | alarma del sensor (UTC) | "
                  "primera observación del satélite (UTC) | adelanto (min) |",
                  "|---|---|---|---|---|--:|"]
        for a in forest:
            lead = (a.first_observed_at - a.alarm_at).total_seconds() / 60
            lines.append(f"| {a.fire_id} | {municipalities.names.get(a.zone_code, '?')} | "
                         f"{a.ignition_at:%d/%m %H:%M} | {a.alarm_at:%d/%m %H:%M} | "
                         f"{a.first_observed_at:%d/%m %H:%M} | {lead:.0f} |")
        lines.append("")

    osm = sum(1 for a in alarms if a.origin == "osm")
    lines += [f"Filas con la posición tomada de OpenStreetMap: {osm}.", ""]
    return "\n".join(lines)


def replace_section(path, begin: str, end: str, content: str) -> None:
    newline = _newline_of(path)
    text = path.read_text(encoding="utf-8")  # universal newlines: "\n" inside
    start = text.index(begin) + len(begin)
    stop = text.index(end)
    path.write_text(text[:start] + "\n" + content.rstrip() + "\n" + text[stop:],
                    encoding="utf-8", newline=newline)
