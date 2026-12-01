"""Sends the alarms of a CSV of out/ to the alarm entry point, each one at its time.

    python tools/sensor-alerts/replay.py out/demo-2026-03-21.csv --speed 0
    python tools/sensor-alerts/replay.py out/load-30d.csv --speed 60 --shift-to-now

It plays the part of the platform of a sensor network: the application does not
know the alarms are replayed. Only the fields of an alarm are sent; false_alarm,
ignition_at, subtype and zone_code are for evaluating the results and stay here.
"""

from __future__ import annotations

import argparse
import csv
import http.client
import json
import pathlib
import sys
import time
import urllib.parse
from datetime import datetime, timedelta, timezone

TOOL_DIR = pathlib.Path(__file__).resolve().parent
DEFAULT_URL = "http://localhost:8082/api/sensor-alerts"
# Waits between attempts after a 503 or a refused connection, in seconds.
BACKOFF = (1, 2, 4, 8, 10)


def parse_time(text: str) -> datetime:
    return datetime.strptime(text, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)


def iso(t: datetime) -> str:
    return t.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def read_alarms(path: pathlib.Path) -> list[dict]:
    with open(path, encoding="utf-8", newline="") as f:
        rows = list(csv.DictReader(f))
    for row in rows:
        row["_at"] = parse_time(row["alarm_at"])
    # The CSV is already ordered; sorting again keeps the replay right if a
    # file was edited by hand.
    rows.sort(key=lambda r: r["_at"])
    return rows


def payload(row: dict, shift: timedelta) -> dict:
    """The alarm as a sensor network would send it: no evaluation fields."""
    return {
        "alertId": row["alarm_id"],
        "sensorId": row["sensor_id"],
        "sensorKind": row["sensor_kind"],
        "incidentType": row["incident_type"],
        "latitude": float(row["latitude"]),
        "longitude": float(row["longitude"]),
        "alertAt": iso(row["_at"] + shift),
    }


class Client:
    """One keep-alive connection, reopened when the server closes it."""

    def __init__(self, url: str, timeout: float):
        parts = urllib.parse.urlsplit(url)
        self.https = parts.scheme == "https"
        self.host, self.port = parts.hostname, parts.port
        self.path = parts.path or "/"
        self.timeout = timeout
        self.connection = None

    def post(self, body: bytes) -> tuple[int, str]:
        if self.connection is None:
            kind = http.client.HTTPSConnection if self.https else http.client.HTTPConnection
            self.connection = kind(self.host, self.port, timeout=self.timeout)
        try:
            self.connection.request("POST", self.path, body=body,
                                    headers={"Content-Type": "application/json"})
            response = self.connection.getresponse()
            return response.status, response.read().decode("utf-8", errors="replace")
        except (OSError, http.client.HTTPException):
            self.close()
            raise

    def close(self):
        if self.connection is not None:
            self.connection.close()
            self.connection = None


def send(client: Client, alarms: list[dict], max_retries: int, stats: dict) -> bool:
    """False when the entry point did not answer after every retry."""
    body = json.dumps(alarms).encode("utf-8")
    for attempt in range(max_retries + 1):
        try:
            status, text = client.post(body)
        except (OSError, http.client.HTTPException) as error:
            status, text = None, type(error).__name__
        if status == 202:
            stats["accepted"] += len(json.loads(text).get("accepted", []))
            return True
        if status is not None and status != 503:
            stats["rejected"] += len(alarms)
            if stats["rejected_shown"] < 5:
                stats["rejected_shown"] += 1
                detail = text
                try:
                    detail = json.loads(text).get("detail", text)
                except ValueError:
                    pass
                print(f"  rechazada ({status}) {alarms[0]['alertId']}: {detail}")
            return True
        # 503 or no connection: the alarms are fine, the service is not ready.
        if attempt < max_retries:
            stats["retries"] += 1
            time.sleep(BACKOFF[min(attempt, len(BACKOFF) - 1)])
    stats["failed"] += len(alarms)
    print(f"  sin respuesta válida tras {max_retries} reintentos: {alarms[0]['alertId']} ({text})")
    return False


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description="Reproduce un CSV de alarmas contra POST /api/sensor-alerts")
    parser.add_argument("csv", help="CSV de out/ (ruta relativa a tools/sensor-alerts o al directorio actual)")
    parser.add_argument("--url", default=DEFAULT_URL, help=f"punto de entrada (por defecto {DEFAULT_URL})")
    parser.add_argument("--speed", type=float, default=1.0,
                        help="1 = tiempo real, 60 = un día en 24 min, 0 = todo seguido lo más rápido posible")
    parser.add_argument("--shift-to-now", action="store_true",
                        help="desplaza todas las fechas para que la primera alarma sea ahora")
    parser.add_argument("--batch", type=int, default=1,
                        help="alarmas como mucho por petición cuando varias tocan a la vez (por defecto 1)")
    parser.add_argument("--max-retries", type=int, default=30,
                        help="reintentos de una petición que recibe 503 o no conecta (por defecto 30)")
    parser.add_argument("--timeout", type=float, default=30.0, help="segundos de espera por respuesta")
    args = parser.parse_args(argv)
    if args.speed < 0 or args.batch < 1:
        parser.error("--speed no puede ser negativa y --batch debe ser al menos 1")

    path = pathlib.Path(args.csv)
    if not path.exists() and (TOOL_DIR / args.csv).exists():
        path = TOOL_DIR / args.csv
    rows = read_alarms(path)
    if not rows:
        print("El CSV no tiene alarmas")
        return 1

    first = rows[0]["_at"]
    shift = datetime.now(timezone.utc).replace(microsecond=0) - first if args.shift_to_now else timedelta(0)
    print(f"{len(rows)} alarmas de {path.name}, de {iso(first + shift)} a {iso(rows[-1]['_at'] + shift)}; "
          f"velocidad {'máxima' if args.speed == 0 else f'x{args.speed:g}'} -> {args.url}")

    client = Client(args.url, args.timeout)
    stats = {"sent": 0, "accepted": 0, "rejected": 0, "failed": 0, "retries": 0, "rejected_shown": 0}
    max_late = 0.0
    start = time.monotonic()
    last_report = start
    i = 0
    try:
        while i < len(rows):
            due = 0.0 if args.speed == 0 else (rows[i]["_at"] - first).total_seconds() / args.speed
            wait = start + due - time.monotonic()
            if wait > 0:
                time.sleep(wait)
            max_late = max(max_late, time.monotonic() - start - due)
            # Alarms that are due by now go together, up to --batch.
            now = time.monotonic() - start
            batch = [rows[i]]
            while (len(batch) < args.batch and i + len(batch) < len(rows)
                   and (args.speed == 0
                        or (rows[i + len(batch)]["_at"] - first).total_seconds() / args.speed <= now)):
                batch.append(rows[i + len(batch)])
            answered = send(client, [payload(r, shift) for r in batch], args.max_retries, stats)
            stats["sent"] += len(batch)
            i += len(batch)
            if not answered:
                # Retrying alarm after alarm against a service that is down
                # would take hours; better to stop and say so.
                print(f"El punto de entrada no responde: se detiene con {len(rows) - i} alarmas sin enviar")
                break
            if time.monotonic() - last_report >= 10:
                last_report = time.monotonic()
                print(f"  {stats['sent']}/{len(rows)} enviadas")
    except KeyboardInterrupt:
        print("Interrumpido")
    finally:
        client.close()

    elapsed = time.monotonic() - start
    rate = stats["sent"] / elapsed if elapsed > 0 else float("nan")
    print(f"Enviadas: {stats['sent']}; aceptadas: {stats['accepted']}; rechazadas: {stats['rejected']}; "
          f"sin respuesta: {stats['failed']}; reintentos: {stats['retries']}")
    print(f"Tiempo: {elapsed:.1f} s ({rate:.0f} alarmas/s)"
          + ("" if args.speed == 0 else f"; retraso máximo sobre el horario: {max_late:.2f} s"))
    return 0 if stats["accepted"] == len(rows) else 1


if __name__ == "__main__":
    sys.exit(main())
