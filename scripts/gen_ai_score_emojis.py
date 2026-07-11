#!/usr/bin/env python3
"""Generates and uploads the ai score emojis (ai_0 .. ai_100) as Discord app emojis.

Each emoji is the score number on a transparent 128px canvas, colored by tier:
  red 0-19, gray 20-39, green 40-59, blue 60-74, purple 75-89,
  gold with twinkling sparkles 90-95, and 96-100 get the full pearlescent
  hue-cycling gradient shimmer. All animated tiers are GIFs.

Re-runnable: deletes any existing ai_* app emojis first, then uploads fresh and
writes the score -> "<:tag:id>" mapping to data/ai_score_emojis.json, which
ImpactScore reads at runtime. Needs DISCORD_BOT_TOKEN (source .env).

Usage: python3 scripts/gen_ai_score_emojis.py
"""
import base64
import colorsys
import io
import json
import math
import os
import random
import sys
import time
import urllib.error
import urllib.request

from PIL import Image, ImageDraw, ImageFont

FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
SIZE = 128
GOLD_MIN = 90    # 90-95: gold with sparkles
SHINY_MIN = 96   # 96+: full pearlescent gradient sparkle
FRAMES = 14

# tier -> (fill RGB, glow RGBA)
TIERS = [
    (0, (232, 64, 58), (90, 12, 10, 190)),      # red - really bad
    (20, (158, 158, 158), (40, 40, 40, 190)),   # gray - bad
    (40, (72, 199, 116), (10, 70, 30, 190)),    # green - decent
    (60, (66, 135, 245), (10, 30, 90, 190)),    # blue - good
    (75, (170, 84, 255), (55, 15, 95, 190)),    # purple - great
]

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_JSON = os.path.join(REPO, "data", "ai_score_emojis.json")
API = "https://discord.com/api/v10"


def tier_colors(score):
    fill, glow = TIERS[0][1], TIERS[0][2]
    for floor, f, g in TIERS:
        if score >= floor:
            fill, glow = f, g
    return fill, glow


def draw_number(num, fill, glow):
    img = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    txt = str(num)
    size = 92
    while size > 40:  # shrink to fit, 4px glow margin each side
        f = ImageFont.truetype(FONT, size)
        bbox = d.textbbox((0, 0), txt, font=f)
        if bbox[2] - bbox[0] <= 112:
            break
        size -= 4
    x = (SIZE - (bbox[2] - bbox[0])) / 2 - bbox[0]
    y = (SIZE - (bbox[3] - bbox[1])) / 2 - bbox[1]
    for dx in range(-4, 5, 2):
        for dy in range(-4, 5, 2):
            d.text((x + dx, y + dy), txt, font=f, fill=glow)
    d.text((x, y), txt, font=f, fill=(*fill, 255))
    return img


def render_static(num):
    fill, glow = tier_colors(num)
    buf = io.BytesIO()
    draw_number(num, fill, glow).save(buf, format="PNG")
    return buf.getvalue(), "image/png"


def render_sparkle(num, fill_at, glow, duration=90):
    """Animated number with twinkling sparkles; fill_at(t) gives the frame color,
    duration is ms per frame (higher = slower, calmer sparkle)."""
    random.seed(num)  # stable per score
    sparks = [(random.randint(6, 122), random.randint(6, 122),
               random.uniform(0, 2 * math.pi)) for _ in range(10)]
    frames = []
    for i in range(FRAMES):
        t = i / FRAMES
        img = draw_number(num, fill_at(t), glow)
        d = ImageDraw.Draw(img)
        for sx, sy, ph in sparks:
            a = max(0.0, math.sin(2 * math.pi * t + ph))
            if a < 0.25:
                continue
            length = 2 + 4 * a
            col = (255, 255, 255, int(255 * a))
            d.line((sx - length, sy, sx + length, sy), fill=col, width=2)
            d.line((sx, sy - length, sx, sy + length), fill=col, width=2)
        frames.append(img)
    buf = io.BytesIO()
    frames[0].save(buf, format="GIF", save_all=True, append_images=frames[1:],
                   duration=duration, loop=0, disposal=2)
    return buf.getvalue(), "image/gif"


def render_gold(num):
    """Gold number with slow twinkling sparkles (90-95)."""
    def gold(t):
        pulse = 0.85 + 0.15 * math.sin(2 * math.pi * t)
        return (int(255 * pulse), int(200 * pulse), int(40 * pulse))
    return render_sparkle(num, gold, (110, 75, 5, 190), duration=170)


def render_shiny(num):
    """Full pearlescent hue-cycling gradient with sparkles (96+)."""
    def pearl(t):
        hue = (0.75 + 0.25 * math.sin(2 * math.pi * t)) % 1.0
        return tuple(int(c * 255) for c in colorsys.hsv_to_rgb(hue, 0.45, 1.0))
    return render_sparkle(num, pearl, (40, 20, 80, 190))


def api(method, path, body=None, token=None):
    req = urllib.request.Request(
        API + path,
        data=json.dumps(body).encode() if body is not None else None,
        method=method,
        headers={"Authorization": f"Bot {token}", "Content-Type": "application/json",
                 "User-Agent": "DiscordBot (https://github.com/gamer-bot, 1.0)"})
    while True:
        try:
            with urllib.request.urlopen(req) as r:
                return json.load(r) if r.status != 204 else {}
        except urllib.error.HTTPError as e:
            if e.code == 429:
                wait = float(json.loads(e.read()).get("retry_after", 2))
                print(f"  rate limited, waiting {wait}s")
                time.sleep(wait + 0.2)
                continue
            print(f"  {method} {path} -> HTTP {e.code}: {e.read().decode()[:200]}")
            return None


def main():
    token = os.environ.get("DISCORD_BOT_TOKEN")
    if not token:
        sys.exit("DISCORD_BOT_TOKEN not set - source .env first")

    app_id = api("GET", "/oauth2/applications/@me", token=token)["id"]
    existing = api("GET", f"/applications/{app_id}/emojis", token=token)["items"]

    # wipe old ai_* emojis (including the _test ones) so the run is idempotent
    for e in existing:
        if e["name"].startswith("ai_"):
            api("DELETE", f"/applications/{app_id}/emojis/{e['id']}", token=token)
            print(f"deleted old {e['name']}")
            time.sleep(0.25)

    mapping = {}
    for score in range(0, 101):
        if score >= SHINY_MIN:
            data, mime = render_shiny(score)
        elif score >= GOLD_MIN:
            data, mime = render_gold(score)
        else:
            data, mime = render_static(score)
        payload = {"name": f"ai_{score}",
                   "image": f"data:{mime};base64,{base64.b64encode(data).decode()}"}
        r = api("POST", f"/applications/{app_id}/emojis", payload, token=token)
        if not r:
            sys.exit(f"upload failed at score {score} - mapping NOT written")
        tag = ("<a:" if r["animated"] else "<:") + r["name"] + ":" + r["id"] + ">"
        mapping[str(score)] = tag
        if score % 20 == 0 or score >= GOLD_MIN:
            print(f"uploaded ai_{score} ({len(data)}b, animated={r['animated']})")
        time.sleep(0.3)

    os.makedirs(os.path.dirname(OUT_JSON), exist_ok=True)
    with open(OUT_JSON, "w") as f:
        json.dump(mapping, f, indent=1)
    print(f"wrote {len(mapping)} emoji tags to {OUT_JSON}")


if __name__ == "__main__":
    main()
