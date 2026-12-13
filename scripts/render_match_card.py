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
import sys
import urllib.request

from PIL import Image, ImageDraw, ImageEnhance, ImageFilter, ImageFont

W = 1100
FRAMES = 14
FRAME_MS = 120
MAX_BYTES = 9_500_000  # Discord's 10 MB bot upload cap, with headroom

BOLD = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
REG = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"

BG = (16, 18, 24)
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
    key = (size, bold)
    if key not in _fonts:
        try:
            _fonts[key] = ImageFont.truetype(BOLD if bold else REG, size)
        except OSError:
            _fonts[key] = ImageFont.load_default(size)
    return _fonts[key]


# ── assets ──────────────────────────────────────────────────────────────────

def fetch(url, name):
    """Cached download; None on any failure (offline, 404, timeout)."""
    path = os.path.join(CACHE, name)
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


_versions = {}


def ddragon_versions(game_version):
    """Candidate ddragon versions: the game's own patch first, then the latest."""
    if game_version in _versions:
        return _versions[game_version]
    out = []
    parts = (game_version or "").split(".")
    if len(parts) >= 2:
        out.append(f"{parts[0]}.{parts[1]}.1")
    if not OFFLINE:
        try:
            with urllib.request.urlopen(
                    "https://ddragon.leagueoflegends.com/api/versions.json", timeout=8) as r:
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
            elif not OFFLINE:
                url = f"https://ddragon.leagueoflegends.com/cdn/{v}/data/en_US/item.json"
                req = urllib.request.Request(url, headers={"User-Agent": "gamer-bot-card/1.0"})
                with urllib.request.urlopen(req, timeout=8) as r:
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


def item_icon(item_id, version):
    for v in ddragon_versions(version):
        img = fetch(f"https://ddragon.leagueoflegends.com/cdn/{v}/img/item/{item_id}.png",
                    f"item_{v}_{item_id}.png")
        if img:
            return img
    return None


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


def paste_icon(im, img, label, x, y, s, ring=None):
    if img is None:
        img = Image.new("RGBA", (s, s), (60, 64, 78, 255))
        ImageDraw.Draw(img).text((s / 2, s / 2), (label or "?")[:2], font=font(s // 3),
                                 fill=TXT, anchor="mm")
    i = img.convert("RGB").resize((s, s), Image.LANCZOS)
    m = Image.new("L", (s, s), 0)
    ImageDraw.Draw(m).rounded_rectangle((0, 0, s - 1, s - 1), s // 5, fill=255)
    im.paste(i, (x, y), m)
    if ring:
        ImageDraw.Draw(im).rounded_rectangle((x - 2, y - 2, x + s + 1, y + s + 1), s // 5 + 2,
                                             outline=ring, width=3)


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


# ── layout ──────────────────────────────────────────────────────────────────

def player_color(spec, pid):
    ids = spec.get("tracked", [])
    return TRACK[ids.index(pid) % len(TRACK)] if pid in ids else None


def draw_header(im, dr, spec, p, y, col):
    hh = 200
    TX = 34  # text left edge; the portrait lives on the right now
    sp = splash(p.get("champion", "")) if p.get("champion") else None
    if sp:
        sp = sp.convert("RGB")
        sp = sp.resize((W, int(sp.height * W / sp.width)))
        top = int(sp.height * 0.12)
        sp = ImageEnhance.Brightness(sp.crop((0, top, W, top + hh))).enhance(0.45)
        im.paste(sp, (0, y))
        grad = Image.new("L", (1, hh))
        for gy in range(hh):
            grad.putpixel((0, gy), int(255 * max(0, (gy - hh * 0.4) / (hh * 0.6))))
        im.paste(Image.new("RGB", (W, hh), BG), (0, y), grad.resize((W, hh)))
    win = p.get("win")
    res_col = GREEN if win else RED
    dr.rectangle((0, y, 8, y + hh), fill=res_col)
    paste_icon(im, champ_icon(p.get("champion", ""), spec.get("version")) if p.get("champion")
               else None, p.get("champName"), W - 330, y + 45, 110, ring=col)
    top_line = ["WIN" if win else "LOSS", spec.get("queue", "")]
    if p.get("lp"):
        top_line.append(p["lp"])
    top_line.append(spec.get("length", ""))
    top_line.append(spec.get("when", ""))
    dr.text((TX, y + 36), "  ·  ".join(x for x in top_line if x), font=font(18), fill=res_col)
    dr.text((TX, y + 64), p.get("name", "?")[:22], font=font(44), fill=TXT)
    sub = [p.get("champName"), p.get("role"), p.get("rank")]
    if spec.get("lobbyAvg"):
        sub.append("lobby avg " + spec["lobbyAvg"])
    dr.text((TX, y + 118), "  ·  ".join(x for x in sub if x), font=font(19, False), fill=DIM)
    if p.get("kda"):
        dr.text((TX, y + 148), p["kda"], font=font(30), fill=TXT)
        kw = dr.textlength(p["kda"], font=font(30))
        dr.text((TX + kw + 30, y + 156), p.get("stats", ""), font=font(18, False), fill=DIM)
    scores = []
    if "score" in p:
        sx = W - 110
        dr.rounded_rectangle((sx - 80, y + 30, sx + 80, y + 170), 18, fill=PANEL, outline=LINE,
                             width=2)
        dr.text((sx, y + 52), "IMPACT", font=font(16), fill=DIM, anchor="mm")
        dr.text((sx, y + 152), p.get("place", ""), font=font(15, False), fill=DIM, anchor="mm")
        scores.append((sx, y + 106, p["score"], 64))
    return y + hh + 16, scores


def draw_tiles(dr, tiles, y):
    if not tiles:
        return y
    n = len(tiles)
    tw = (W - 40 - (n - 1) * 12) // n
    for i, t in enumerate(tiles):
        x = 20 + i * (tw + 12)
        dr.rounded_rectangle((x, y, x + tw, y + 96), 14, fill=PANEL, outline=LINE)
        dr.text((x + 16, y + 14), t.get("label", ""), font=font(15), fill=DIM)
        val = t.get("value", "")
        vf = font(28) if dr.textlength(val, font=font(28)) < tw - 30 else font(20)
        dr.text((x + 16, y + 34), val, font=vf, fill=TXT)
        sub = t.get("sub", "")
        sf = font(16, False)
        while sub and dr.textlength(sub, font=sf) > tw - 24:
            sub = sub[:-2]
        dr.text((x + 16, y + 72), sub, font=sf,
                fill=RED if t.get("bad") else GREEN if t.get("good") else DIM)
    return y + 112


def item_height(dr, it, width):
    lines = wrap(dr, it["text"], font(18, False), width - 24 * len(it.get("badges", [])))
    return len(lines) * 25 + 8


def draw_item(dr, x, y, width, it, col):
    cx = x
    for n in it.get("badges", []):
        badge(dr, cx, y + 1, n, col)
        cx += 24
    f = font(16, False) if it.get("note") else font(18, False)
    fill = DIM if it.get("note") else BODY
    for i, line in enumerate(wrap(dr, it["text"], f, width - (cx - x))):
        dr.text((cx, y + i * 25), line, font=f, fill=fill)
    return y + item_height(dr, it, width)


SECTION_COLORS = [(120, 170, 255), RED, (190, 140, 255), GREEN, (255, 170, 80)]


def draw_sections(dr, sections, y, col):
    cw = (W - 40 - 16) // 2
    normal = [s for s in sections if not s.get("fix")]
    fixes = [s for s in sections if s.get("fix")]
    for r in range(0, len(normal), 2):
        pair = normal[r:r + 2]
        full = len(pair) == 1
        heights = []
        for s in pair:
            width = (W - 40 if full else cw) - 36
            heights.append(48 + sum(item_height(dr, it, width) for it in s["items"]) + 10)
        h = max(heights)
        for i, s in enumerate(pair):
            x = 20 + i * (cw + 16)
            x2 = W - 20 if full else x + cw
            low = s["name"].lower()
            sc = RED if "death" in low else SECTION_COLORS[(r + i) % len(SECTION_COLORS)]
            dr.rounded_rectangle((x, y, x2, y + h), 14, fill=PANEL, outline=LINE)
            dr.rectangle((x, y + 14, x + 4, y + 40), fill=sc)
            dr.text((x + 18, y + 14), s["name"].upper()[:40], font=font(19), fill=sc)
            yy = y + 48
            for it in s["items"]:
                yy = draw_item(dr, x + 18, yy, x2 - x - 36, it, col)
        y += h + 16
    for s in fixes:
        text = " ".join(it["text"] for it in s["items"] if not it.get("note"))
        lines = wrap(dr, text, font(18), W - 40 - 120)
        h = max(58, 24 + 26 * len(lines))
        dr.rounded_rectangle((20, y, W - 20, y + h), 14, fill=(52, 40, 14, 215), outline=col or
                             TRACK[0], width=2)
        dr.text((40, y + h / 2), s["name"].upper()[:6], font=font(20), fill=col or TRACK[0],
                anchor="lm")
        for i, line in enumerate(lines):
            dr.text((120, y + 14 + i * 26), line, font=font(18), fill=TXT)
        y += h + 16
    return y


def draw_game(dr, items, y):
    if not items:
        return y
    dr.text((24, y), "THE GAME", font=font(19), fill=TXT)
    y += 28
    cw = (W - 40 - 16) // 2
    for r in range(0, len(items), 2):
        pair = items[r:r + 2]
        h = max(40 + len(wrap(dr, it["text"], font(18, False), cw - 36)) * 25 + 12
                for it in pair)
        for i, it in enumerate(pair):
            x = 20 + i * (cw + 16)
            dr.rounded_rectangle((x, y, x + cw, y + h), 14, fill=PANEL, outline=LINE)
            lab = it.get("label", "")
            low = lab.lower()
            lc = GREEN if "carry" in low else RED if "int" in low or "throw" in low else DIM
            dr.text((x + 18, y + 12), lab.upper()[:30], font=font(16), fill=lc)
            for j, line in enumerate(wrap(dr, it["text"], font(18, False), cw - 36)):
                dr.text((x + 18, y + 40 + j * 25), line, font=font(18, False), fill=BODY)
        y += h + 12
    return y + 8


def draw_map(spec, w, h):
    """Minimap stretched to w x h with every death dotted on it (tracked players numbered)."""
    m = minimap()
    if m is None:
        m = Image.new("RGBA", (w, h), (30, 40, 34, 255))
    bg = Image.new("RGBA", m.size, (10, 12, 16, 255))
    m = Image.alpha_composite(bg, m).convert("RGB").resize((w, h), Image.LANCZOS)
    m = ImageEnhance.Brightness(m).enhance(0.5)
    dr = ImageDraw.Draw(m)
    ids = spec.get("tracked", [])
    my_team = None
    for t in spec.get("teams", []):
        if any(r.get("tracked") for r in t["rows"]):
            my_team = t["teamId"]
            break
    my_team = my_team or 100

    def at(d):
        return d["x"] / 14870 * w, h - d["y"] / 14870 * h

    for d in spec.get("deaths", []):
        if d["pid"] in ids:
            continue
        x, y = at(d)
        col = BLUE if d["team"] == my_team else RED
        dr.ellipse((x - 9, y - 9, x + 9, y + 9), fill=col, outline=(0, 0, 0), width=2)
    return m


def draw_tracked_deaths(base, spec, top, w, h):
    """Tracked players' numbered death markers, painted over the panels so they always show."""
    ids = spec.get("tracked", [])
    layer = Image.new("RGBA", base.size, (0, 0, 0, 0))
    dr = ImageDraw.Draw(layer)
    for d in spec.get("deaths", []):
        if d["pid"] not in ids:
            continue
        x, y = d["x"] / 14870 * w, top + h - d["y"] / 14870 * h
        col = player_color(spec, d["pid"])
        dr.ellipse((x - 18, y - 18, x + 18, y + 18), fill=(*col, 150), outline=(0, 0, 0, 255),
                   width=3)
        dr.text((x, y), str(d["n"]), font=font(20), fill=(20, 20, 20, 255), anchor="mm")
    return Image.alpha_composite(base, layer)


def draw_items(im, dr, spec, items, x, y):
    """Final build as a strip of 24px icons; legendaries get their completion time under them."""
    data = item_data(spec.get("version"))
    s, step = 40, 58
    for i, it in enumerate(items):
        ix = x + i * step + (step - s) // 2
        img = item_icon(it["id"], spec.get("version"))
        legendary = is_legendary(data.get(str(it["id"])))
        if img:
            im.paste(img.resize((s, s), Image.LANCZOS), (ix, y), img.resize((s, s)))
        else:
            dr.rectangle((ix, y, ix + s, y + s), fill=LINE)
        dr.rectangle((ix - 1, y - 1, ix + s, y + s), outline=(200, 160, 60) if legendary else LINE)
        if legendary and it.get("t"):
            dr.text((ix + s // 2, y + s + 13), it["t"], font=font(15), fill=TXT, anchor="mm")


def draw_board(im, dr, spec, y):
    """Your team left, enemy right, full width; the minimap is the card background now."""
    teams = spec.get("teams", [])
    if not teams:
        return y, []
    gap = 20
    bw = (W - 40 - gap) // 2
    scores = []
    rowh = 140  # icon + name/champ + kda/score line, then the item strip with legendary times
    end = y
    for ti, t in enumerate(teams[:2]):
        bx = 20 + ti * (bw + gap)
        by = y
        dr.text((bx + 4, by), t["label"], font=font(19), fill=GREEN if t.get("won") else RED)
        by += 32
        for r in t["rows"]:
            col = player_color(spec, r["pid"]) if r.get("tracked") else None
            dr.rounded_rectangle((bx, by, bx + bw, by + rowh - 8), 12,
                                 fill=(40, 36, 20, 200) if col else PANEL,
                                 outline=col or LINE, width=3 if col else 1)
            s = 54
            paste_icon(im, champ_icon(r["champion"], spec.get("version")), r.get("champName"),
                       bx + 8, by + 8, s)
            dr.text((bx + s + 18, by + 9), r["name"][:16], font=font(21), fill=col or TXT)
            dr.text((bx + s + 18, by + 38), r.get("champName", ""), font=font(16, False),
                    fill=DIM)
            cy = by + 34
            dr.text((bx + bw - 160, cy), r["kda"], font=font(23), fill=TXT, anchor="mm")
            if r.get("worst"):
                dr.text((bx + bw - 98, cy), "☠", font=font(22, False), fill=DIM, anchor="mm")
            if "score" in r:
                scores.append((bx + bw - 46, cy, r["score"], 32))
            draw_items(im, dr, spec, r.get("items", []), bx + 4, by + 72)
            by += rowh
        end = max(end, by)
    if spec.get("map") == 11 and spec.get("deaths"):
        lx, ly = 24, end + 2
        legend = []
        for pid in spec.get("tracked", []):
            name = next((r["name"] for t in teams for r in t["rows"] if r["pid"] == pid), "")
            legend.append((player_color(spec, pid), f"{name} deaths"))
        legend += [(BLUE, "your side deaths"), (RED, "other side deaths")]
        f = font(16, False)
        for col, lab in legend:
            dr.ellipse((lx, ly + 3, lx + 14, ly + 17), fill=col, outline=(0, 0, 0))
            dr.text((lx + 20, ly), lab, font=f, fill=BODY)
            lx += 20 + dr.textlength(lab, font=f) + 30
        end = ly + 28
    return end, scores


def build(spec):
    im = Image.new("RGBA", (W, 9000), (0, 0, 0, 0))
    dr = ImageDraw.Draw(im)
    y = 0
    scores = []
    map_top = None
    for p in spec.get("players", []):
        col = player_color(spec, p.get("pid")) or TRACK[0]
        y, s = draw_header(im, dr, spec, p, y, col)
        if map_top is None:
            map_top = y - 16
        scores += s
        y = draw_tiles(dr, p.get("tiles", []), y)
        if p.get("intro"):
            for line in wrap(dr, p["intro"], font(18, False), W - 48):
                dr.text((24, y), line, font=font(18, False), fill=BODY)
                y += 25
            y += 10
        y = draw_sections(dr, p.get("sections", []), y, col)
        y += 8
    y = draw_game(dr, spec.get("game", []), y)
    y, s = draw_board(im, dr, spec, y)
    scores += s
    h = y + 34
    dr.text((W - 20, h - 12), spec.get("footer", ""), font=font(13, False), fill=DIM,
            anchor="rb")
    base = Image.new("RGB", (W, h), BG)
    map_top = map_top or 0
    mh = h - map_top
    show_map = spec.get("map") == 11 and mh > 50
    if show_map:
        base.paste(draw_map(spec, W, mh), (0, map_top))
        shade = Image.new("L", (1, mh))
        for gy in range(mh):  # solid at the header seam, then a light veil to the bottom
            shade.putpixel((0, gy), int(max(45, 255 - gy * 255 / 140)))
        base.paste(Image.new("RGB", (W, mh), BG), (0, map_top), shade.resize((W, mh)))
    base = Image.alpha_composite(base.convert("RGBA"), im.crop((0, 0, W, h)))
    if show_map:
        base = draw_tracked_deaths(base, spec, map_top, W, mh)
    return base.convert("RGB"), scores


def encode(base, scores, frames):
    """Frame 0 is the whole card on its own full 256-colour palette (dithered once). Every later
    frame is only the score patches on a fresh local palette, transparent everywhere else, so the
    glow gradients get ~255 colours to themselves instead of sharing one palette with the splash
    art, and the still parts never re-encode.

    owner (100000000000000001), 2026-11-08 12:08 EST: "can we keep the animation of the impact
    score but reduce compression on the gifs in whatever way we can"
    """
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
