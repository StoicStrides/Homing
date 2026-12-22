#!/usr/bin/env python3
"""
Builds the map label fonts (MapLibre "glyph" files) from a local font file, so the app
never has to fetch fonts from the internet.

Each output file holds 256 characters as signed distance fields (SDF): small greyscale
images where 192 marks the glyph's edge, letting labels stay sharp at any size.

Usage: python3 tools/make_glyphs.py FONT_FILE FONTSTACK_NAME OUTPUT_DIR
"""
import os
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFont
from scipy import ndimage

SIZE = 24          # MapLibre's glyph em size
BUFFER = 3         # padding around each glyph, in pixels
RADIUS = 8         # SDF radius, as used by MapLibre's own tools
CUTOFF = 0.25      # puts the glyph edge at 192
SCALE = 4          # render larger, then measure distances at that resolution, for smoother edges
RANGES = [(0, 255), (256, 511), (512, 767), (768, 1023), (1024, 1279), (8192, 8447)]


def varint(n):
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        if n:
            out.append(b | 0x80)
        else:
            out.append(b)
            return bytes(out)


def field_varint(num, value):
    return varint((num << 3) | 0) + varint(value)


def field_sint(num, value):
    return field_varint(num, (value << 1) ^ (value >> 31))


def field_bytes(num, data):
    return varint((num << 3) | 2) + varint(len(data)) + data


def sdf_glyph(font_big, ascender, char):
    """Returns (bitmap bytes, width, height, left, top, advance) for one character, or None if absent."""
    advance = round(font_big.getlength(char) / SCALE)
    bbox = font_big.getbbox(char, anchor="ls")  # relative to the baseline, y up is negative
    if bbox is None or bbox[2] <= bbox[0] or bbox[3] <= bbox[1]:
        return b"", 0, 0, 0, 0, advance  # whitespace: advance only

    x0, y0, x1, y1 = bbox
    left = int(np.floor(x0 / SCALE))
    right = int(np.ceil(x1 / SCALE))
    top_px = int(np.floor(y0 / SCALE))      # negative: above the baseline
    bottom_px = int(np.ceil(y1 / SCALE))
    width, height = right - left, bottom_px - top_px

    pad = BUFFER * SCALE
    canvas_w = (width + 2 * BUFFER) * SCALE
    canvas_h = (height + 2 * BUFFER) * SCALE
    img = Image.new("L", (canvas_w, canvas_h), 0)
    ImageDraw.Draw(img).text((pad - left * SCALE, pad - top_px * SCALE), char, font=font_big, fill=255, anchor="ls")
    inside = np.asarray(img) >= 128

    dist_out = ndimage.distance_transform_edt(~inside)
    dist_in = ndimage.distance_transform_edt(inside)
    signed = (dist_out - dist_in) / SCALE  # positive outside the glyph, in output pixels

    # Sample at the centre of each output pixel.
    centre = signed[SCALE // 2::SCALE, SCALE // 2::SCALE][: height + 2 * BUFFER, : width + 2 * BUFFER]
    values = np.clip(np.round(255 - 255 * (centre / RADIUS + CUTOFF)), 0, 255).astype(np.uint8)

    top = -top_px - ascender  # MapLibre measures from the font's ascender line
    return values.tobytes(), width, height, left, top, advance


def build_range(font_path, name, start, end):
    font_big = ImageFont.truetype(font_path, SIZE * SCALE)
    ascender = round(font_big.getmetrics()[0] / SCALE)
    cmap = set()
    try:
        from fontTools.ttLib import TTFont  # optional: limits output to characters the font has
        cmap = set(TTFont(font_path).getBestCmap().keys())
    except Exception:
        cmap = None

    glyphs = b""
    for code in range(start, end + 1):
        if cmap is not None and code not in cmap:
            continue
        char = chr(code)
        if cmap is None and font_big.getmask(char).getbbox() is None and not char.isspace():
            continue
        bitmap, w, h, left, top, adv = sdf_glyph(font_big, ascender, char)
        g = field_varint(1, code)
        if bitmap:
            g += field_bytes(2, bitmap)
        g += field_varint(3, w) + field_varint(4, h) + field_sint(5, left) + field_sint(6, top) + field_varint(7, adv)
        glyphs += field_bytes(3, g)
    stack = field_bytes(1, name.encode()) + field_bytes(2, f"{start}-{end}".encode()) + glyphs
    return field_bytes(1, stack)


def main():
    font_path, name, out_dir = sys.argv[1:4]
    target = os.path.join(out_dir, name)
    os.makedirs(target, exist_ok=True)
    for start, end in RANGES:
        data = build_range(font_path, name, start, end)
        with open(os.path.join(target, f"{start}-{end}.pbf"), "wb") as f:
            f.write(data)
        print(f"{name} {start}-{end}: {len(data) // 1024} KB")


if __name__ == "__main__":
    main()
