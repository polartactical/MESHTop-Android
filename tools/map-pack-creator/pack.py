"""Create MESHTop-compatible raster PMTiles from an authorized Protomaps v4 archive."""
from __future__ import annotations

import argparse
from dataclasses import dataclass
from functools import lru_cache
import gzip
import io
import math
import mmap
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import threading
import time
from urllib.parse import urlparse
from urllib.request import Request, urlopen

from PIL import Image, ImageDraw, ImageFont
import mapbox_vector_tile
from pmtiles.reader import Reader
from pmtiles.tile import Compression, TileType, zxy_to_tileid
from pmtiles.writer import Writer

MAX_TILES = 35_000
MAX_BYTES = 2 * 1024**3
MERCATOR_LAT = 85.05112878
BUILDS_URL = "https://maps.protomaps.com/builds/"
ATTRIBUTION = "© OpenStreetMap contributors, © Protomaps"
SIZE = 256
SCALE = 2
CANVAS = SIZE * SCALE


class Cancelled(Exception):
    pass


@dataclass(frozen=True)
class Region:
    west: float
    south: float
    east: float
    north: float
    min_zoom: int = 6
    max_zoom: int = 14

    def __post_init__(self):
        if not all(math.isfinite(v) for v in self.bounds):
            raise ValueError("Coordinates must be finite.")
        if not (-180 <= self.west < self.east <= 180 and
                -MERCATOR_LAT <= self.south < self.north <= MERCATOR_LAT):
            raise ValueError("Enter valid west, south, east, north bounds (no date-line crossing).")
        if not 0 <= self.min_zoom <= self.max_zoom <= 15:
            raise ValueError("Zooms must be between 0 and 15.")

    @property
    def bounds(self):
        return self.west, self.south, self.east, self.north

    @property
    def bbox(self):
        return ",".join(f"{v:.7f}" for v in self.bounds)


def world_xy(lon, lat):
    lat = min(MERCATOR_LAT, max(-MERCATOR_LAT, lat))
    return (lon + 180) / 360, (1 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2


def world_lonlat(x, y):
    return x * 360 - 180, math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * y))))


def ranges(region, z):
    n = 1 << z
    x0, y0 = world_xy(region.west, region.north)
    x1, y1 = world_xy(region.east, region.south)
    lo = lambda v: min(n - 1, max(0, math.floor(v * n)))
    hi = lambda v: min(n - 1, max(0, math.ceil(v * n) - 1))
    return range(lo(x0), max(lo(x0), hi(x1)) + 1), range(lo(y0), max(lo(y0), hi(y1)) + 1)


def tile_count(region):
    return sum(len(xs) * len(ys) for z in range(region.min_zoom, region.max_zoom + 1)
               for xs, ys in [ranges(region, z)])


def tile_plan(region):
    count = tile_count(region)
    if count > MAX_TILES:
        raise ValueError(f"{count:,} tiles exceeds the {MAX_TILES:,} tile limit; lower zoom or shrink the region.")
    return sorted(((zxy_to_tileid(z, x, y), z, x, y)
                   for z in range(region.min_zoom, region.max_zoom + 1)
                   for xs, ys in [ranges(region, z)] for x in xs for y in ys))


def latest_build():
    # Use only the advertised archive catalog, not an interactive XYZ tile endpoint.
    request = Request(BUILDS_URL, headers={"User-Agent": "MESHTop-Map-Pack-Creator/0.1"})
    with urlopen(request, timeout=20) as response:
        data = response.read(4 * 1024 * 1024 + 1)
    if len(data) > 4 * 1024 * 1024:
        raise ValueError("Build catalog unexpectedly large. Paste an archive URL manually.")
    dates = re.findall(r"\b(20\d{6})\.pmtiles\b", data.decode("utf-8", errors="replace"))
    if not dates:
        raise ValueError("No build found automatically. Open the build catalog and paste a dated archive URL.")
    return f"https://build.protomaps.com/{max(dates)}.pmtiles"


def validate_source(source):
    if not source:
        raise ValueError("Choose a local PMTiles archive or a dated Protomaps build URL.")
    parsed = urlparse(source)
    if parsed.scheme in ("http", "https"):
        if (parsed.scheme != "https" or parsed.netloc != "build.protomaps.com" or
                not re.fullmatch(r"/20\d{6}\.pmtiles", parsed.path) or parsed.query or parsed.fragment):
            raise ValueError("Use a dated Protomaps build URL or a local PMTiles file.")
        return True
    if not Path(source).is_file() or Path(source).suffix.lower() != ".pmtiles":
        raise ValueError("Local source must be an existing .pmtiles file.")
    return False


def check_cancel(cancel):
    if cancel.is_set():
        raise Cancelled("Operation cancelled.")


def run_cli(args, cancel, report):
    # No shell interpolation. Keep log output available without blocking cancellation.
    proc = subprocess.Popen(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            text=True, encoding="utf-8", errors="replace",
                            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    tail = []

    def pump():
        for line in proc.stdout:
            line = line.strip()
            if line:
                tail.append(line)
                del tail[:-10]
                report("log", line)

    thread = threading.Thread(target=pump, daemon=True)
    thread.start()
    try:
        while proc.poll() is None:
            check_cancel(cancel)
            time.sleep(0.15)
        thread.join(timeout=3)
        check_cancel(cancel)
        if proc.returncode:
            raise RuntimeError("PMTiles CLI failed:\n" + "\n".join(tail))
    finally:
        if proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=3)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()
        thread.join(timeout=3)
        if proc.stdout:
            proc.stdout.close()


PALETTES = {
    "dark": dict(earth="#25302f", water="#142f43", green="#314a3e", urban="#393b3b",
                 ice="#748b98", building="#555d5d", minor="#77858a", major="#d4b885",
                 casing="#1b2225", boundary="#798e98", text="#e7edf0", halo="#172024"),
    "light": dict(earth="#eeeae1", water="#a7d0e6", green="#c1dbb1", urban="#e0dedb",
                  ice="#d7e8f1", building="#c3b7ae", minor="#fcfcfa", major="#e9ad60",
                  casing="#a8a39b", boundary="#8d8996", text="#303942", halo="#ffffff"),
}


@lru_cache(maxsize=12)
def load_font(size):
    # Explicit Windows/DejaVu fallback supports Icelandic place names.
    candidates = [Path(os.environ.get("WINDIR", r"C:\Windows")) / "Fonts" / "segoeui.ttf",
                  Path("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf")]
    for path in candidates:
        if path.exists():
            return ImageFont.truetype(str(path), size * SCALE)
    return ImageFont.load_default(size=size * SCALE)


def vector_bytes(data, compression):
    if compression == Compression.GZIP:
        with gzip.GzipFile(fileobj=io.BytesIO(data)) as handle:
            data = handle.read(32 * 1024 * 1024 + 1)
    elif compression != Compression.NONE:
        raise ValueError("Only gzip or uncompressed vector tiles are supported.")
    if len(data) > 32 * 1024 * 1024:
        raise ValueError("Vector tile exceeds decoding limit.")
    return data


def render_tile(data, compression, zoom, style):
    palette = PALETTES[style]
    image = Image.new("RGB", (CANVAS, CANVAS), palette["earth"])
    draw = ImageDraw.Draw(image)
    if data is None:
        # Mark a sparse/missing source tile explicitly rather than depicting it as land or water.
        draw.rectangle((0, 0, CANVAS - 1, CANVAS - 1), outline=palette["boundary"], width=2)
        draw.text((CANVAS / 2, CANVAS / 2), "No map data", font=load_font(10), anchor="mm", fill=palette["text"])
    layers = mapbox_vector_tile.decode(vector_bytes(data, compression),
                                     default_options={"y_coord_down": True}) if data else {}

    def features(layer):
        obj = layers.get(layer, {})
        extent = max(1, obj.get("extent", 4096))
        factor = CANVAS / extent

        def point(p):
            return p[0] * factor, p[1] * factor
        for feature in obj.get("features", []):
            geo = feature.get("geometry") or {}
            yield geo.get("type"), geo.get("coordinates", []), feature.get("properties", {}), point

    def polygons(kind, coordinates, point, fill):
        rings = [coordinates] if kind == "Polygon" else coordinates if kind == "MultiPolygon" else []
        for polygon in rings:
            if not polygon or len(polygon[0]) < 3:
                continue
            outer = [point(p) for p in polygon[0]]
            if len(polygon) == 1:
                draw.polygon(outer, fill=fill)
            else:
                mask = Image.new("L", image.size)
                pen = ImageDraw.Draw(mask)
                pen.polygon(outer, fill=255)
                for hole in polygon[1:]:
                    if len(hole) >= 3:
                        pen.polygon([point(p) for p in hole], fill=0)
                image.paste(fill, (0, 0, CANVAS, CANVAS), mask)

    def lines(kind, coordinates, point, fill, width):
        paths = [coordinates] if kind == "LineString" else coordinates if kind == "MultiLineString" else []
        for path in paths:
            if len(path) >= 2:
                draw.line([point(p) for p in path], fill=fill, width=max(1, round(width * SCALE)), joint="curve")

    green = {"forest", "wood", "grass", "grassland", "park", "meadow", "farmland", "nature_reserve",
             "national_park", "garden", "golf_course", "scrub", "wetland", "orchard"}
    for layer in ("earth", "landcover", "landuse", "natural", "water", "buildings"):
        for kind, coordinates, props, point in features(layer):
            category = props.get("kind", "")
            if layer == "water":
                fill = palette["water"]
                lines(kind, coordinates, point, fill, 1.0)
            elif layer == "buildings":
                if zoom < 13:
                    continue
                fill = palette["building"]
            elif category == "glacier":
                fill = palette["ice"]
            elif category in green:
                fill = palette["green"]
            elif layer == "landuse" and category in {"residential", "industrial", "commercial",
                                                     "urban_area", "retail", "aerodrome"}:
                fill = palette["urban"]
            elif layer == "earth":
                fill = palette["earth"]
            else:
                continue
            polygons(kind, coordinates, point, fill)

    for kind, coordinates, props, point in features("boundaries"):
        lines(kind, coordinates, point, palette["boundary"], 0.7)

    roads = []
    for kind, coordinates, props, point in features("roads"):
        category = props.get("kind", "")
        detail = props.get("kind_detail", props.get("highway", ""))
        rank = 3 if category in {"highway", "major_road"} or detail in {"motorway", "trunk", "primary"} else (
            2 if category in {"medium_road"} or detail in {"secondary", "tertiary"} else 1)
        if zoom < 10 and rank == 1:
            continue
        width = (0.5 + rank * 0.5) * (1.5 if zoom >= 13 else 0.9)
        roads.append((rank, kind, coordinates, point, width))
    for rank, kind, coordinates, point, width in sorted(roads, key=lambda r: r[0]):
        lines(kind, coordinates, point, palette["casing"], width + 1.2)
        lines(kind, coordinates, point, palette["major"] if rank >= 2 else palette["minor"], width)

    labels = []
    for kind, coordinates, props, point in features("places"):
        name = props.get("name") or props.get("name:en")
        detail = props.get("kind_detail", props.get("kind", ""))
        if not isinstance(name, str) or kind != "Point" or len(coordinates) < 2:
            continue
        rank = 0 if detail in {"country", "city"} else 1 if detail in {"town", "state", "province"} else 2
        if rank == 2 and zoom < 10:
            continue
        labels.append((rank, name[:80], point(coordinates)))
    occupied = []
    fonts = {0: load_font(13), 1: load_font(11), 2: load_font(10)}
    for rank, name, (x, y) in sorted(labels, key=lambda l: l[0]):
        font = fonts[rank]
        box = draw.textbbox((x, y), name, font=font, anchor="mm", stroke_width=SCALE)
        if box[0] < 1 or box[1] < 1 or box[2] >= CANVAS or box[3] >= CANVAS:
            continue
        if any(box[0] < b[2] and box[2] > b[0] and box[1] < b[3] and box[3] > b[1] for b in occupied):
            continue
        draw.text((x, y), name, font=font, anchor="mm", fill=palette["text"],
                  stroke_width=SCALE, stroke_fill=palette["halo"])
        occupied.append(box)

    image = image.resize((SIZE, SIZE), Image.Resampling.LANCZOS)
    output = io.BytesIO()
    image.save(output, format="PNG", compress_level=5)
    return output.getvalue()


def verify_output(path, region):
    if path.stat().st_size > MAX_BYTES:
        raise ValueError("Output exceeded Android's 2 GiB import limit.")
    with path.open("rb") as file, mmap.mmap(file.fileno(), 0, access=mmap.ACCESS_READ) as mapped:
        reader = Reader(lambda offset, length: mapped[offset:offset + length])
        h = reader.header()
        if (h["version"] != 3 or h["tile_type"] != TileType.PNG or
                h["tile_compression"] != Compression.NONE or
                h["min_zoom"] != region.min_zoom or h["max_zoom"] != region.max_zoom or
                h["addressed_tiles_count"] != tile_count(region)):
            raise ValueError("Generated archive has unexpected header values.")
        if not reader.metadata().get("attribution"):
            raise ValueError("Generated archive lacks attribution.")
        xs, ys = ranges(region, region.max_zoom)
        sample = reader.get(region.max_zoom, xs[len(xs) // 2], ys[len(ys) // 2])
        with Image.open(io.BytesIO(sample)) as image:
            if image.size != (SIZE, SIZE) or image.format != "PNG":
                raise ValueError("Unexpected sample tile format.")
            image.verify()


def create_pack(source, output, region, style="dark", cli=None, cancel=None, report=None):
    cancel = cancel or threading.Event()
    report = report or (lambda kind, value: None)
    if style not in PALETTES:
        raise ValueError("Choose dark or light style.")
    plan = tile_plan(region)
    remote = validate_source(source)
    output = Path(output).expanduser().resolve()
    if output.suffix.lower() != ".pmtiles" or output.exists():
        raise ValueError("Choose a new output .pmtiles file. Existing files are never overwritten.")
    if not output.parent.is_dir():
        raise ValueError("Output directory does not exist.")
    if shutil.disk_usage(output.parent).free < 256 * 1024**2:
        raise ValueError("At least 256 MiB of free destination storage is required.")
    check_cancel(cancel)
    with tempfile.TemporaryDirectory(prefix=".meshtop-", dir=output.parent) as tmp:
        work = Path(tmp)
        if remote:
            if not cli:
                raise ValueError("Locate the official pmtiles executable before using a remote archive.")
            local = work / "region-vector.pmtiles"
            report("stage", "Extracting regional vector archive (official PMTiles CLI)…")
            run_cli([str(cli), "extract", source, str(local), "--bbox=" + region.bbox,
                     "--maxzoom=" + str(region.max_zoom), "--download-threads=2"], cancel, report)
        else:
            local = Path(source).expanduser().resolve()

        candidate = work / "output.pmtiles"
        report("stage", "Rendering raster tiles locally…")
        with local.open("rb") as file, mmap.mmap(file.fileno(), 0, access=mmap.ACCESS_READ) as mapped:
            reader = Reader(lambda offset, length: mapped[offset:offset + length])
            h = reader.header()
            if h["version"] != 3 or h["tile_type"] != TileType.MVT:
                raise ValueError("Source must be a Protomaps-compatible vector PMTiles v3 archive.")
            if h["tile_compression"] not in (Compression.NONE, Compression.GZIP):
                raise ValueError("Unsupported source tile compression.")
            if h["min_zoom"] > region.min_zoom or h["max_zoom"] < region.max_zoom:
                raise ValueError("Requested zoom range is not covered by source.")
            source_bounds = tuple(h[key] / 1e7 for key in
                                  ("min_lon_e7", "min_lat_e7", "max_lon_e7", "max_lat_e7"))
            # Remote extracts may round their header bounds; source coverage is checked at tile level below.
            metadata = reader.metadata()
            layer_ids = {layer.get("id") for layer in metadata.get("vector_layers", [])}
            if layer_ids and not {"roads", "water", "places"}.issubset(layer_ids):
                raise ValueError("Source is not a supported Protomaps basemap (roads/water/places layers required).")
            if not remote and (region.west < source_bounds[0] - 1e-6 or region.south < source_bounds[1] - 1e-6 or
                               region.east > source_bounds[2] + 1e-6 or region.north > source_bounds[3] + 1e-6):
                raise ValueError("Selected area lies outside the local archive's bounds.")
            total_bytes = missing = present = 0
            with candidate.open("wb") as dst:
                writer = Writer(dst)
                try:
                    for index, (tile_id, z, x, y) in enumerate(plan, 1):
                        check_cancel(cancel)
                        data = reader.get(z, x, y)
                        if data is None:
                            missing += 1
                        else:
                            present += 1
                        png = render_tile(data, h["tile_compression"], z, style)
                        total_bytes += len(png)
                        if total_bytes > MAX_BYTES - 32 * 1024**2:
                            raise ValueError("Conservative 2 GiB limit reached; select a smaller region.")
                        writer.write_tile(tile_id, png)
                        if index == 1 or index % 25 == 0 or index == len(plan):
                            report("progress", (index, len(plan)))
                            if shutil.disk_usage(output.parent).free < 128 * 1024**2:
                                raise ValueError("Destination disk is running low on space.")
                    if not present or missing > len(plan) // 4:
                        raise ValueError(f"Source does not adequately cover selection ({missing}/{len(plan)} tiles absent).")
                    if missing:
                        report("log", f"{missing} source tiles absent; no-data tiles substituted.")
                    west, south, east, north = region.bounds
                    header = {
                        "tile_type": TileType.PNG,
                        "tile_compression": Compression.NONE,
                        "min_lon_e7": round(west * 1e7), "min_lat_e7": round(south * 1e7),
                        "max_lon_e7": round(east * 1e7), "max_lat_e7": round(north * 1e7),
                        "center_lon_e7": round((west + east) * 5e6),
                        "center_lat_e7": round((south + north) * 5e6),
                        "center_zoom": region.min_zoom,
                    }
                    original = metadata.get("attribution")
                    attribution = ATTRIBUTION + (" · " + original[:2000] if isinstance(original, str)
                                                 and original and "OpenStreetMap" not in original else "")
                    if shutil.disk_usage(output.parent).free < writer.offset + 64 * 1024**2:
                        raise ValueError("Not enough disk space to finalize the archive.")
                    writer.finalize(header, {"name": output.stem, "format": "png", "type": "baselayer",
                                     "bounds": region.bbox, "minzoom": region.min_zoom, "maxzoom": region.max_zoom,
                                     "attribution": attribution, "style": style, "description": "MESHTop raster basemap",
                                     "source": Path(source).name if not remote else source})
                finally:
                    writer.tile_f.close()
        check_cancel(cancel)
        report("stage", "Validating output…")
        verify_output(candidate, region)
        if cli:
            run_cli([str(cli), "verify", str(candidate)], cancel, report)
        check_cancel(cancel)
        # Windows rename fails if the destination exists. On Unix use link to avoid overwriting.
        try:
            if os.name == "nt":
                os.rename(candidate, output)
            else:
                os.link(candidate, output)
        except OSError as exc:
            raise RuntimeError("Could not publish output. Choose a writable local directory and new filename.") from exc
    report("stage", f"Finished: {output} ({output.stat().st_size / 1024**2:.1f} MiB)")
    return output


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", help="Local Protomaps vector PMTiles or dated build URL")
    parser.add_argument("output", help="New raster PMTiles path")
    parser.add_argument("--bbox", required=True, help="west,south,east,north (use --bbox=...)")
    parser.add_argument("--min-zoom", type=int, default=6)
    parser.add_argument("--max-zoom", type=int, default=14)
    parser.add_argument("--style", choices=PALETTES, default="dark")
    parser.add_argument("--pmtiles", default=shutil.which("pmtiles"))
    args = parser.parse_args()
    try:
        region = Region(*map(float, args.bbox.split(",")), args.min_zoom, args.max_zoom)
        create_pack(args.source, args.output, region, args.style, args.pmtiles,
                    report=lambda kind, value: print(value, flush=True))
    except (Exception, KeyboardInterrupt) as exc:
        parser.exit(1, f"Error: {exc}\n")


if __name__ == "__main__":
    main()
