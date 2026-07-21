#!/usr/bin/env python3
"""Uploads Marvel Rivals hero icons as Discord app emojis (mr_<hero-slug>).

Hero list + icon URLs come from the rivalsmeta site bundle via
`node scripts/scrape-rivalsmeta-player.js --roster`. Icons are downloaded,
padded square on a transparent canvas, resized to 128px, and uploaded.

Re-runnable: deletes any existing mr_* app emojis first, then uploads fresh and
writes the mapping to data/rivals_hero_emojis.json with two key styles:
  "1059"                 -> "<:mr_elsa_bloodstone:ID>"   (by hero_id)
  "name:elsa bloodstone" -> "<:mr_elsa_bloodstone:ID>"   (by lowercased name)
RivalsHeroEmoji reads this at runtime. Needs DISCORD_BOT_TOKEN (source .env).

Usage: python3 scripts/gen_rivals_hero_emojis.py
"""
import base64
import io
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request

from PIL import Image

SIZE = 128
REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_JSON = os.path.join(REPO, "data", "rivals_hero_emojis.json")
SCRAPER = os.path.join(REPO, "scripts", "scrape-rivalsmeta-player.js")
API = "https://discord.com/api/v10"
UA = ("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/126.0 Safari/537.36")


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
    return "mr_" + re.sub(r"[^a-z0-9]+", "_", name.lower()).strip("_")


def fetch_roster():
    r = subprocess.run(["node", SCRAPER, "--roster"], capture_output=True,
                       text=True, timeout=180)
    if r.returncode != 0:
        sys.exit(f"roster fetch failed: {r.stderr.strip()[:300]}")
    return json.loads(r.stdout)


def fetch_icon(url):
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


def main():
    token = os.environ.get("DISCORD_BOT_TOKEN")
    if not token:
        sys.exit("DISCORD_BOT_TOKEN not set - source .env first")

    roster = fetch_roster()
    print(f"roster: {len(roster)} heroes")

    app_id = api("GET", "/oauth2/applications/@me", token=token)["id"]
    existing = api("GET", f"/applications/{app_id}/emojis", token=token)["items"]

    # wipe old mr_* emojis so the run is idempotent
    for e in existing:
        if e["name"].startswith("mr_"):
            api("DELETE", f"/applications/{app_id}/emojis/{e['id']}", token=token)
            print(f"deleted old {e['name']}")
            time.sleep(0.25)

    mapping = {}
    for h in roster:
        name = h["name"]
        try:
            data = to_emoji_png(fetch_icon(h["icon_url"]))
        except Exception as ex:
            print(f"  skip {name}: icon download failed ({ex})")
            continue
        payload = {"name": slug(name),
                   "image": f"data:image/png;base64,{base64.b64encode(data).decode()}"}
        r = api("POST", f"/applications/{app_id}/emojis", payload, token=token)
        if not r:
            sys.exit(f"upload failed at {name} - mapping NOT written")
        tag = f"<:{r['name']}:{r['id']}>"
        mapping[str(h["hero_id"])] = tag
        mapping["name:" + name.lower()] = tag
        print(f"uploaded {r['name']} ({len(data)}b) for {name}")
        time.sleep(0.3)

    os.makedirs(os.path.dirname(OUT_JSON), exist_ok=True)
    with open(OUT_JSON, "w") as f:
        json.dump(mapping, f, indent=1)
    print(f"wrote {len(mapping)} entries to {OUT_JSON}")


if __name__ == "__main__":
    main()


