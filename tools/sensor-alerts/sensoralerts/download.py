"""Downloads into the cache folder, which git ignores.

Each file is downloaded once: later runs read the cache, so the CSV files can
be regenerated offline and do not change when a source is updated.
"""

from __future__ import annotations

import os
import re
import shutil
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import date, timedelta

from . import config

CACHE = config.CACHE_DIR


def _fetch(url: str, target, *, data: bytes | None = None, secret: str | None = None,
           attempts: int = 3) -> None:
    """Downloads to a temporary file and renames it, so an interrupted
    download never leaves a truncated file in the cache.

    With a secret in the URL, errors name neither the URL nor the secret.
    """
    target.parent.mkdir(parents=True, exist_ok=True)
    partial = target.with_suffix(target.suffix + ".part")
    request = urllib.request.Request(url, data=data, headers={"User-Agent": config.USER_AGENT})
    for attempt in range(1, attempts + 1):
        try:
            with urllib.request.urlopen(request, timeout=300) as response, open(partial, "wb") as out:
                shutil.copyfileobj(response, out)
            partial.replace(target)
            return
        except (urllib.error.URLError, TimeoutError, ConnectionError) as error:
            reason = type(error).__name__ if secret else str(error)
            if attempt == attempts:
                where = target.name if secret else url
                raise RuntimeError(f"No se pudo descargar {where}: {reason}") from None
            time.sleep(5 * attempt)


def cached(name: str, url: str, **kwargs):
    target = CACHE / name
    if not target.exists():
        print(f"  descargando {name}")
        _fetch(url, target, **kwargs)
        # Some servers answer a missing file with an HTML page and status 200.
        if target.suffix in (".zip", ".xlsx"):
            with open(target, "rb") as f:
                if f.read(2) != b"PK":
                    target.unlink()
                    raise RuntimeError(f"{name}: el servidor no devolvió un fichero ZIP")
    return target


# --- NASA FIRMS -------------------------------------------------------------

def firms_chunks(first: date, last: date):
    """(start, days) requests that cover [first, last]; FIRMS allows 5 days."""
    day = first
    while day <= last:
        days = min(config.FIRMS_MAX_DAYS_PER_REQUEST, (last - day).days + 1)
        yield day, days
        day += timedelta(days=days)


def firms_csv(source: str, start: date, days: int):
    name = f"firms/{source}_{start.isoformat()}_{days}d.csv"
    target = CACHE / name
    if target.exists():
        return target
    key = os.environ.get("FIRMS_MAP_KEY", "").strip()
    if not key:
        raise RuntimeError("Falta la variable de entorno FIRMS_MAP_KEY para descargar "
                           f"{name} (solo hace falta la primera vez)")
    url = (f"{config.FIRMS_BASE_URL}/api/area/csv/{key}/{source}/"
           f"{config.FIRMS_PASS_AREA}/{days}/{start.isoformat()}")
    print(f"  descargando {name}")
    _fetch(url, target, secret=key)
    text = target.read_text(encoding="utf-8", errors="replace")
    if not text.startswith("latitude"):
        target.unlink()
        # The answer may echo the key: it is not printed.
        raise RuntimeError(f"FIRMS no devolvió un CSV para {source} desde {start}")
    return target


# --- Catastro ----------------------------------------------------------------

CATASTRO_ATOM = "http://www.catastro.hacienda.gob.es/INSPIRE/buildings/39/ES.SDGC.bu.atom_39.xml"


def catastro_zips():
    atom = cached("catastro/atom_39.xml", CATASTRO_ATOM)
    # The feed is ISO-8859-1: read as UTF-8, the Ñ of names like Santoña
    # would be lost and those URLs would fail.
    text = atom.read_text(encoding="iso-8859-1")
    urls = sorted(set(re.findall(r'href="(https://[^"]+/A\.ES\.SDGC\.BU\.(39\d{3})\.zip)"', text)))
    paths = []
    for url, code in urls:
        quoted = urllib.parse.quote(url, safe=":/")
        paths.append((code, cached(f"catastro/A.ES.SDGC.BU.{code}.zip", quoted)))
    return paths


# --- OpenStreetMap -------------------------------------------------------------

OVERPASS_URL = "https://overpass-api.de/api/interpreter"
CANTABRIA_AREA = 'area["ISO3166-2"="ES-CB"]["admin_level"="4"]->.cb;'


def overpass(name: str, query: str):
    data = urllib.parse.urlencode({"data": query}).encode()
    return cached(f"osm/{name}.json", OVERPASS_URL, data=data)


def osm_containers():
    return overpass("containers", "[out:json][timeout:300];" + CANTABRIA_AREA + """
        (nwr["amenity"="recycling"]["recycling_type"="container"](area.cb);
         nwr["amenity"="waste_disposal"](area.cb););
        out center;""")


def osm_roads():
    classes = "|".join(sorted(set(config.OSM_VEHICLE_ROADS + config.OSM_STREET_ROADS)))
    return overpass("roads", "[out:json][timeout:600];" + CANTABRIA_AREA + f"""
        way["highway"~"^({classes})$"](area.cb);
        out geom;""")


# --- Test datasets and statistics -----------------------------------------------

CAGLIARI_URL = ("https://data.mendeley.com/public-files/datasets/48j7mm8k56/files/"
                "26539d66-40f4-43ef-ad62-fe72ff3a107f/file_downloaded")
CAGLIARI_RECORDINGS = 20
NIST_SUMMARY_URL ="https://www.nist.gov/document/summarynistsmokeboxroomresultsxlsx"
UK_FIRE0102_URL = ("https://assets.publishing.service.gov.uk/media/"
                   "6ada2ac39223b6191dab330c/FIRE0102.xlsx")


def cagliari_dir():
    """The dataset is a RAR archive, which the standard library cannot read:
    it is extracted with bsdtar (the tar of Windows 10/11, or libarchive-tools
    on Linux)."""
    archive = cached("cagliari/dataset-smoke-detection.rar", CAGLIARI_URL)
    folder = archive.parent / "Dataset Smoke Detection"
    # 20 recordings: if any is missing (a half-deleted cache), extract again.
    if len(list(folder.glob("NODE*/*.csv"))) < CAGLIARI_RECORDINGS:
        tar = shutil.which("bsdtar") or (r"C:\Windows\System32\tar.exe"
                                         if os.name == "nt" else shutil.which("tar"))
        subprocess.run([tar, "-xf", archive.name], cwd=archive.parent, check=True)
    return folder


def nist_summary():
    return cached("nist/tn1947-summary.xlsx", NIST_SUMMARY_URL)


def uk_fire0102():
    return cached("ukfire/FIRE0102.xlsx", UK_FIRE0102_URL)


def ine_population():
    day = config.INE_DATE.replace("-", "")
    return cached(f"ine/{config.INE_TABLE}_{day}.json",
                  f"https://servicios.ine.es/wstempus/js/ES/DATOS_TABLA/{config.INE_TABLE}"
                  f"?date={day}&tip=A")
