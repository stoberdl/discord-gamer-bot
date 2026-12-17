#!/usr/bin/env python3
"""Paints the League post-match card as an animated GIF (only the impact scores move).

Usage: render_match_card.py <spec.json> <out.gif> <asset-cache-dir> [--offline]

The spec is built by MatchImage.java. Score colours, glows, the gold sparkle (90-95) and the
pearlescent shimmer (96+) mirror scripts/gen_ai_score_emojis.py so the card matches the ai_N
emojis. Every remote asset (champion icons, splash, minimap) is optional: a failed download
draws a placeholder instead of failing the card. Exit 0 = gif written, anything else = the bot
falls back to the embed card.
"""
import colorsys
import io
import json
import math
import os
import random
import re
import sys
import time
import urllib.request

from PIL import Image, ImageChops, ImageDraw, ImageEnhance, ImageFilter, ImageFont, ImageOps

W = 1122
FRAMES = 14
FRAME_MS = 120
MAX_BYTES = 9_500_000  # Discord's 10 MB bot upload cap, with headroom

BOLD = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
REG = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
LATO = "/usr/share/fonts/truetype/lato/Lato-"
FACES = {True: [LATO + "Bold.ttf", BOLD], "heavy": [LATO + "Heavy.ttf", BOLD], False: [LATO + "Regular.ttf", REG],
         "black": [LATO + "Black.ttf", BOLD], "italic": [LATO + "Italic.ttf", REG],
         "sym": [REG]}

BG = (6, 20, 32)
PANEL = (22, 25, 33, 150)  # translucent: the minimap background shows through
LINE = (44, 48, 60)
TXT = (232, 234, 240)
BODY = (200, 204, 214)
DIM = (140, 146, 160)
BLUE = (70, 140, 255)
RED = (235, 70, 70)
GREEN = (80, 200, 120)
# one highlight colour per tracked player: their row, death dots and coaching badges
TRACK = [(255, 206, 64), (255, 140, 60), (255, 110, 190), (80, 225, 225), (170, 255, 90)]

# same tiers as gen_ai_score_emojis.py: (floor, fill, glow RGBA)
TIERS = [
    (0, (232, 64, 58), (90, 12, 10, 190)),
    (20, (158, 158, 158), (40, 40, 40, 190)),
    (40, (72, 199, 116), (10, 70, 30, 190)),
    (60, (66, 135, 245), (10, 30, 90, 190)),
    (75, (170, 84, 255), (55, 15, 95, 190)),
]
GOLD_MIN = 90
SHINY_MIN = 96

OFFLINE = False
CACHE = "/tmp/gamer-bot-ddragon"
_fonts = {}


def font(size, bold=True):
    """bold: True / False / "black" / "italic" / "sym" (DejaVu, for glyphs Lato lacks)."""
    key = (size, bold)
    if key not in _fonts:
        for path in FACES[bold]:
            try:
                _fonts[key] = ImageFont.truetype(path, size)
                break
            except OSError:
                continue
        else:
            _fonts[key] = ImageFont.load_default(size)
    return _fonts[key]


# ── assets ──────────────────────────────────────────────────────────────────

NET_TIMEOUT_S = 8
NET_BUDGET_S = 60
_net = {"dead": False, "spent": 0.0}


def net_ok():
    return not OFFLINE and not _net["dead"] and _net["spent"] < NET_BUDGET_S


def net_open(req):
    """urlopen with the shared budget; a timeout marks the network dead for this render."""
    t0 = time.monotonic()
    try:
        return urllib.request.urlopen(req, timeout=min(NET_TIMEOUT_S,
                                                       NET_BUDGET_S - _net["spent"]))
    except Exception as e:
        if isinstance(e, TimeoutError) or isinstance(getattr(e, "reason", None), TimeoutError):
            _net["dead"] = True
        raise
    finally:
        _net["spent"] += time.monotonic() - t0


def fetch(url, name):
    """Cached download; None on any failure (offline, 404, timeout, budget spent)."""
    path = os.path.join(CACHE, name)
    if os.path.exists(path) and os.path.getsize(path) > 0:
        try:
            return Image.open(path).convert("RGBA")
        except OSError:
            pass
    if not net_ok():
        return None
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "gamer-bot-card/1.0"})
        with net_open(req) as r:
            data = r.read()
        img = Image.open(io.BytesIO(data)).convert("RGBA")
        os.makedirs(CACHE, exist_ok=True)
        with open(path, "wb") as f:
            f.write(data)
        return img
    except Exception:
        return None


_versions = {}


def ddragon_versions(game_version):
    """Candidate ddragon versions: the game's own patch first, then the latest."""
    if game_version in _versions:
        return _versions[game_version]
    out = []
    parts = (game_version or "").split(".")
    if len(parts) >= 2:
        out.append(f"{parts[0]}.{parts[1]}.1")
    if net_ok():
        try:
            with net_open("https://ddragon.leagueoflegends.com/api/versions.json") as r:
                latest = json.load(r)[0]
            if latest not in out:
                out.append(latest)
        except Exception:
            pass
    _versions[game_version] = out
    return out


def champ_icon(champ, version):
    for v in ddragon_versions(version):
        for c in dict.fromkeys([champ, champ[:1].upper() + champ[1:].lower()]):
            img = fetch(f"https://ddragon.leagueoflegends.com/cdn/{v}/img/champion/{c}.png",
                        f"icon_{v}_{c}.png")
            if img:
                return img
    return None


def splash(champ):
    for c in dict.fromkeys([champ, champ[:1].upper() + champ[1:].lower()]):
        img = fetch(f"https://ddragon.leagueoflegends.com/cdn/img/champion/splash/{c}_0.jpg",
                    f"splash_{c}.jpg")
        if img:
            return img
    return None


def minimap():
    return (fetch("https://raw.communitydragon.org/latest/game/assets/maps/info/map11/"
                  "2dlevelminimap_base_baron1.png", "map11_cdragon.png")
            or fetch("https://ddragon.leagueoflegends.com/cdn/6.8.1/img/map/map11.png",
                     "map11_ddragon.png"))


_item_data = {}


def item_data(version):
    """ddragon item.json for the game's patch (or latest), cached; {} when unavailable."""
    if version in _item_data:
        return _item_data[version]
    data = {}
    for v in ddragon_versions(version):
        path = os.path.join(CACHE, f"items_{v}.json")
        try:
            if os.path.exists(path) and os.path.getsize(path) > 0:
                with open(path, encoding="utf-8") as fh:
                    data = json.load(fh)["data"]
            elif net_ok():
                url = f"https://ddragon.leagueoflegends.com/cdn/{v}/data/en_US/item.json"
                req = urllib.request.Request(url, headers={"User-Agent": "gamer-bot-card/1.0"})
                with net_open(req) as r:
                    raw = r.read()
                data = json.loads(raw)["data"]
                os.makedirs(CACHE, exist_ok=True)
                with open(path, "wb") as fh:
                    fh.write(raw)
        except Exception:
            data = {}
        if data:
            break
    _item_data[version] = data
    return data


def is_legendary(item):
    """Finished non-boot item: builds into nothing, 2000g+ (Muramana-style upgrades count)."""
    if not item:
        return False
    gold = item.get("gold", {})
    tags = item.get("tags", [])
    return (not item.get("into") and gold.get("total", 0) >= 2000
            and "Boots" not in tags and "Consumable" not in tags and "Trinket" not in tags)


_item_icons = {}


def item_icon(item_id, version):
    # Memoised per render, misses included: a slow or dead ddragon used to cost 8 s per slot,
    # up to 60 slots, and blow the Java timeout (12-13 code review).
    key = (item_id, version)
    if key in _item_icons:
        return _item_icons[key]
    img = None
    for v in ddragon_versions(version):
        img = fetch(f"https://ddragon.leagueoflegends.com/cdn/{v}/img/item/{item_id}.png",
                    f"item_{v}_{item_id}.png")
        if img:
            break
    _item_icons[key] = img
    return img


# ── drawing helpers ─────────────────────────────────────────────────────────

def wrap(dr, text, f, width):
    lines, line = [], ""
    for word in text.split():
        t = (line + " " + word).strip()
        if dr.textlength(t, font=f) <= width or not line:
            line = t
        else:
            lines.append(line)
            line = word
    if line:
        lines.append(line)
    return lines or [""]


def paste_icon(im, img, label, x, y, s, ring=None, radius=None, ring_w=3):
    if img is None:
        img = Image.new("RGBA", (s, s), (60, 64, 78, 255))
        ImageDraw.Draw(img).text((s / 2, s / 2), (label or "?")[:2], font=font(s // 3),
                                 fill=TXT, anchor="mm")
    i = img.convert("RGB").resize((s, s), Image.LANCZOS)
    m = Image.new("L", (s, s), 0)
    rad = s // 5 if radius is None else radius
    ImageDraw.Draw(m).rounded_rectangle((0, 0, s - 1, s - 1), rad, fill=255)
    im.paste(i, (x, y), m)
    if ring:
        ImageDraw.Draw(im).rounded_rectangle((x - 2, y - 2, x + s + 1, y + s + 1), rad + 2,
                                             outline=ring, width=ring_w)


def badge(dr, x, y, n, col):
    dr.ellipse((x, y, x + 20, y + 20), fill=col)
    dr.text((x + 10, y + 10), str(n), font=font(12), fill=(20, 20, 20), anchor="mm")


# ── score styling (mirrors gen_ai_score_emojis.py) ──────────────────────────

def tier(score):
    fill, glow = TIERS[0][1], TIERS[0][2]
    for floor, f, g in TIERS:
        if score >= floor:
            fill, glow = f, g
    return fill, glow


def score_style(score, t):
    """(fill RGB, glow RGBA, sparkles?) for animation phase t in [0, 1)."""
    if score >= SHINY_MIN:
        hue = (0.75 + 0.25 * math.sin(2 * math.pi * t)) % 1.0
        return tuple(int(c * 255) for c in colorsys.hsv_to_rgb(hue, 0.45, 1.0)), \
            (40, 20, 80, 190), True
    if score >= GOLD_MIN:
        pulse = 0.85 + 0.15 * math.sin(2 * math.pi * t)
        return (int(255 * pulse), int(200 * pulse), int(40 * pulse)), (110, 75, 5, 190), True
    fill, glow = tier(score)
    return fill, glow, False


def draw_score(base, x, y, score, size, t, idx):
    """Emoji-style number (fill over a dark offset glow) plus a soft pulsing halo."""
    fill, glow, sparkle = score_style(score, t)
    f = font(size)
    txt = str(score)
    pad = size
    box = (int(x - size * 1.2 - pad), int(y - size * 0.7 - pad),
           int(x + size * 1.2 + pad), int(y + size * 0.7 + pad))
    w, h = box[2] - box[0], box[3] - box[1]
    cx, cy = x - box[0], y - box[1]
    a = 0.5 + 0.5 * math.sin(2 * math.pi * t + idx * 0.7)

    halo = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    ImageDraw.Draw(halo).text((cx, cy), txt, font=f, fill=(*fill, int(70 + 110 * a)),
                              anchor="mm", stroke_width=max(2, size // 9),
                              stroke_fill=(*fill, int(50 + 90 * a)))
    halo = halo.filter(ImageFilter.GaussianBlur(max(4, size // 7)))

    layer = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    step = max(1, size // 32)
    for dx in range(-2 * step, 2 * step + 1, step):
        for dy in range(-2 * step, 2 * step + 1, step):
            d.text((cx + dx, cy + dy), txt, font=f, fill=glow, anchor="mm")
    d.text((cx, cy), txt, font=f, fill=(*fill, 255), anchor="mm")
    if sparkle:
        rnd = random.Random(score * 31 + idx)
        tb = d.textbbox((cx, cy), txt, font=f, anchor="mm")
        for _ in range(6 if size < 40 else 10):
            sx = rnd.uniform(tb[0] - 4, tb[2] + 4)
            sy = rnd.uniform(tb[1] - 4, tb[3] + 4)
            sa = max(0.0, math.sin(2 * math.pi * t + rnd.uniform(0, 2 * math.pi)))
            if sa < 0.25:
                continue
            ln = (2 + 4 * sa) * size / 64
            col = (255, 255, 255, int(255 * sa))
            d.line((sx - ln, sy, sx + ln, sy), fill=col, width=2)
            d.line((sx, sy - ln, sx, sy + ln), fill=col, width=2)

    region = base.crop(box).convert("RGBA")
    region = Image.alpha_composite(region, halo)
    region = Image.alpha_composite(region, layer)
    base.paste(region.convert("RGB"), box[:2])
    return box


GOLD = (240, 196, 64)
SECTION_COLORS = [(120, 170, 255), RED, (190, 140, 255), GREEN, (255, 170, 80)]
NAVY = (9, 21, 35, 214)
EDGE = (56, 78, 106)
SOFT = (205, 213, 224)
FA = "/usr/share/fonts/truetype/font-awesome/fontawesome-webfont.ttf"
ICONS = {"gold": "", "xp": "", "objectives": "", "draft": "",
         "players": ""}


def icon(dr, key, x, y, size=22, fill=GOLD):
    """Gold tile/heading glyph centred on (x, y): Font Awesome, DejaVu for sword and skull."""
    if key == "cs":
        dr.text((x, y), "⚔", font=font(size, "sym"), fill=fill, anchor="mm")
    elif key == "death":
        dr.text((x, y), "☠", font=font(size + 2, "sym"), fill=fill, anchor="mm")
    else:
        try:
            f = _fonts.setdefault(("fa", size), ImageFont.truetype(FA, size))
            dr.text((x, y), ICONS[key], font=f, fill=fill, anchor="mm")
        except OSError:
            dr.ellipse((x - 6, y - 6, x + 6, y + 6), fill=fill)


def tile_icon(label):
    low = label.lower()
    for word, key in (("gold", "gold"), ("cs", "cs"), ("xp", "xp"), ("death", "death"),
                      ("objective", "objectives")):
        if word in low:
            return key
    return None


def player_color(spec, pid):
    ids = spec.get("tracked", [])
    return TRACK[ids.index(pid) % len(TRACK)] if pid in ids else None


def dots(s):
    return (s or "").replace("  ·  ", " • ").replace(" · ", " • ")


HEADER_H = 185


def draw_header(im, dr, spec, p, y, col):
    hh = HEADER_H
    sp = splash(p.get("champion", "")) if p.get("champion") else None
    if sp:
        sp = sp.convert("RGB")
        sp = sp.resize((W, int(sp.height * W / sp.width)))
        top = int(sp.height * 0.2)
        band = ImageEnhance.Brightness(sp.crop((0, top, W, top + hh))).enhance(1.0)
        im.paste(band, (0, y))
        veil = Image.new("L", (W, hh))
        vd = veil.load()
        for gx in range(W):  # dark behind the text on the left, open over the art
            a = 215 - 185 * min(1, max(0, (gx - 300) / 300))
            for gy in range(hh):
                b = max(0, (gy - hh * 0.62) / (hh * 0.38)) * 255
                vd[gx, gy] = int(max(a, b))
        im.paste(Image.new("RGB", (W, hh), BG), (0, y), veil)
    win = p.get("win")
    res_col = GREEN if win else RED
    dr.rectangle((0, y, 7, y + hh), fill=res_col)
    paste_icon(im, champ_icon(p.get("champion", ""), spec.get("version")) if p.get("champion")
               else None, p.get("champName"), 806, y + 50, 116, ring=col, radius=14)
    tx, ty = 38, y + 26
    head = "WIN" if win else "LOSS"
    if p.get("lp"):
        head += " • " + p["lp"]
    dr.text((tx, ty), head, font=font(23, "heavy"), fill=res_col, anchor="lm")
    tx += dr.textlength(head, font=font(23, "heavy"))
    rest = []
    if spec.get("queue") and spec["queue"] != "Ranked Solo/Duo":
        rest.append(spec["queue"])
    rest += [spec.get("length", ""), spec.get("when", "")]
    if spec.get("lobbyAvg"):
        rest.append("Lobby " + spec["lobbyAvg"])
    for part in (r for r in rest if r):
        dr.line((tx + 18, ty - 11, tx + 18, ty + 11), fill=(120, 136, 158), width=2)
        tx += 36
        dr.text((tx, ty), part, font=font(19, False), fill=TXT, anchor="lm")
        tx += dr.textlength(part, font=font(19, False))
    dr.text((38, y + 78), p.get("name", "?")[:20], font=font(54, "black"), fill=TXT,
            anchor="lm")
    sub = " • ".join(x for x in [p.get("champName"), p.get("role"), p.get("rank")] if x)
    dr.text((39, y + 118), sub, font=font(21, False), fill=SOFT, anchor="lm")
    if p.get("kda"):
        kf = font(36, "black")
        dr.text((38, y + 155), p["kda"], font=kf, fill=TXT, anchor="lm")
        kx = 38 + dr.textlength(p["kda"], font=kf) + 28
        dr.line((kx, y + 140, kx, y + 170), fill=(120, 136, 158), width=2)
        dr.text((kx + 22, y + 156), dots(p.get("stats", "")), font=font(20, False), fill=SOFT,
                anchor="lm")
    scores = []
    if "score" in p:
        bx, cx = 934, 1017
        dr.rounded_rectangle((bx, y + 50, W - 22, y + 172), 12, fill=NAVY, outline=EDGE,
                             width=2)
        dr.text((cx, y + 67), "IMPACT", font=font(17, "heavy"), fill=TXT, anchor="mm")
        dr.text((cx, y + 153), p.get("place", ""), font=font(18, False), fill=SOFT,
                anchor="mm")
        scores.append((cx, y + 111, p["score"], 66))
    return y + hh + 13, scores


def draw_tiles(dr, tiles, y):
    if not tiles:
        return y
    n = len(tiles)
    x0, gap = 24, 11
    tw = (W - 2 * x0 - (n - 1) * gap) / n
    for i, t in enumerate(tiles):
        x = x0 + i * (tw + gap)
        cx = x + tw / 2
        dr.rounded_rectangle((x, y, x + tw, y + 112), 10, fill=NAVY, outline=EDGE, width=2)
        lab = t.get("label", "")
        lf = font(17, "heavy")
        key = tile_icon(lab)
        lw = dr.textlength(lab, font=lf) + (34 if key else 0)
        lx = cx - lw / 2
        if key:
            icon(dr, key, lx + 12, y + 22, 24)
            lx += 34
        dr.text((lx, y + 23), lab, font=lf, fill=TXT, anchor="lm")
        val = t.get("value", "")
        vf = font(38, "heavy") if dr.textlength(val, font=font(38, "heavy")) < tw - 16 else font(28, "heavy")
        dr.text((cx, y + 60), val, font=vf, fill=TXT, anchor="mm")
        sub = dots(t.get("sub", "")).split(" vs ")[0]
        coloured = t.get("bad") or t.get("good")
        sf = font(21, "heavy") if coloured else font(18, False)
        while sub and dr.textlength(sub, font=sf) > tw - 14:
            sub = sub.rsplit(" • ", 1)[0] if " • " in sub else sub[:-1]
        dr.text((cx, y + 92), sub, font=sf, anchor="mm",
                fill=RED if t.get("bad") else GREEN if t.get("good") else SOFT)
    return y + 112 + 20


LEAD = re.compile(r"^((?:\d{1,2}:\d{2}(?:\s*/\s*)?)+?)\s*[:\-\u2014]?\s+")


def rich_lines(dr, text, f, fb, width):
    """Word wrap where a leading m:ss run (the death times) is bold, like the reference."""
    m = LEAD.match(text)
    words = []
    if m:
        words += [(w, fb) for w in m.group(1).split()] + [("\u2014", f)]
        text = text[m.end():]
    words += [(w, f) for w in text.split()]
    lines, line, lw = [], [], 0
    for w, ft in words:
        ww = dr.textlength(w, font=ft)
        sp = dr.textlength(" ", font=f) if line else 0
        if line and lw + sp + ww > width:
            lines.append(line)
            line, lw, sp = [], 0, 0
        line.append((w, ft))
        lw += sp + ww
    if line:
        lines.append(line)
    return lines


def draw_rich(dr, x, y, line, fill):
    for w, ft in line:
        dr.text((x, y), w, font=ft, fill=fill)
        x += dr.textlength(w + " ", font=ft)


def side_col(label):
    low = label.lower()
    return any(k in low for k in ("carry", "int", "throw", "mvp", "key", "player", "feed"))


def panel(dr, sections, game, x0, y, pw, col, measure=False):
    """One navy panel: each section as a red-barred heading with dot bullets, the Fix box, a
    divider, then DRAFT & GAME and KEY PLAYERS columns. Returns the bottom y."""
    x1 = x0 + pw
    top = y
    y += 18
    f, fb = font(19, False), font(19)
    normal = [s for s in sections if not s.get("fix")]
    fixes = [s for s in sections if s.get("fix")]
    for k, s in enumerate(normal):
        low = s["name"].lower()
        sc = RED if "death" in low else SECTION_COLORS[k % len(SECTION_COLORS)]
        if not measure:
            dr.rectangle((x0 + 24, y + 3, x0 + 28, y + 31), fill=sc)
            dr.text((x0 + 46, y + 17), s["name"].upper()[:40], font=font(25, "heavy"), fill=sc,
                    anchor="lm")
        y += 42
        for it in s["items"]:
            note = it.get("note")
            lines = rich_lines(dr, it["text"], font(17, "italic") if note else f,
                               font(17, "italic") if note else fb, pw - 58 - 22)
            if not measure:
                if not note:
                    dr.ellipse((x0 + 31, y + 8, x0 + 43, y + 20), fill=col)
                for j, line in enumerate(lines):
                    draw_rich(dr, x0 + 58, y + j * 28, line, SOFT if note else TXT)
            y += len(lines) * 28 + 2
        y += 10
    for s in fixes:
        text = " ".join(it["text"] for it in s["items"] if not it.get("note"))
        bx0, bx1 = x0 + 16, x1 - 16
        lines = wrap(dr, text, font(20), bx1 - bx0 - 96 - 14)
        h = max(48, 20 + 27 * len(lines))
        if not measure:
            dr.rounded_rectangle((bx0, y, bx1, y + h), 8, fill=(44, 34, 10, 225), outline=GOLD,
                                 width=2)
            dr.text((bx0 + 18, y + h / 2), s["name"].upper()[:5], font=font(22, "heavy"), fill=GOLD,
                    anchor="lm")
            dr.line((bx0 + 76, y + 8, bx0 + 76, y + h - 8), fill=(150, 120, 45), width=2)
            for j, line in enumerate(lines):
                dr.text((bx0 + 96, y + h / 2 + (j - (len(lines) - 1) / 2) * 27), line,
                        font=font(20), fill=TXT, anchor="lm")
        y += h + 16
    if game:
        cols = [[it for it in game if not side_col(it.get("label", ""))],
                [it for it in game if side_col(it.get("label", ""))]]
        cols = [c for c in cols if c] or [game]
        heads = [("draft", "DRAFT & GAME"), ("players", "KEY PLAYERS")]
        if len(cols) == 1:
            heads = [heads[1] if side_col(cols[0][0].get("label", "")) else heads[0]]
        if not measure:
            dr.line((x0 + 18, y, x1 - 18, y), fill=EDGE, width=1)
        y += 18
        cw = (pw - 56 - 30 * (len(cols) - 1)) / len(cols)
        bottoms = []
        bf = font(17, False)
        for ci, c in enumerate(cols):
            cx = x0 + 28 + ci * (cw + 30)
            if not measure:
                icon(dr, heads[ci][0], cx + 12, y + 12, 22)
                dr.text((cx + 32, y + 13), heads[ci][1], font=font(20, "heavy"), fill=TXT, anchor="lm")
            yy = y + 34
            for it in c:
                for line in wrap(dr, it["text"], bf, cw):
                    if not measure:
                        dr.text((cx, yy), line, font=bf, fill=SOFT)
                    yy += 23
                yy += 8
            bottoms.append(yy)
        if not measure and len(cols) == 2:
            dr.line((x0 + 28 + cw + 15, y, x0 + 28 + cw + 15, max(bottoms) - 8), fill=EDGE,
                    width=1)
        y = max(bottoms) + 4
    y += 12
    return y


def painted_map(s):
    """cdragon's flat minimap repainted like the reference: dark forest walls, dirt lanes, teal
    river, a little grain, edges feathered into the background."""
    m = minimap()
    if m is None:
        return None
    m = m.convert("RGBA").resize((s, s), Image.LANCZOS)
    r, g, b, a = m.split()
    lum = m.convert("L")
    base = ImageOps.colorize(lum, black=(12, 36, 30), mid=(56, 74, 56), white=(126, 128, 104),
                             midpoint=110)
    river = ImageChops.subtract(b, r).point(lambda v: 255 if v > 75 else 0)
    river = river.filter(ImageFilter.GaussianBlur(2))
    base.paste(Image.new("RGB", (s, s), (26, 86, 108)), (0, 0), river)
    rnd = random.Random(11)
    grain = Image.new("L", (s // 4, s // 4))
    grain.putdata([rnd.randint(90, 165) for _ in range(grain.width * grain.height)])
    grain = grain.resize((s, s), Image.BICUBIC).filter(ImageFilter.GaussianBlur(2))
    base = ImageChops.overlay(base, Image.merge("RGB", (grain, grain, grain)))
    base = base.filter(ImageFilter.GaussianBlur(1.2))
    base = ImageEnhance.Brightness(base).enhance(0.92).convert("RGBA")
    feather = Image.new("L", (s, s), 0)
    ImageDraw.Draw(feather).rounded_rectangle((14, 14, s - 15, s - 15), 40, fill=255)
    feather = ImageChops.multiply(feather.filter(ImageFilter.GaussianBlur(12)), a)
    base.putalpha(feather)
    return base


def draw_map_panel(im, spec, x, y, s):
    m = painted_map(s)
    if m is None:
        m = Image.new("RGBA", (s, s), (18, 40, 34, 200))
    dr = ImageDraw.Draw(m)
    ids = spec.get("tracked", [])
    my_team = next((t["teamId"] for t in spec.get("teams", [])
                    if any(r.get("tracked") for r in t["rows"])), 100)

    def at(d):
        return d["x"] / 14870 * s, s - d["y"] / 14870 * s

    for d in spec.get("deaths", []):
        if d["pid"] in ids:
            continue
        px, py = at(d)
        c = (70, 140, 255) if d["team"] == my_team else (235, 70, 70)
        dr.ellipse((px - 5, py - 5, px + 5, py + 5), fill=(*c, 215), outline=(0, 0, 0, 160))
    for d in spec.get("deaths", []):
        if d["pid"] not in ids:
            continue
        px, py = at(d)
        c = player_color(spec, d["pid"])
        cy = py - 19
        dr.polygon([(px - 8, cy + 8), (px + 8, cy + 8), (px, py)], fill=c,
                   outline=(30, 24, 8))
        dr.ellipse((px - 14, cy - 14, px + 14, cy + 14), fill=c, outline=(30, 24, 8),
                   width=2)
        dr.text((px, cy), str(d["n"]), font=font(17), fill=(25, 20, 8), anchor="mm")
    im.alpha_composite(m, (int(x), int(y)))


SLOTS = 6


def draw_items(im, dr, spec, items, x, y):
    """Six slots: empty ones outlined, legendaries gold-rimmed, every bought item timed.

    owner (100000000000000001), 2026-12-14 20:26:24 EST: "go ahead and put timestamps on all
    itmes in the players end of game inventory"
    """
    data = item_data(spec.get("version"))
    s, step = 48, 71
    for i in range(max(SLOTS, len(items))):
        ix = x + i * step
        if i >= len(items):
            dr.rounded_rectangle((ix, y, ix + s, y + s), 3, outline=(98, 110, 128), width=2)
            continue
        it = items[i]
        img = item_icon(it["id"], spec.get("version"))
        legendary = is_legendary(data.get(str(it["id"])))
        if img:
            im.paste(img.convert("RGB").resize((s, s), Image.LANCZOS), (ix, y))
        else:
            dr.rectangle((ix, y, ix + s, y + s), fill=EDGE)
        if legendary:
            dr.rectangle((ix - 2, y - 2, ix + s + 1, y + s + 1), outline=(232, 186, 62),
                         width=2)
        if it.get("t"):
            dr.text((ix + s / 2, y + s + 10), it["t"], font=font(15), fill=TXT, anchor="mm")


def draw_board(im, dr, spec, y):
    teams = spec.get("teams", [])
    if not teams:
        return y, []
    gap = 12
    bw = (W - 24 - gap) // 2
    scores = []
    rowh, step = 120, 129
    end = y
    for ti, t in enumerate(teams[:2]):
        bx = 12 + ti * (bw + gap)
        tc = GREEN if t.get("won") else RED
        dr.polygon([(bx + 11, y + 2), (bx + 17, y + 2), (bx + 7, y + 30), (bx + 1, y + 30)],
                   fill=tc)
        dr.text((bx + 28, y + 16), dots(t["label"]), font=font(25, "heavy"), fill=tc, anchor="lm")
        by = y + 30
        for r in t["rows"]:
            col = player_color(spec, r["pid"]) if r.get("tracked") else None
            dr.rounded_rectangle((bx, by, bx + bw, by + rowh), 10,
                                 fill=(38, 32, 14, 228) if col else NAVY,
                                 outline=col or EDGE, width=3 if col else 2)
            paste_icon(im, champ_icon(r["champion"], spec.get("version")), r.get("champName"),
                       bx + 18, by + 20, 80, radius=8, ring=(84, 96, 116), ring_w=1)
            dr.text((bx + 117, by + 20), r["name"][:16], font=font(20, "heavy"), fill=col or TXT,
                    anchor="lm")
            dr.text((bx + 118, by + 40), r.get("champName", ""), font=font(17, False),
                    fill=SOFT, anchor="lm")
            dr.text((bx + 440, by + 21), r["kda"].replace(" ", ""), font=font(22, "heavy"), fill=TXT,
                    anchor="rm")
            if "score" in r:
                dr.rounded_rectangle((bx + 478, by + 7, bx + 530, by + 43), 8,
                                     fill=(26, 36, 52, 235), outline=(70, 88, 112))
                scores.append((bx + 504, by + 25, r["score"], 28))
            draw_items(im, dr, spec, r.get("items", []), bx + 121, by + 53)
            by += step
        end = max(end, by)
    return end, scores


def draw_footer(dr, spec, y):
    teams = spec.get("teams", [])
    f = font(17, False)
    cy = y + 22
    x = 40
    if spec.get("map") == 11 and spec.get("deaths"):
        legend = []
        for pid in spec.get("tracked", []):
            name = next((r["name"] for t in teams for r in t["rows"] if r["pid"] == pid), "")
            legend.append((player_color(spec, pid), f"{name} deaths"))
        legend += [((70, 140, 255), "Allied deaths"), ((235, 70, 70), "Enemy deaths")]
        for c, lab in legend:
            dr.ellipse((x, cy - 9, x + 18, cy + 9), fill=c)
            dr.text((x + 30, cy), lab, font=f, fill=SOFT, anchor="lm")
            x += 30 + dr.textlength(lab, font=f) + 32
    note = "Gold border = legendary. Time = when bought."
    nf = font(16, "italic")
    nx = W - 28 - dr.textlength(note, font=nf)
    if nx > x + 20:
        dr.line((nx - 32, cy - 14, nx - 32, cy + 14), fill=(120, 136, 158), width=2)
        dr.text((W - 28, cy), note, font=nf, fill=SOFT, anchor="rm")
    if spec.get("footer"):
        dr.text((W - 20, y + 58), spec["footer"], font=font(13, False), fill=DIM, anchor="rb")
        return y + 62
    return y + 50


def background(spec, h):
    """Dark teal Summoner's Rift forest art under everything below the header."""
    base = Image.new("RGB", (W, h), BG)
    art = fetch("https://raw.communitydragon.org/latest/plugins/rcp-be-lol-game-data/global/"
                "default/content/src/leagueclient/gamemodeassets/classic_sru/img/"
                "gameflow-background.jpg", "sru_gameflow_bg.jpg")
    if art is not None:
        art = art.convert("RGB")
        sc = max(W / art.width, h / art.height)
        art = art.resize((int(art.width * sc) + 1, int(art.height * sc) + 1), Image.LANCZOS)
        art = art.crop(((art.width - W) // 2, 0, (art.width - W) // 2 + W, h))
        art = ImageEnhance.Brightness(art.filter(ImageFilter.GaussianBlur(3))).enhance(0.9)
        base = Image.blend(base, art, 0.8)
    return base


def build(spec):
    im = Image.new("RGBA", (W, 9000), (0, 0, 0, 0))
    dr = ImageDraw.Draw(im)
    y = 0
    scores = []
    players = spec.get("players", [])
    on_rift = spec.get("map") == 11
    single = len(players) == 1
    drew_map = False
    for i, p in enumerate(players):
        col = player_color(spec, p.get("pid")) or TRACK[0]
        y, s = draw_header(im, dr, spec, p, y, col)
        scores += s
        y = draw_tiles(dr, p.get("tiles", []), y)
        if p.get("intro"):
            for line in wrap(dr, p["intro"], font(18, False), W - 48):
                dr.text((24, y), line, font=font(18, False), fill=SOFT)
                y += 25
            y += 10
        game = spec.get("game", []) if single else []
        if not p.get("sections") and not game:
            y += 10
            continue
        with_map = on_rift and i == 0
        drew_map = drew_map or with_map
        pw = 630 if with_map else W - 44
        h = panel(dr, p.get("sections", []), game, 22, y, pw, col, measure=True) - y
        if with_map:
            ms = int(min(470, max(330, h + 40)))
            mx = 22 + pw + (W - 22 - pw - ms) // 2 + 10
            draw_map_panel(im, spec, mx, y + h / 2 - ms / 2, ms)
            dr = ImageDraw.Draw(im)
        dr.rounded_rectangle((22, y, 22 + pw, y + h), 12, fill=NAVY, outline=EDGE, width=2)
        panel(dr, p.get("sections", []), game, 22, y, pw, col)
        y += h + 30
    if on_rift and not drew_map:
        ms = 470
        draw_map_panel(im, spec, (W - ms) // 2, y, ms)
        dr = ImageDraw.Draw(im)
        y += ms + 30
    if not single and spec.get("game"):
        h = panel(dr, [], spec["game"], 22, y, W - 44, TRACK[0], measure=True) - y
        dr.rounded_rectangle((22, y, W - 22, y + h), 12, fill=NAVY, outline=EDGE, width=2)
        panel(dr, [], spec["game"], 22, y, W - 44, TRACK[0])
        y += h + 30
    y, s = draw_board(im, dr, spec, y)
    scores += s
    y = draw_footer(dr, spec, y)
    h = y
    base = background(spec, h)
    base = Image.alpha_composite(base.convert("RGBA"), im.crop((0, 0, W, h)))
    return base.convert("RGB"), scores


def encode(base, scores, frames):
    """Frame 0 is the whole card on its own full 256-colour palette (dithered once). Every later
    frame is only the score patches on a fresh local palette, transparent everywhere else, so the
    glow gradients get ~255 colours to themselves instead of sharing one palette with the splash
    art, and the still parts never re-encode.

    owner (100000000000000001), 2026-11-08 12:08 EST: "can we keep the animation of the impact
    score but reduce compression on the gifs in whatever way we can"
    """
    if not scores:
        buf = io.BytesIO()
        base.quantize(colors=256, method=Image.Quantize.MEDIANCUT, kmeans=2,
                      dither=Image.Dither.FLOYDSTEINBERG).save(buf, format="GIF")
        return buf.getvalue()
    rendered = []
    boxes = []
    for k in range(frames):
        f = base.copy()
        boxes = [draw_score(f, x, y, s, size, k / frames, i)
                 for i, (x, y, s, size) in enumerate(scores)]
        rendered.append(f)
    first = rendered[0].quantize(colors=256, method=Image.Quantize.MEDIANCUT, kmeans=2,
                                 dither=Image.Dither.FLOYDSTEINBERG)
    q = [first]
    for fr in rendered[1:]:
        q.append(patch_frame(fr, boxes))
    buf = io.BytesIO()
    q[0].save(buf, format="GIF", save_all=True, append_images=q[1:], duration=FRAME_MS,
              loop=0, disposal=1, optimize=False)
    return buf.getvalue()


def patch_frame(fr, boxes):
    """P frame holding just the score boxes of {@code fr}: 255 local colours, index 255 clear."""
    patches = [fr.crop(b) for b in boxes]
    sample = Image.new("RGB", (max(p.width for p in patches), sum(p.height for p in patches)), BG)
    yy = 0
    for p in patches:
        sample.paste(p, (0, yy))
        yy += p.height
    pal = sample.quantize(colors=255, method=Image.Quantize.MEDIANCUT, kmeans=2)
    colours = pal.getpalette()[:255 * 3]
    colours += [0] * (255 * 3 - len(colours))
    pal.putpalette(colours)  # exactly 255 entries, so no patch pixel can land on index 255
    out = Image.new("P", fr.size, 255)
    out.putpalette(colours + [0, 0, 0])
    for p, b in zip(patches, boxes):
        out.paste(p.quantize(palette=pal, dither=Image.Dither.FLOYDSTEINBERG), b[:2])
    out.info["transparency"] = 255
    return out


def main():
    global OFFLINE, CACHE
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    OFFLINE = "--offline" in sys.argv
    if len(args) < 2:
        sys.exit("usage: render_match_card.py <spec.json> <out.gif> [cache-dir] [--offline]")
    if len(args) > 2:
        CACHE = args[2]
    with open(args[0], encoding="utf-8") as f:
        spec = json.load(f)
    if not spec.get("players"):
        sys.exit("spec has no players")
    base, scores = build(spec)
    data = encode(base, scores, FRAMES)
    if len(data) > MAX_BYTES:
        data = encode(base, scores, 6)
    if len(data) > MAX_BYTES:
        data = encode(base, scores, 1)
    with open(args[1], "wb") as f:
        f.write(data)


if __name__ == "__main__":
    main()
