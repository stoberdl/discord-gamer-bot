#!/usr/bin/env python3
"""Paints the Overwatch finished-match card as a PNG.

Usage: render_ow_card.py <spec.json> <out.png> <asset-cache-dir> [--offline]

The spec is built by OverwatchCard.java: a title line, a result colour, an optional banner
(main hero's background art) and one row per tracked player per mode with avatar, hero
portraits and the career-delta stats. Every remote image is optional: a failed download draws a
placeholder. Exit 0 = png written, anything else = the bot falls back to the embed.

owner (100000000000000001), 2026-12-11 17:12:16 EST: "can u include hero icons . fk it make it
a rendered image card too with hero and map and whatever else they got"
"""
import hashlib
import io
import json
import os
import sys
import urllib.request

from PIL import Image, ImageDraw, ImageEnhance, ImageFilter, ImageFont

W = 1000
PAD = 28
BANNER_H = 210

BOLD = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
REG = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"

BG = (16, 18, 24)
PANEL = (26, 29, 38)
TILE = (34, 38, 50)
TXT = (232, 234, 240)
DIM = (140, 146, 160)
ROLE = {"tank": (90, 160, 255), "damage": (240, 90, 90), "support": (90, 210, 140)}

OFFLINE = False
CACHE = "/tmp/gamer-bot-ow"
_fonts = {}


def font(size, bold=True):
    key = (size, bold)
    if key not in _fonts:
        try:
            _fonts[key] = ImageFont.truetype(BOLD if bold else REG, size)
        except OSError:
            _fonts[key] = ImageFont.load_default(size)
    return _fonts[key]


def fetch(url):
    """Cached download; None on any failure (offline, 404, timeout, no url)."""
    if not url:
        return None
    path = os.path.join(CACHE, hashlib.sha1(url.encode()).hexdigest() + ".img")
    if os.path.exists(path) and os.path.getsize(path) > 0:
        try:
            return Image.open(path).convert("RGBA")
        except OSError:
            pass
    if OFFLINE:
        return None
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "gamer-bot-card/1.0"})
        with urllib.request.urlopen(req, timeout=8) as r:
            data = r.read()
        img = Image.open(io.BytesIO(data)).convert("RGBA")
        os.makedirs(CACHE, exist_ok=True)
        with open(path, "wb") as f:
            f.write(data)
        return img
    except Exception:
        return None


def rgb(hexstr, default=(250, 166, 26)):
    try:
        h = hexstr.lstrip("#")
        return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))
    except Exception:
        return default


def cover(img, w, h):
    """Scale+crop to fill w x h, biased to the top (faces live up there)."""
    s = max(w / img.width, h / img.height)
    img = img.resize((max(w, int(img.width * s)), max(h, int(img.height * s))), Image.LANCZOS)
    x = (img.width - w) // 2
    y = min((img.height - h) // 4, img.height - h)
    return img.crop((x, y, x + w, y + h))


def paste_rounded(im, img, x, y, s, label="?", ring=None):
    if img is None:
        img = Image.new("RGBA", (s, s), (60, 64, 78, 255))
        ImageDraw.Draw(img).text((s / 2, s / 2), label[:2].upper(), font=font(s // 3),
                                 fill=TXT, anchor="mm")
    i = cover(img.convert("RGBA"), s, s)
    m = Image.new("L", (s, s), 0)
    ImageDraw.Draw(m).rounded_rectangle((0, 0, s - 1, s - 1), s // 6, fill=255)
    im.paste(i, (x, y), m)
    if ring:
        ImageDraw.Draw(im).rounded_rectangle((x - 3, y - 3, x + s + 2, y + s + 2), s // 6 + 3,
                                             outline=ring, width=4)


def banner(spec, color):
    im = Image.new("RGB", (W, BANNER_H), PANEL)
    art = fetch(spec.get("banner_url")) or fetch(spec.get("namecard_url"))
    if art is not None:
        bg = cover(art.convert("RGB"), W, BANNER_H)
        bg = ImageEnhance.Brightness(bg.filter(ImageFilter.GaussianBlur(1))).enhance(0.55)
        im.paste(bg, (0, 0))
    # left fade so the title reads over any art
    fade = Image.new("L", (W, 1))
    for x in range(W):
        fade.putpixel((x, 0), max(0, 220 - x * 220 // (W * 2 // 3)))
    shade = Image.new("RGB", (W, BANNER_H), BG)
    im.paste(shade, (0, 0), fade.resize((W, BANNER_H)))
    dr = ImageDraw.Draw(im)
    dr.rectangle((0, 0, 10, BANNER_H), fill=color)
    dr.text((PAD + 8, 40), spec.get("mode_label", ""), font=font(22), fill=DIM)
    dr.text((PAD + 8, 72), spec.get("result", ""), font=font(56), fill=color)
    dr.text((PAD + 8, 148), spec.get("subtitle", ""), font=font(20, False), fill=TXT)
    return im


def tile_rows(stats):
    return max(1, (min(len(stats), 15) + 4) // 5)


def stat_tiles(dr, stats, x, y, w):
    cols = 5
    gap = 8
    tw = (w - gap * (cols - 1)) // cols
    th = 52
    for i, s in enumerate(stats[:15]):
        cx = x + (i % cols) * (tw + gap)
        cy = y + (i // cols) * (th + gap)
        dr.rounded_rectangle((cx, cy, cx + tw, cy + th), 8, fill=TILE)
        dr.text((cx + 10, cy + 7), s["label"].upper(), font=font(11), fill=DIM)
        dr.text((cx + 10, cy + 23), s["value"], font=font(20), fill=TXT)


def row_height(spec_row):
    tiles = 62 + tile_rows(spec_row.get("stats", [])) * 60 + 30
    left = 132 + 40 + (44 if spec_row.get("rank") else 0) \
        + (22 if spec_row.get("endorsement") else 0) + 10
    return max(tiles, left)


def player_row(spec_row):
    im = Image.new("RGB", (W - 2 * PAD, row_height(spec_row)), PANEL)
    dr = ImageDraw.Draw(im)
    heroes = spec_row.get("heroes", [])
    main_role = heroes[0].get("role", "") if heroes else ""
    rc = ROLE.get(main_role, DIM)
    dr.rectangle((0, 0, 6, im.height), fill=rc)
    # left column: main hero big, extra heroes small, then rank badge + endorsement
    x = 22
    if heroes:
        paste_rounded(im, fetch(heroes[0].get("portrait")), x, 18, 104,
                      heroes[0].get("name", "?"), ring=rc)
        for j, h in enumerate(heroes[1:4]):
            paste_rounded(im, fetch(h.get("portrait")), x + j * 36, 132, 30, h.get("name", "?"))
    else:
        paste_rounded(im, None, x, 18, 104, "?")
    ly = 132 + 40
    rank = spec_row.get("rank")
    if rank:
        icon = fetch(rank.get("icon"))
        if icon is not None:
            icon = icon.copy()
            icon.thumbnail((36, 36), Image.LANCZOS)
            im.paste(icon, (x, ly), icon)
        dr.text((x + 40, ly + 18), rank.get("label", ""), font=font(13), fill=TXT, anchor="lm")
        ly += 44
    if spec_row.get("endorsement"):
        dr.text((x, ly), f"endorse lvl {spec_row['endorsement']}", font=font(13, False),
                fill=DIM)
    tx = 150
    av = fetch(spec_row.get("avatar"))
    if av is not None:
        paste_rounded(im, av, tx, 18, 34)
        name_x = tx + 44
    else:
        name_x = tx
    name = spec_row.get("name", "")
    dr.text((name_x, 20), name, font=font(24), fill=TXT)
    nx = name_x + dr.textlength(name, font=font(24)) + 14
    hero_line = " / ".join((h.get("name", "") + " " + h.get("time", "")).strip()
                           for h in heroes) or "hero unknown"
    dr.text((nx, 27), hero_line, font=font(16, False), fill=rc)
    title = spec_row.get("title", "")
    if title:
        dr.text((nx + dr.textlength(hero_line, font=font(16, False)) + 12, 28),
                f"\u201c{title}\u201d", font=font(14, False), fill=DIM)
    res = spec_row.get("result", "")
    res_col = rgb(spec_row.get("result_color", "#FAA61A"))
    rw = dr.textlength(res, font=font(22))
    dr.rounded_rectangle((im.width - rw - 40, 16, im.width - 16, 50), 8, fill=TILE)
    dr.text((im.width - rw - 28, 20), res, font=font(22), fill=res_col)
    stat_tiles(dr, spec_row.get("stats", []), tx, 62, im.width - tx - 16)
    extra = spec_row.get("extra", "")
    if extra:
        dr.text((tx, im.height - 8), extra, font=font(14, False), fill=DIM, anchor="lb")
    return im


def render(spec):
    color = rgb(spec.get("color", "#FAA61A"))
    rows = [player_row(r) for r in spec.get("rows", [])]
    h = BANNER_H + 16 + sum(r.height + 14 for r in rows) + 40
    im = Image.new("RGB", (W, h), BG)
    im.paste(banner(spec, color), (0, 0))
    y = BANNER_H + 16
    for r in rows:
        im.paste(r, (PAD, y))
        y += r.height + 14
    ImageDraw.Draw(im).text((PAD, h - 28), spec.get("footer", ""), font=font(13, False),
                            fill=DIM)
    return im


def main(argv):
    global OFFLINE, CACHE
    if len(argv) < 3:
        sys.exit("usage: render_ow_card.py <spec.json> <out.png> [cache-dir] [--offline]")
    OFFLINE = "--offline" in argv
    args = [a for a in argv[1:] if a != "--offline"]
    if len(args) >= 3:
        CACHE = args[2]
    with open(args[0], encoding="utf-8") as f:
        spec = json.load(f)
    render(spec).save(args[1], "PNG", optimize=True)


if __name__ == "__main__":
    main(sys.argv)
