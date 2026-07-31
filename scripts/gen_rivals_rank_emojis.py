#!/usr/bin/env python3
"""Uploads Marvel Rivals rank-tier icons + MVP/SVP badges as Discord app emojis.

Rank icons come straight from rivalsmeta: /images/DanIcon/img_rank_dan_NN.png,
NN = 01..09, one per tier in ladder order (Bronze .. One Above All). Verified
2026-07-30 that exactly 01-09 exist; 00 and 10+ are 404.

MVP/SVP have NO source art anywhere on rivalsmeta, so they are drawn here with
PIL the same way gen_ai_score_emojis.py draws the score badges.

Prefix is rr_ (rivals rank), deliberately NOT mr_ - gen_rivals_hero_emojis.py
wipes every mr_* emoji on each run and would eat these.

Re-runnable: deletes existing rr_* app emojis first, then uploads fresh and
writes data/rivals_rank_emojis.json:
  "tier:5"       -> "<:rr_diamond:ID>"     (tier index 1-9)
  "name:diamond" -> "<:rr_diamond:ID>"
  "level:14"     -> "<:rr_diamond:ID>"     (raw new_level 1-25 from the API)
  "mvp"/"svp"    -> "<:rr_mvp:ID>"
RivalsRankEmoji reads this at runtime. Needs DISCORD_BOT_TOKEN (source .env).

Usage: python3 scripts/gen_rivals_rank_emojis.py
"""
import base64
import io
import json
import os
import sys
import time
import urllib.error
import urllib.request

from PIL import Image, ImageDraw, ImageFont

SIZE = 128
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_JSON = os.path.join(REPO, "data", "rivals_rank_emojis.json")
API = "https://discord.com/api/v10"
BASE = "https://rivalsmeta.com"
UA = ("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/126.0 Safari/537.36")

# Ladder order matches img_rank_dan_01..09 and the scraper's RANK_TIERS.
TIERS = ["Bronze", "Silver", "Gold", "Platinum", "Diamond",
         "Grandmaster", "Celestial", "Eternity", "One Above All"]

# MVP/SVP badge colours: (fill, glow)
BADGES = {
    "mvp": ((255, 199, 44), (120, 78, 0, 200)),
    "svp": ((198, 205, 214), (60, 66, 74, 200)),
}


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


def slug(name):
    return "rr_" + name.lower().replace(" ", "_")


def fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=30) as r:
        return r.read()


def to_emoji_png(raw):
    img = Image.open(io.BytesIO(raw)).convert("RGBA")
    side = max(img.size)
    canvas = Image.new("RGBA", (side, side), (0, 0, 0, 0))
    canvas.paste(img, ((side - img.width) // 2, (side - img.height) // 2))
    canvas = canvas.resize((SIZE, SIZE), Image.LANCZOS)
    buf = io.BytesIO()
    canvas.save(buf, format="PNG")
    return buf.getvalue()


def draw_badge(text, fill, glow):
    """A chunky MVP/SVP badge on a transparent canvas, glow behind the text."""
    img = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    # rounded plate so the letters stay legible at 22px in an embed
    d.rounded_rectangle([6, 30, SIZE - 6, SIZE - 30], radius=18,
                        fill=(24, 26, 31, 235), outline=fill, width=6)
    size = 46
    while size > 12:
        try:
            font = ImageFont.truetype(FONT, size)
        except OSError:
            font = ImageFont.load_default()
            break
        if d.textlength(text, font=font) <= SIZE - 30:
            break
        size -= 2
    box = d.textbbox((0, 0), text, font=font)
    x = (SIZE - (box[2] - box[0])) // 2 - box[0]
    y = (SIZE - (box[3] - box[1])) // 2 - box[1]
    for dx in (-2, 0, 2):
        for dy in (-2, 0, 2):
            if dx or dy:
                d.text((x + dx, y + dy), text, font=font, fill=glow)
    d.text((x, y), text, font=font, fill=fill + (255,))
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


def upload(app_id, token, name, data, mapping, keys):
    payload = {"name": name,
               "image": f"data:image/png;base64,{base64.b64encode(data).decode()}"}
    r = api("POST", f"/applications/{app_id}/emojis", payload, token=token)
    if not r:
        sys.exit(f"upload failed at {name} - mapping NOT written")
    tag = f"<:{r['name']}:{r['id']}>"
    for k in keys:
        mapping[k] = tag
    print(f"uploaded {r['name']} ({len(data)}b)")
    time.sleep(0.3)


def main():
    token = os.environ.get("DISCORD_BOT_TOKEN")
    if not token:
        sys.exit("DISCORD_BOT_TOKEN not set - source .env first")

    app_id = api("GET", "/oauth2/applications/@me", token=token)["id"]
    existing = api("GET", f"/applications/{app_id}/emojis", token=token)["items"]
    for e in existing:
        if e["name"].startswith("rr_"):
            api("DELETE", f"/applications/{app_id}/emojis/{e['id']}", token=token)
            print(f"deleted old {e['name']}")
            time.sleep(0.25)

    mapping = {}
    for i, tier in enumerate(TIERS, start=1):
        url = f"{BASE}/images/DanIcon/img_rank_dan_{i:02d}.png"
        try:
            data = to_emoji_png(fetch(url))
        except Exception as ex:
            print(f"  skip {tier}: {url} failed ({ex})")
            continue
        keys = [f"tier:{i}", "name:" + tier.lower()]
        # raw new_level -> tier: 1-3 Bronze, 4-6 Silver ... 22 Eternity, 23-25 OAA
        if i <= 7:
            keys += [f"level:{lv}" for lv in range((i - 1) * 3 + 1, (i - 1) * 3 + 4)]
        elif i == 8:
            keys += ["level:22"]
        else:
            keys += [f"level:{lv}" for lv in (23, 24, 25)]
        upload(app_id, token, slug(tier), data, mapping, keys)

    for name, (fill, glow) in BADGES.items():
        upload(app_id, token, f"rr_{name}", draw_badge(name.upper(), fill, glow),
               mapping, [name])

    os.makedirs(os.path.dirname(OUT_JSON), exist_ok=True)
    with open(OUT_JSON, "w") as f:
        json.dump(mapping, f, indent=1)
    print(f"wrote {len(mapping)} entries to {OUT_JSON}")


if __name__ == "__main__":
    main()
