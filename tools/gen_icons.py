#!/usr/bin/env python3
"""
Generates every launcher / splash bitmap for the app from the single brand source
image in tools/branding/source-icon.png (the 180x180 arena.ai mark).

Pure Python on purpose: no Pillow / ImageMagick needed on the build machine.

    python3 tools/gen_icons.py
"""

import os
import struct
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
RES = os.path.join(ROOT, "app", "src", "main", "res")
SOURCE = os.path.join(HERE, "branding", "source-icon.png")

# Brand palette taken from the source artwork.
GLYPH_RGB = (46, 42, 40)
GLYPH_LUMINANCE_MIN = 46.0


def read_png(path):
    data = open(path, "rb").read()
    assert data[:8] == b"\x89PNG\r\n\x1a\n", "not a PNG: " + path
    pos = 8
    idat = b""
    width = height = depth = color_type = None
    while pos < len(data):
        (length,) = struct.unpack(">I", data[pos:pos + 4])
        chunk = data[pos + 4:pos + 8]
        body = data[pos + 8:pos + 8 + length]
        pos += 12 + length
        if chunk == b"IHDR":
            width, height, depth, color_type = struct.unpack(">IIBB", body[:10])
        elif chunk == b"IDAT":
            idat += body
        elif chunk == b"IEND":
            break
    assert depth == 8, "only 8-bit PNGs supported"
    channels = {0: 1, 2: 3, 4: 2, 6: 4}[color_type]
    raw = zlib.decompress(idat)
    stride = width * channels
    pixels = bytearray()
    previous = bytearray(stride)
    offset = 0
    for _ in range(height):
        filter_type = raw[offset]
        offset += 1
        line = bytearray(raw[offset:offset + stride])
        offset += stride
        if filter_type == 1:
            for i in range(channels, stride):
                line[i] = (line[i] + line[i - channels]) & 0xFF
        elif filter_type == 2:
            for i in range(stride):
                line[i] = (line[i] + previous[i]) & 0xFF
        elif filter_type == 3:
            for i in range(stride):
                left = line[i - channels] if i >= channels else 0
                line[i] = (line[i] + ((left + previous[i]) >> 1)) & 0xFF
        elif filter_type == 4:
            for i in range(stride):
                left = line[i - channels] if i >= channels else 0
                up = previous[i]
                up_left = previous[i - channels] if i >= channels else 0
                p = left + up - up_left
                pa, pb, pc = abs(p - left), abs(p - up), abs(p - up_left)
                predictor = left if (pa <= pb and pa <= pc) else (up if pb <= pc else up_left)
                line[i] = (line[i] + predictor) & 0xFF
        pixels += line
        previous = line
    return width, height, channels, pixels


def write_png(path, width, height, rgba):
    raw = bytearray()
    stride = width * 4
    for y in range(height):
        raw.append(0)
        raw += rgba[y * stride:(y + 1) * stride]
    def chunk(tag, payload):
        return (struct.pack(">I", len(payload)) + tag + payload +
                struct.pack(">I", zlib.crc32(tag + payload) & 0xFFFFFFFF))
    png = (b"\x89PNG\r\n\x1a\n" +
           chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)) +
           chunk(b"IDAT", zlib.compress(bytes(raw), 9)) +
           chunk(b"IEND", b""))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    open(path, "wb").write(png)


def build_mask():
    """Alpha mask of the glyph (1.0 = ink, 0.0 = paper)."""
    width, height, channels, pixels = read_png(SOURCE)
    mask = [[0.0] * width for _ in range(height)]
    for y in range(height):
        for x in range(width):
            i = (y * width + x) * channels
            if channels >= 3:
                r, g, b = pixels[i], pixels[i + 1], pixels[i + 2]
                luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b
            else:
                luminance = float(pixels[i])
            alpha = (255.0 - luminance) / (255.0 - GLYPH_LUMINANCE_MIN)
            mask[y][x] = min(1.0, max(0.0, alpha))
    return width, height, mask


def glyph_bounds(mask):
    height = len(mask)
    width = len(mask[0])
    xs = [x for y in range(height) for x in range(width) if mask[y][x] > 0.5]
    ys = [y for y in range(height) for x in range(width) if mask[y][x] > 0.5]
    return min(xs), min(ys), max(xs), max(ys)


def sample(mask, x, y):
    height = len(mask)
    width = len(mask[0])
    if x < 0 or y < 0 or x >= width - 1 or y >= height - 1:
        return 0.0
    x0, y0 = int(x), int(y)
    fx, fy = x - x0, y - y0
    top = mask[y0][x0] * (1 - fx) + mask[y0][x0 + 1] * fx
    bottom = mask[y0 + 1][x0] * (1 - fx) + mask[y0 + 1][x0 + 1] * fx
    return top * (1 - fy) + bottom * fy


def render(canvas, glyph_fraction, background=None, ink=GLYPH_RGB):
    """Renders the glyph centred on a square canvas. background=None -> transparent."""
    width, height, mask = build_mask()
    x0, y0, x1, y1 = glyph_bounds(mask)
    glyph_w = (x1 - x0) + 1
    glyph_h = (y1 - y0) + 1
    target = canvas * glyph_fraction
    scale = target / max(glyph_w, glyph_h)
    offset_x = (canvas - glyph_w * scale) / 2.0
    offset_y = (canvas - glyph_h * scale) / 2.0

    out = bytearray(canvas * canvas * 4)
    for y in range(canvas):
        sy = (y + 0.5 - offset_y) / scale + y0 - 0.5
        for x in range(canvas):
            sx = (x + 0.5 - offset_x) / scale + x0 - 0.5
            a = sample(mask, sx, sy)
            i = (y * canvas + x) * 4
            if background is None:
                out[i] = ink[0]
                out[i + 1] = ink[1]
                out[i + 2] = ink[2]
                out[i + 3] = int(round(a * 255))
            else:
                out[i] = int(round(ink[0] * a + background[0] * (1 - a)))
                out[i + 1] = int(round(ink[1] * a + background[1] * (1 - a)))
                out[i + 2] = int(round(ink[2] * a + background[2] * (1 - a)))
                out[i + 3] = 255
    return out


def main():
    white = (255, 255, 255)

    # Classic (API < 26) launcher bitmaps: brand mark on its paper-coloured square.
    for folder, size in {
        "mipmap-mdpi": 48,
        "mipmap-hdpi": 72,
        "mipmap-xhdpi": 96,
        "mipmap-xxhdpi": 144,
        "mipmap-xxxhdpi": 192,
    }.items():
        write_png(os.path.join(RES, folder, "ic_launcher.png"), size, size,
                  render(size, 0.68, background=white))

    # Adaptive icon foreground: 108dp canvas, glyph inside the 72dp safe zone.
    write_png(os.path.join(RES, "drawable-nodpi", "ic_launcher_foreground.png"), 432, 432,
              render(432, 0.58))

    # Themed icon (Android 13+): the launcher tints the alpha channel itself.
    write_png(os.path.join(RES, "drawable-nodpi", "ic_launcher_monochrome.png"), 432, 432,
              render(432, 0.58, ink=(255, 255, 255)))

    # Android 12+ splash mark.
    write_png(os.path.join(RES, "drawable-nodpi", "splash_icon.png"), 288, 288,
              render(288, 0.62))

    print("icons written to", RES)


if __name__ == "__main__":
    main()