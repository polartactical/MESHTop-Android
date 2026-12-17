# MESHTop Map Pack Creator 0.1.0

Independent desktop tool for the raster PMTiles importer in MESHTop Android PR #24. No Node.js, original MESHTop mapmaker, Android build, API key or online tile-server scraper required.

## Windows quick start

1. Install Python 3.12 (including Tcl/Tk) from [python.org](https://www.python.org/downloads/). Run `setup-windows.bat` once to create a local virtual environment and install the Python dependencies.
2. For online extraction, obtain the appropriate Windows executable from the official [go-pmtiles releases](https://github.com/protomaps/go-pmtiles/releases). Extract it alongside this README as `pmtiles.exe`, or select its path in the app. This is not needed if a local Protomaps vector PMTiles file covers the region and zoom levels.
3. Run `start-windows.bat`. Click **Load outline** for the optional Natural Earth overview (cached for subsequent offline use). Use a preset or enter coordinates manually; left-drag selects a rectangle, right-drag pans, and the wheel zooms the preview. Fit selection updates the view. The outline is for selecting geography, not street-level inspection.
4. Select **Latest build** to find an advertised dated Protomaps archive; if automated lookup fails, open **Build catalog** and paste a dated archive URL of the form `https://build.protomaps.com/YYYYMMDD.pmtiles`. Alternatively, browse to a local Protomaps v4-compatible vector PMTiles file.
5. Select zoom range, style, and a new output .pmtiles filename in a writable local folder. Start with **Capital region (Iceland)** for the first real test. Click **Generate PMTiles**. The archive extraction (remote only) uses the official PMTiles CLI. Raster rendering happens on your PC.
6. Use **Preview output** to inspect center tiles, then copy the pack to your Android device and import in MAP → Basemap → Offline map packs. Turn off internet while keeping Bluetooth on to confirm the map and radio overlays still work.

## Command line

From this directory, using the virtual environment Python:

```bat
.venv\Scripts\python.exe pack.py region-vector.pmtiles capital-region.pmtiles --bbox=-22.20,63.97,-21.55,64.25 --min-zoom=6 --max-zoom=14 --style=dark
```

For remote extraction, replace the source path with a dated archive URL from the official [Protomaps builds](https://maps.protomaps.com/builds/) and add `--pmtiles=path\to\pmtiles.exe`. Local mode is fully offline.

## Network-free Android test fixture

To exercise the writer and Android import independently of any live archive:

```bat
.venv\Scripts\python.exe test_pack.py --fixture synthetic-test.pmtiles
```

This is a world-scale zoom-0 synthetic drawing named TEST, not a real navigational map. It verifies the import/render pipeline only. For real coverage tests, generate an Iceland regional pack. Run the supplied regression tests locally with:

```bat
.venv\Scripts\python.exe -m unittest test_pack
```

## First release scope

- 256 x 256 PNG tiles in PMTiles v3, no tile compression, gzip-compressed directory/metadata, valid geographic bounds and attribution.
- Maximum 35,000 requested tiles, 2 GiB Android import cap, zoom 0–15 and no antimeridian crossing. Estimates are approximate; extraction size and render time depend on actual data, terrain/road density and machine.
- Dark/light **simplified** local raster styles: earth, water, vegetation, urban areas, roads, boundaries, buildings, and basic city/town labels. Not identical to the online style; no full typography, road shields, glyph/POI styling, or hillshade. Labels are placed independently per tile, so edge labels may be absent.
- The Natural Earth preview is a coarse country outline, with Icelandic city labels. Street-level detail is visible only in the generated raster preview and Android app.
- Missing source tiles are marked "No map data"; more than 25% missing rejects the build. Verify actual coverage in the preview and Android.
- Cancellation stops extraction/rendering, and temporary data is removed. A new file is only published after archive verification. No existing pack is overwritten. Cancellation is not resumable in this initial release.
- For remote extraction, the CLI is an external prerequisite; no automatic executable downloads. Rendering and GUI are separate from Android. Windows distribution as a single executable can follow after testing.
- Pack creation requires sufficient space in both the destination and system temp directory (the PMTiles writer stages tile data); allow several times the estimate. Large jobs can take a considerable time. The optional CLI verification is run if you specify its path.
- Map data source: [Protomaps basemap downloads](https://docs.protomaps.com/basemaps/downloads) (ODbL Produced Work, © OpenStreetMap contributors and © Protomaps); [Natural Earth](https://www.naturalearthdata.com/about/terms-of-use/) public-domain overview. Do not use public XYZ tile servers for bulk offline downloads. Local input must be a compatible Protomaps v4 archive.
- No build or runtime tests have been run for this PR; verify locally before relying on the generated pack.
