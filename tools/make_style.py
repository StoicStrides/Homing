#!/usr/bin/env python3
"""
Writes Homing's map style (app/src/main/assets/map/style.json) for Protomaps v4 tiles.

Dark and muted, so the pink markers stand out. Everything is local: the map tiles come from
the PMTiles file on the phone ({{MAP_URL}} is filled in at runtime) and the label fonts from
the app's own assets. There are no web addresses anywhere in the style.
"""
import json
import os

BG = "#0D0C11"
EARTH = "#131118"
PARK = "#141A17"
WOOD = "#131917"
WATER = "#0E1420"
WATER_LINE = "#122033"
BUILDING = "#1B1921"
PATH = "#211E27"
MINOR = "#27232F"
MAJOR = "#342D3E"
HIGHWAY = "#4A2D45"
RAIL = "#2C2833"
BORDER = "#3D3647"
LABEL = "#9A93A6"
LABEL_STRONG = "#D6CFDD"
LABEL_WATER = "#4C6080"
HALO = BG
REGULAR = ["Inter-Regular"]
MEDIUM = ["Inter-Medium"]


def width(*stops):
    """Line width that grows smoothly with zoom: width(z1, w1, z2, w2, ...)."""
    return ["interpolate", ["exponential", 1.6], ["zoom"], *stops]


def road(kind, colour, stops, minzoom):
    return {
        "id": f"roads-{kind}", "type": "line", "source": "map", "source-layer": "roads", "minzoom": minzoom,
        "filter": ["==", ["get", "kind"], kind],
        "layout": {"line-cap": "round", "line-join": "round"},
        "paint": {"line-color": colour, "line-width": width(*stops)},
    }


layers = [
    {"id": "background", "type": "background", "paint": {"background-color": BG}},
    {"id": "earth", "type": "fill", "source": "map", "source-layer": "earth", "paint": {"fill-color": EARTH}},
    {
        "id": "landcover-wood", "type": "fill", "source": "map", "source-layer": "landcover",
        "filter": ["in", ["get", "kind"], ["literal", ["forest", "wood"]]],
        "paint": {"fill-color": WOOD},
    },
    {
        "id": "landuse-park", "type": "fill", "source": "map", "source-layer": "landuse",
        "filter": ["in", ["get", "kind"], ["literal", [
            "park", "garden", "nature_reserve", "national_park", "forest", "wood", "golf_course",
            "cemetery", "grass", "village_green", "recreation_ground", "playground", "pitch",
        ]]],
        "paint": {"fill-color": PARK},
    },
    {
        "id": "water", "type": "fill", "source": "map", "source-layer": "water",
        "filter": ["==", ["geometry-type"], "Polygon"],
        "paint": {"fill-color": WATER},
    },
    {
        "id": "water-lines", "type": "line", "source": "map", "source-layer": "water", "minzoom": 11,
        "filter": ["==", ["geometry-type"], "LineString"],
        "paint": {"line-color": WATER_LINE, "line-width": width(11, 0.5, 16, 3)},
    },
    {
        "id": "buildings", "type": "fill", "source": "map", "source-layer": "buildings", "minzoom": 14,
        "paint": {"fill-color": BUILDING, "fill-opacity": ["interpolate", ["linear"], ["zoom"], 14, 0, 15, 1]},
    },
    {
        "id": "boundaries", "type": "line", "source": "map", "source-layer": "boundaries",
        "filter": ["<=", ["coalesce", ["get", "kind_detail"], 2], 4],
        "paint": {"line-color": BORDER, "line-width": 1, "line-dasharray": [3, 2]},
    },
    {
        "id": "roads-rail", "type": "line", "source": "map", "source-layer": "roads", "minzoom": 12,
        "filter": ["==", ["get", "kind"], "rail"],
        "paint": {"line-color": RAIL, "line-width": width(12, 0.5, 18, 2), "line-dasharray": [4, 3]},
    },
    road("path", PATH, (14, 0.5, 18, 2.5), 14),
    road("other", PATH, (13, 0.5, 18, 4), 13),
    road("minor_road", MINOR, (12, 0.5, 18, 12), 12),
    road("major_road", MAJOR, (8, 0.5, 18, 18), 7),
    road("highway", HIGHWAY, (5, 0.6, 18, 22), 5),
    {
        "id": "labels-roads", "type": "symbol", "source": "map", "source-layer": "roads", "minzoom": 14,
        "filter": ["in", ["get", "kind"], ["literal", ["minor_road", "major_road", "highway"]]],
        "layout": {
            "symbol-placement": "line", "text-field": ["get", "name"], "text-font": REGULAR,
            "text-size": ["interpolate", ["linear"], ["zoom"], 14, 10, 18, 13],
        },
        "paint": {"text-color": LABEL, "text-halo-color": HALO, "text-halo-width": 1.5},
    },
    {
        "id": "labels-water", "type": "symbol", "source": "map", "source-layer": "water", "minzoom": 9,
        "filter": ["has", "name"],
        "layout": {
            "symbol-placement": ["case", ["==", ["geometry-type"], "LineString"], "line", "point"],
            "text-field": ["get", "name"], "text-font": REGULAR, "text-size": 11, "text-letter-spacing": 0.05,
        },
        "paint": {"text-color": LABEL_WATER, "text-halo-color": HALO, "text-halo-width": 1},
    },
    {
        "id": "labels-neighbourhoods", "type": "symbol", "source": "map", "source-layer": "places", "minzoom": 12,
        "filter": ["in", ["get", "kind"], ["literal", ["neighbourhood", "macrohood"]]],
        "layout": {
            "text-field": ["get", "name"], "text-font": MEDIUM, "text-size": 11,
            "text-transform": "uppercase", "text-letter-spacing": 0.12, "text-max-width": 8,
        },
        "paint": {"text-color": LABEL, "text-halo-color": HALO, "text-halo-width": 1.5},
    },
    {
        "id": "labels-places", "type": "symbol", "source": "map", "source-layer": "places",
        "filter": ["all", ["==", ["get", "kind"], "locality"], ["<=", ["coalesce", ["get", "min_zoom"], 0], ["+", ["zoom"], 1]]],
        "layout": {
            "text-field": ["get", "name"], "text-font": MEDIUM, "text-max-width": 8,
            "text-size": ["match", ["get", "kind_detail"], "city", 16, "town", 14, "village", 12, 11],
            "symbol-sort-key": ["coalesce", ["get", "min_zoom"], 20],
        },
        "paint": {"text-color": LABEL_STRONG, "text-halo-color": HALO, "text-halo-width": 1.5},
    },
    {
        "id": "labels-regions", "type": "symbol", "source": "map", "source-layer": "places", "maxzoom": 8,
        "filter": ["in", ["get", "kind"], ["literal", ["country", "region"]]],
        "layout": {
            "text-field": ["get", "name"], "text-font": MEDIUM, "text-size": 12,
            "text-transform": "uppercase", "text-letter-spacing": 0.2,
        },
        "paint": {"text-color": LABEL, "text-halo-color": HALO, "text-halo-width": 1.5},
    },
]

style = {
    "version": 8,
    "name": "Homing dark",
    "glyphs": "asset://map/glyphs/{fontstack}/{range}.pbf",
    "sources": {
        "map": {
            "type": "vector",
            "url": "{{MAP_URL}}",
            "attribution": "© OpenStreetMap contributors · Protomaps",
        },
    },
    "layers": layers,
}

out = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "map", "style.json")
with open(out, "w") as f:
    json.dump(style, f, indent=1)
print(f"Wrote {os.path.normpath(out)} with {len(layers)} layers")
