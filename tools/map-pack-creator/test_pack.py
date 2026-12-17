"""Regression tests and a network-free synthetic archive generator.

Run manually with python -m unittest test_pack. The fixture is NOT navigational data.
"""
import gzip
import tempfile
from pathlib import Path
from unittest import TestCase

import mapbox_vector_tile
from pmtiles.tile import Compression, TileType, zxy_to_tileid
from pmtiles.writer import Writer

from pack import Region, create_pack, ranges, tile_count, tile_plan, verify_output


def fixture(source):
    # One synthetic zoom-0 vector tile: simple land, lake, and road.
    extent = 4096
    layers = [
        {"name": "earth", "features": [{"geometry": {"type": "Polygon", "coordinates": [
            [(0, 0), (extent, 0), (extent, extent), (0, extent), (0, 0)]]}, "properties": {}}]},
        {"name": "water", "features": [{"geometry": {"type": "Polygon", "coordinates": [
            [(900, 900), (2000, 900), (2000, 2100), (900, 2100), (900, 900)]]},
            "properties": {"kind": "lake"}}]},
        {"name": "roads", "features": [{"geometry": {"type": "LineString", "coordinates": [
            (100, 2500), (3900, 2500)]}, "properties": {"kind": "major_road"}}]},
        {"name": "places", "features": [{"geometry": {"type": "Point", "coordinates": (2500, 1600)},
                                        "properties": {"name": "TEST", "kind_detail": "city"}}]},
    ]
    encoded = mapbox_vector_tile.encode(layers, default_options={"y_coord_down": True})
    with source.open("wb") as handle:
        writer = Writer(handle)
        try:
            writer.write_tile(zxy_to_tileid(0, 0, 0), gzip.compress(encoded))
            writer.finalize({"tile_type": TileType.MVT, "tile_compression": Compression.GZIP,
                             "min_lat_e7": -850000000, "max_lat_e7": 850000000,
                             "min_lon_e7": -1800000000, "max_lon_e7": 1800000000},
                            {"name": "SYNTHETIC TEST", "vector_layers": [{"id": l["name"]} for l in layers]})
        finally:
            writer.tile_f.close()


class TestPack(TestCase):
    def test_counts_and_sorted_ids(self):
        region = Region(-180, -85, 180, 85, 0, 2)
        self.assertEqual(tile_count(region), 1 + 4 + 16)
        ids = [tile[0] for tile in tile_plan(region)]
        self.assertEqual(ids, sorted(set(ids)))

    def test_region_validation(self):
        with self.assertRaises(ValueError):
            Region(10, 0, -10, 1)
        with self.assertRaises(ValueError):
            Region(0, 0, 1, 91)
        with self.assertRaises(ValueError):
            Region(0, 0, 1, 1, 14, 13)
        with self.assertRaises(ValueError):
            tile_plan(Region(-180, -85, 180, 85, 0, 15))

    def test_synthetic_raster(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp) / "synthetic.pmtiles"
            result = Path(tmp) / "raster.pmtiles"
            region = Region(-180, -85, 180, 85, 0, 0)
            fixture(source)
            create_pack(str(source), result, region, style="dark")
            verify_output(result, region)
            with self.assertRaises(ValueError):
                create_pack(str(source), result, region)


if __name__ == "__main__":
    # A tiny archive for the Android import pipeline only.
    # The geometries are fictitious and must not be used as a real map.
    import argparse
    parser = argparse.ArgumentParser()
    parser.add_argument("--fixture", required=True, help="New output raster PMTiles filename")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        source = Path(tmp) / "synthetic.pmtiles"
        fixture(source)
        create_pack(str(source), Path(args.fixture), Region(-180, -85, 180, 85, 0, 0),
                    report=lambda _, value: print(value))
