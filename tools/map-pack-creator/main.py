"""Tk desktop frontend for the MESHTop offline map creator."""
from __future__ import annotations

import io
import math
import mmap
import os
from pathlib import Path
import queue
import shutil
import threading
import tkinter as tk
from tkinter import filedialog, messagebox, ttk
from urllib.request import Request, urlopen
import webbrowser
import zipfile

from PIL import Image, ImageTk
from pmtiles.reader import Reader
import shapefile

from pack import (BUILDS_URL, MAX_TILES, MERCATOR_LAT, Region, create_pack, latest_build,
                  ranges, tile_count, world_lonlat, world_xy, Cancelled)

VERSION = "0.1.0"
HERE = Path(__file__).resolve().parent
CACHE = Path(os.environ.get("LOCALAPPDATA", Path.home() / ".cache")) / "MESHTopMapCreator"
OUTLINE = "https://naturalearth.s3.amazonaws.com/10m_cultural/ne_10m_admin_0_countries.zip"
PRESETS = {
    "Capital region (Iceland)": (-22.20, 63.97, -21.55, 64.25, 6, 14),
    "Reykjanes": (-23.10, 63.77, -21.66, 64.22, 6, 13),
    "All Iceland": (-25.1, 63.1, -13.1, 67.1, 5, 11),
    "Akureyri": (-18.30, 65.57, -17.93, 65.81, 6, 14),
    "World overview": (-180, -85, 180, 85, 0, 4),
}


def outline_data():
    CACHE.mkdir(parents=True, exist_ok=True)
    archive = CACHE / "country-outlines.zip"
    if not archive.exists():
        request = Request(OUTLINE, headers={"User-Agent": "MESHTop-Map-Pack-Creator/0.1"})
        with urlopen(request, timeout=40) as response:
            data = response.read(20 * 1024**2 + 1)
        if len(data) > 20 * 1024**2:
            raise ValueError("Country outline archive exceeds expected size.")
        with zipfile.ZipFile(io.BytesIO(data)) as check:
            if check.testzip() is not None:
                raise ValueError("Country outline archive is corrupt.")
        archive.write_bytes(data)
    result = []
    with zipfile.ZipFile(archive) as zipped:
        names = {Path(name).suffix: name for name in zipped.namelist()
                 if Path(name).stem == "ne_10m_admin_0_countries"}
        for ext in (".shp", ".shx", ".dbf"):
            if ext not in names or zipped.getinfo(names[ext]).file_size > 100 * 1024**2:
                raise ValueError("Invalid Natural Earth archive.")
        with shapefile.Reader(shp=io.BytesIO(zipped.read(names[".shp"])),
                              shx=io.BytesIO(zipped.read(names[".shx"])),
                              dbf=io.BytesIO(zipped.read(names[".dbf"])), encoding="utf-8") as reader:
            for shape in reader.iterShapes():
                if not shape.points:
                    continue
                parts = list(shape.parts) + [len(shape.points)]
                for start, end in zip(parts, parts[1:]):
                    points = [world_xy(lon, lat) for lon, lat in shape.points[start:end]]
                    if len(points) < 3:
                        continue
                    xs, ys = zip(*points)
                    # Data near the antimeridian is in separate parts in Natural Earth.
                    if max(xs) - min(xs) > 0.98:
                        # Keep polygons local rather than drawing a line across the world.
                        continue
                    result.append(((min(xs), min(ys), max(xs), max(ys)), points))
    return result


class Selector(tk.Canvas):
    def __init__(self, parent, changed):
        super().__init__(parent, background="#102b42", highlightthickness=0, width=610, height=440)
        self.changed = changed
        self.center = world_xy(-21.9, 64.1)
        self.scale = 8000
        self.region = None
        self.shapes = []
        self.start = None
        self.pan = None
        self.box_id = None
        self.bind("<Configure>", lambda _: self.redraw())
        self.bind("<ButtonPress-1>", self.begin)
        self.bind("<B1-Motion>", self.drag)
        self.bind("<ButtonRelease-1>", self.end)
        self.bind("<ButtonPress-3>", self.pan_start)
        self.bind("<B3-Motion>", self.pan_move)
        self.bind("<ButtonRelease-3>", lambda _: setattr(self, "pan", None))
        self.bind("<MouseWheel>", lambda e: self.zoom(e.x, e.y, 1.5 if e.delta > 0 else 1 / 1.5))
        self.bind("<Button-4>", lambda e: self.zoom(e.x, e.y, 1.5))
        self.bind("<Button-5>", lambda e: self.zoom(e.x, e.y, 1 / 1.5))

    def screen(self, x, y):
        return ((x - self.center[0]) * self.scale + self.winfo_width() / 2,
                (y - self.center[1]) * self.scale + self.winfo_height() / 2)

    def world(self, x, y):
        return ((x - self.winfo_width() / 2) / self.scale + self.center[0],
                (y - self.winfo_height() / 2) / self.scale + self.center[1])

    def clamp(self):
        self.center = tuple(min(1, max(0, v)) for v in self.center)

    def fit(self, region):
        a = world_xy(region.west, region.north)
        b = world_xy(region.east, region.south)
        self.center = ((a[0] + b[0]) / 2, (a[1] + b[1]) / 2)
        self.scale = max(100, min(1800000,
                                max(100, self.winfo_width() - 60) / max(b[0] - a[0], 1e-7),
                                max(100, self.winfo_height() - 60) / max(b[1] - a[1], 1e-7)))
        self.region = region
        self.redraw()

    def redraw(self):
        self.delete("all")
        w, h = self.winfo_width(), self.winfo_height()
        if w < 2 or h < 2:
            return
        left, top = self.world(0, 0)
        right, bottom = self.world(w, h)
        for bbox, points in self.shapes:
            if bbox[2] < left or bbox[0] > right or bbox[3] < top or bbox[1] > bottom:
                continue
            # Limit detail when zoomed out; preserve full outline at regional zoom.
            stride = max(1, math.ceil(len(points) / max(80, min(14000, int(self.scale / 12)))))
            xy = [v for p in points[::stride] for v in self.screen(*p)]
            if len(xy) >= 6:
                self.create_polygon(*xy, fill="#344a43", outline="#81948a", width=1)
        for lon, lat, name in [(-21.94, 64.15, "Reykjavík"), (-18.09, 65.68, "Akureyri"),
                               (-22.56, 64.00, "Keflavík"), (-20.27, 63.93, "Selfoss"),
                               (-15.21, 64.25, "Höfn"), (-14.39, 65.27, "Egilsstaðir")]:
            if self.scale < 3000:
                continue
            x, y = self.screen(*world_xy(lon, lat))
            if 6 <= x <= w - 6 and 6 <= y <= h - 6:
                self.create_oval(x-2, y-2, x+2, y+2, fill="white", outline="")
                self.create_text(x+5, y-6, anchor="sw", text=name, fill="#e4ecef", font=("Segoe UI", 9))
        if self.region:
            a = self.screen(*world_xy(self.region.west, self.region.north))
            b = self.screen(*world_xy(self.region.east, self.region.south))
            self.create_rectangle(*a, *b, outline="#39bffc", width=2, dash=(6, 3))
        self.create_text(10, h-10, anchor="sw", fill="#c9d7e3",
                         text="Natural Earth outline · drag to select · right-drag to pan · wheel to zoom",
                         font=("Segoe UI", 9))
        self.box_id = None

    def begin(self, event):
        self.start = (event.x, event.y)
        self.box_id = self.create_rectangle(event.x, event.y, event.x, event.y,
                                            outline="#f8cc61", width=2)

    def drag(self, event):
        if self.start and self.box_id:
            self.coords(self.box_id, *self.start, event.x, event.y)

    def end(self, event):
        if not self.start:
            return
        x0, y0 = self.start
        self.start = None
        if abs(event.x - x0) < 4 or abs(event.y - y0) < 4:
            self.redraw()
            return
        a = self.world(min(x0, event.x), min(y0, event.y))
        b = self.world(max(x0, event.x), max(y0, event.y))
        a = tuple(min(1, max(0, v)) for v in a)
        b = tuple(min(1, max(0, v)) for v in b)
        west, north = world_lonlat(*a)
        east, south = world_lonlat(*b)
        south, north = max(-MERCATOR_LAT, south), min(MERCATOR_LAT, north)
        if west < east and south < north:
            self.changed((west, south, east, north))
        self.redraw()

    def pan_start(self, event):
        self.pan = (event.x, event.y, self.center)

    def pan_move(self, event):
        if self.pan:
            x, y, center = self.pan
            self.center = (center[0] - (event.x - x) / self.scale,
                           center[1] - (event.y - y) / self.scale)
            self.clamp()
            self.redraw()

    def zoom(self, x, y, factor):
        anchor = self.world(x, y)
        self.scale = min(1800000, max(100, self.scale * factor))
        current = self.world(x, y)
        self.center = tuple(v + a - c for v, a, c in zip(self.center, anchor, current))
        self.clamp()
        self.redraw()


class App(tk.Tk):
    def __init__(self):
        super().__init__()
        self.title(f"MESHTop Map Pack Creator {VERSION}")
        self.geometry("1100x760")
        self.minsize(850, 650)
        self.events = queue.Queue()
        self.cancel_event = None
        self.busy = False
        self.last_output = None
        self.source = tk.StringVar()
        self.cli = tk.StringVar(value=shutil.which("pmtiles") or
                                (str(HERE / "pmtiles.exe") if (HERE / "pmtiles.exe").exists() else ""))
        self.output = tk.StringVar(value=str(Path.home() / "Documents" / "capital-region.pmtiles"))
        self.bounds = [tk.StringVar() for _ in range(4)]
        self.low = tk.StringVar(value="6")
        self.high = tk.StringVar(value="14")
        self.style = tk.StringVar(value="dark")
        self.estimate = tk.StringVar(value="")
        self.status = tk.StringVar(value="Choose a region and a source archive.")
        self.preset = tk.StringVar(value=next(iter(PRESETS)))
        self.widgets = []
        self._layout()
        self.set_region(PRESETS[self.preset.get()], fit=False)
        self.after(100, self.fit_selection)
        self.after(100, self.drain)
        self.protocol("WM_DELETE_WINDOW", self.close)
        if (CACHE / "country-outlines.zip").exists():
            self.load_outline()
        for var in self.bounds + [self.low, self.high]:
            var.trace_add("write", lambda *_: self.update_estimate())

    def _button(self, parent, label, command):
        btn = ttk.Button(parent, text=label, command=command)
        self.widgets.append(btn)
        return btn

    def _layout(self):
        content = ttk.Frame(self, padding=12)
        content.pack(fill="both", expand=True)
        ttk.Label(content, text="MESHTop Map Pack Creator", font=("Segoe UI", 19, "bold")).pack(anchor="w")
        ttk.Label(content, text="Select an area, extract open map data and generate a raster PMTiles archive.").pack(anchor="w", pady=(0, 8))
        body = ttk.Frame(content)
        body.pack(fill="both", expand=True)
        left = ttk.Frame(body)
        left.pack(side="left", fill="both", expand=True, padx=(0, 12))
        toolbar = ttk.Frame(left)
        toolbar.pack(fill="x", pady=(0, 6))
        self._button(toolbar, "Load outline", self.load_outline).pack(side="left")
        self._button(toolbar, "Fit selection", self.fit_selection).pack(side="left", padx=4)
        self._button(toolbar, "Preview output", self.preview).pack(side="left")
        self.selector = Selector(left, self.selection_changed)
        self.selector.pack(fill="both", expand=True)
        ttk.Label(left, text="Outline only; preview the generated raster tiles for street-level detail.",
                  wraplength=550).pack(anchor="w", pady=4)

        right = ttk.Frame(body, width=375)
        right.pack(side="right", fill="y")
        right.columnconfigure(0, weight=1)
        ttk.Label(right, text="Region", font=("Segoe UI", 11, "bold")).pack(anchor="w")
        preset = ttk.Combobox(right, values=list(PRESETS), textvariable=self.preset, state="readonly")
        preset.pack(fill="x", pady=3)
        preset.bind("<<ComboboxSelected>>", lambda _: self.set_region(PRESETS[self.preset.get()]))
        self.widgets.append(preset)
        coords = ttk.Frame(right)
        coords.pack(fill="x")
        for index, (name, var) in enumerate(zip(("West", "South", "East", "North"), self.bounds)):
            row, col = divmod(index, 2)
            cell = ttk.Frame(coords)
            cell.grid(row=row, column=col, sticky="ew", padx=2)
            coords.columnconfigure(col, weight=1)
            ttk.Label(cell, text=name).pack(anchor="w")
            entry = ttk.Entry(cell, textvariable=var, width=15)
            entry.pack(fill="x")
            entry.bind("<Return>", lambda _: self.fit_selection())
            self.widgets.append(entry)
        zooms = ttk.Frame(right)
        zooms.pack(fill="x", pady=5)
        for name, var in (("Min zoom", self.low), ("Max zoom", self.high)):
            ttk.Label(zooms, text=name).pack(side="left", padx=2)
            spin = ttk.Spinbox(zooms, from_=0, to=15, textvariable=var, width=4)
            spin.pack(side="left", padx=4)
            self.widgets.append(spin)
        stylebar = ttk.Frame(right)
        stylebar.pack(fill="x")
        ttk.Label(stylebar, text="Style").pack(side="left")
        combo = ttk.Combobox(stylebar, values=("dark", "light"), textvariable=self.style, state="readonly", width=10)
        combo.pack(side="left", padx=6)
        self.widgets.append(combo)
        ttk.Label(right, textvariable=self.estimate, wraplength=370).pack(anchor="w", pady=7)

        ttk.Separator(right).pack(fill="x", pady=4)
        self.path_field(right, "Source archive (local or Protomaps build URL)", self.source, self.browse_source)
        links = ttk.Frame(right)
        links.pack(fill="x", pady=3)
        self._button(links, "Latest build", self.find_latest).pack(side="left")
        self._button(links, "Build catalog", lambda: webbrowser.open(BUILDS_URL)).pack(side="left", padx=4)
        self.path_field(right, "Official PMTiles CLI (needed for remote sources)", self.cli, self.browse_cli)
        self._button(right, "Get PMTiles CLI", lambda: webbrowser.open(
            "https://github.com/protomaps/go-pmtiles/releases")).pack(anchor="w", pady=(0, 3))
        self.path_field(right, "Output archive (new filename)", self.output, self.browse_output)
        row = ttk.Frame(right)
        row.pack(fill="x", pady=8)
        self.generate = self._button(row, "Generate PMTiles", self.start)
        self.generate.pack(side="left", fill="x", expand=True)
        self.cancel = ttk.Button(row, text="Cancel", command=self.request_cancel, state="disabled")
        self.cancel.pack(side="right", padx=(6, 0))
        self.progress = ttk.Progressbar(right, mode="determinate", maximum=100)
        self.progress.pack(fill="x")
        ttk.Label(right, textvariable=self.status, wraplength=370).pack(anchor="w", pady=6)
        self.log = tk.Text(content, height=6, wrap="word", font=("Consolas", 9), state="disabled")
        self.log.pack(fill="x", pady=(8, 0))
        ttk.Label(content, text="Map data © OpenStreetMap contributors · Protomaps · overview: Natural Earth").pack(anchor="w")

    def path_field(self, parent, label, var, browse):
        ttk.Label(parent, text=label, wraplength=370).pack(anchor="w", pady=(4, 0))
        row = ttk.Frame(parent)
        row.pack(fill="x")
        entry = ttk.Entry(row, textvariable=var, width=32)
        entry.pack(side="left", fill="x", expand=True)
        self.widgets.append(entry)
        self._button(row, "Browse", browse).pack(side="right", padx=(4, 0))

    def browse_source(self):
        value = filedialog.askopenfilename(filetypes=[("PMTiles", "*.pmtiles")])
        if value:
            self.source.set(value)

    def browse_cli(self):
        value = filedialog.askopenfilename(filetypes=[("Executable", "*.exe"), ("Files", "*")])
        if value:
            self.cli.set(value)

    def browse_output(self):
        value = filedialog.asksaveasfilename(defaultextension=".pmtiles", filetypes=[("PMTiles", "*.pmtiles")])
        if value:
            self.output.set(value)

    def region(self):
        return Region(*[float(v.get()) for v in self.bounds], int(self.low.get()), int(self.high.get()))

    def set_region(self, values, fit=True):
        for var, value in zip(self.bounds, values[:4]):
            var.set(f"{value:.7f}")
        self.low.set(str(values[4]))
        self.high.set(str(values[5]))
        if fit:
            self.fit_selection()
        self.update_estimate()

    def selection_changed(self, bounds):
        if self.busy:
            return
        for var, value in zip(self.bounds, bounds):
            # Rounding must not exceed the exact Web Mercator latitude limit.
            rounded = max(-85.0511287, min(85.0511287, value)) if var in (self.bounds[1], self.bounds[3]) else value
            var.set(f"{rounded:.7f}")
        self.update_estimate()

    def fit_selection(self):
        try:
            self.selector.fit(self.region())
        except ValueError as exc:
            messagebox.showerror("Invalid bounds", str(exc))

    def update_estimate(self):
        try:
            region = self.region()
            count = tile_count(region)
            self.selector.region = region
            self.selector.redraw()
            if count > MAX_TILES:
                self.estimate.set(f"{count:,} tiles — reduce zoom or region (limit {MAX_TILES:,}).")
            else:
                self.estimate.set(f"{count:,} tiles · rough raster estimate "
                                  f"{count*4/1024:.1f}–{count*50/1024:.1f} MiB\n"
                                  "Actual archive size depends on content and compression.")
        except (ValueError, tk.TclError):
            self.estimate.set("Enter valid coordinates and zooms.")

    def note(self, value):
        self.log.configure(state="normal")
        self.log.insert("end", str(value) + "\n")
        if int(self.log.index("end-1c").split(".")[0]) > 500:
            self.log.delete("1.0", "101.0")
        self.log.see("end")
        self.log.configure(state="disabled")

    def post(self, kind, value):
        self.events.put((kind, value))

    def background(self, fn):
        if self.busy:
            return
        self.busy = True
        for widget in self.widgets:
            widget.state(["disabled"])

        def work():
            try:
                fn()
            except Cancelled as exc:
                self.post("stage", str(exc))
            except Exception as exc:
                self.post("error", str(exc))
            finally:
                self.post("idle", None)
        threading.Thread(target=work, daemon=True).start()

    def load_outline(self):
        if self.busy:
            return
        self.status.set("Loading Natural Earth country outline…")
        self.background(lambda: self.post("outline", outline_data()))

    def find_latest(self):
        self.status.set("Reading official Protomaps build catalog…")
        self.background(lambda: self.post("source", latest_build()))

    def start(self):
        try:
            region = self.region()
            if tile_count(region) > MAX_TILES:
                raise ValueError("Region exceeds tile limit.")
            source, output, style = self.source.get().strip(), self.output.get().strip(), self.style.get()
            cli = self.cli.get().strip() or None
            if not output:
                raise ValueError("Choose output path.")
        except ValueError as exc:
            messagebox.showerror("Invalid selection", str(exc))
            return
        self.cancel_event = threading.Event()
        self.progress.configure(mode="indeterminate", value=0)
        self.progress.start(12)
        self.cancel.state(["!disabled"])
        self.status.set("Preparing archive…")
        cancel = self.cancel_event

        def work():
            result = create_pack(source, output, region, style, cli, cancel, self.post)
            self.post("done", result)
        self.background(work)

    def request_cancel(self):
        if self.cancel_event:
            self.cancel_event.set()
            self.status.set("Cancelling…")

    def drain(self):
        for _ in range(150):
            try:
                kind, value = self.events.get_nowait()
            except queue.Empty:
                break
            if kind == "stage":
                self.status.set(value)
                self.note(value)
            elif kind == "log":
                self.note(value)
            elif kind == "progress":
                current, total = value
                self.progress.stop()
                self.progress.configure(mode="determinate", value=current/total*100)
                self.status.set(f"Rendering {current:,} / {total:,} tiles…")
            elif kind == "done":
                self.last_output = value
                self.status.set("Pack created and validated.")
                self.progress.configure(mode="determinate", value=100)
                messagebox.showinfo("Pack created", f"Copy this file to Android and import it:\n{value}")
            elif kind == "outline":
                self.selector.shapes = value
                self.selector.redraw()
                self.status.set("Outline ready. Draw a region or use coordinates.")
            elif kind == "source":
                self.source.set(value)
                self.status.set("Source selected. Choose the output and generate.")
            elif kind == "error":
                self.note(value)
                self.status.set("Operation failed. See log.")
                messagebox.showerror("Map pack creator", value)
            elif kind == "idle":
                self.busy = False
                self.cancel_event = None
                self.cancel.state(["disabled"])
                self.progress.stop()
                for widget in self.widgets:
                    widget.state(["!disabled"])
        self.after(100, self.drain)

    def preview(self):
        if self.last_output is None:
            name = filedialog.askopenfilename(filetypes=[("PMTiles", "*.pmtiles")])
            if not name:
                return
            path = Path(name)
        else:
            path = self.last_output
        try:
            with path.open("rb") as file, mmap.mmap(file.fileno(), 0, access=mmap.ACCESS_READ) as mapped:
                reader = Reader(lambda offset, length: mapped[offset:offset+length])
                header = reader.header()
                z = header["max_zoom"]
                x, y = world_xy(header["center_lon_e7"]/1e7, header["center_lat_e7"]/1e7)
                cx, cy = min((1 << z)-1, int(x*(1 << z))), min((1 << z)-1, int(y*(1 << z)))
                image = Image.new("RGB", (768, 768), "#17232b")
                for dx in (-1, 0, 1):
                    for dy in (-1, 0, 1):
                        if not (0 <= cx+dx < 1 << z and 0 <= cy+dy < 1 << z):
                            continue
                        data = reader.get(z, cx+dx, cy+dy)
                        if data:
                            with Image.open(io.BytesIO(data)) as tile:
                                image.paste(tile.convert("RGB").resize((256, 256)), ((dx+1)*256, (dy+1)*256))
            window = tk.Toplevel(self)
            window.title(f"{path.name} · center tiles · zoom {z}")
            image.thumbnail((680, 680))
            photo = ImageTk.PhotoImage(image)
            label = ttk.Label(window, image=photo)
            label.image = photo
            label.pack()
            ttk.Label(window, text="Preview from the local PMTiles archive, no internet used.").pack(pady=4)
        except Exception as exc:
            messagebox.showerror("Preview failed", str(exc))

    def close(self):
        if self.busy:
            messagebox.showinfo("Operation running", "Cancel the pack operation and wait for cleanup before closing.")
            return
        self.destroy()


if __name__ == "__main__":
    App().mainloop()
