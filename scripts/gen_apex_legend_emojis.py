#!/usr/bin/env python3
"""Uploads Apex Legends legend icons as Discord app emojis (apex_<legend-slug>).

The legend list comes from the ALS bridge API (`legends.all`), so it always
matches the names `selectedLegend` can return - new legends get picked up by
re-running this. Icons come from the apexlegendsstatus.com legend-select
portraits, cropped square on the face (the bridge's own `ImgAssets.icon` is a
full-body card that turns to mush at 128px, and 404s for the newest legends);
`ImgAssets.icon` is only the fallback if a portrait is missing.

Re-runnable: deletes any existing apex_* app emojis first, then uploads fresh
and writes the mapping to data/apex_legend_emojis.json keyed by lowercased name:
  "name:mad maggie" -> "<:apex_mad_maggie:ID>"
ApexLegendEmoji reads this at runtime. Needs DISCORD_BOT_TOKEN and APEX_API_KEY
(source .env).

Usage: python3 scripts/gen_apex_legend_emojis.py
"""
import base64
import io
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

from PIL import Image

SIZE = 128
REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_JSON = os.path.join(REPO, "data", "apex_legend_emojis.json")
ROSTER = os.path.join(REPO, "logs", "apex_roster.json")
API = "https://discord.com/api/v10"
ALS = "https://api.mozambiquehe.re/bridge"
PORTRAIT = "https://apexlegendsstatus.com/assets/legends-select/{}.png"
UA = ("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/126.0 Safari/537.36")

# "Global" is ALS's all-legends aggregate row, not a real legend.
SKIP = {"global"}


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
    return "apex_" + re.sub(r"[^a-z0-9]+", "_", name.lower()).strip("_")


def sample_player():
    """Any tracked player works - the legend list is the same for everyone."""
    try:
        with open(ROSTER) as f:
            for e in json.load(f):
                if e.get("uid"):
                    return e["uid"], e.get("platform") or "PC"
    except (OSError, ValueError) as ex:
        sys.exit(f"could not read {ROSTER}: {ex}")
    sys.exit("no roster entry with a uid - add one with /apextrack add")


def fetch_legends(key):
    uid, platform = sample_player()
    url = f"{ALS}?auth={urllib.parse.quote(key)}&uid={uid}&platform={platform}"
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=30) as r:
        data = json.load(r)
    out = []
    for name, entry in (data.get("legends", {}).get("all") or {}).items():
        if name.lower() in SKIP:
            continue
        out.append((name, (entry.get("ImgAssets") or {}).get("icon") or ""))
    if not out:
        sys.exit("ALS returned no legends - check APEX_API_KEY")
    return sorted(out)


def fetch_bytes(url):
    # Legend names with a space arrive unencoded ("mad maggie.png").
    safe = urllib.parse.quote(url, safe=":/?&=")
    req = urllib.request.Request(safe, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=30) as r:
        return r.read()


def head_centre(alpha, width, height):
    """X of the alpha centre of mass across the top third - i.e. the face."""
    top = alpha.crop((0, 0, width, max(1, int(height * 0.35))))
    px = top.load()
    total = weighted = 0
    for x in range(top.width):
        col = sum(px[x, y] for y in range(top.height))
        total += col
        weighted += col * x
    return int(weighted / total) if total else width // 2


def to_emoji_png(raw, portrait):
    """128px square PNG: portraits crop to the face, cards just pad square."""
    img = Image.open(io.BytesIO(raw)).convert("RGBA")
    box = img.getbbox()
    if box:
        img = img.crop(box)
    if portrait:
        side = min(img.size)
        left = max(0, min(img.width - side, head_centre(
            img.getchannel("A"), img.width, img.height) - side // 2))
        canvas = img.crop((left, 0, left + side, side))
    else:
        side = max(img.size)
        canvas = Image.new("RGBA", (side, side), (0, 0, 0, 0))
        canvas.paste(img, ((side - img.width) // 2, (side - img.height) // 2))
    canvas = canvas.resize((SIZE, SIZE), Image.LANCZOS)
    buf = io.BytesIO()
    canvas.save(buf, format="PNG")
    return buf.getvalue()


def icon_png(name, fallback_url):
    """Face portrait if the site has one, else the bridge's full-body card."""
    try:
        return to_emoji_png(fetch_bytes(PORTRAIT.format(name.lower())), True)
    except Exception as ex:
        print(f"  {name}: no portrait ({ex}), falling back to bridge icon")
        return to_emoji_png(fetch_bytes(fallback_url), False)


def main():
    token = os.environ.get("DISCORD_BOT_TOKEN")
    if not token:
        sys.exit("DISCORD_BOT_TOKEN not set - source .env first")
    key = os.environ.get("APEX_API_KEY")
    if not key:
        sys.exit("APEX_API_KEY not set - source .env first")

    legends = fetch_legends(key)
    print(f"legends: {len(legends)}")

    app_id = api("GET", "/oauth2/applications/@me", token=token)["id"]
    existing = api("GET", f"/applications/{app_id}/emojis", token=token)["items"]

    # wipe old apex_* emojis so the run is idempotent
    for e in existing:
        if e["name"].startswith("apex_"):
            api("DELETE", f"/applications/{app_id}/emojis/{e['id']}", token=token)
            print(f"deleted old {e['name']}")
            time.sleep(0.25)

    mapping = {}
    for name, icon_url in legends:
        try:
            data = icon_png(name, icon_url)
        except Exception as ex:
            print(f"  skip {name}: no usable icon ({ex})")
            continue
        payload = {"name": slug(name),
                   "image": f"data:image/png;base64,{base64.b64encode(data).decode()}"}
        r = api("POST", f"/applications/{app_id}/emojis", payload, token=token)
        if not r:
            sys.exit(f"upload failed at {name} - mapping NOT written")
        mapping["name:" + name.lower()] = f"<:{r['name']}:{r['id']}>"
        print(f"uploaded {r['name']} ({len(data)}b) for {name}")
        time.sleep(0.3)

    os.makedirs(os.path.dirname(OUT_JSON), exist_ok=True)
    with open(OUT_JSON, "w") as f:
        json.dump(mapping, f, indent=1)
    print(f"wrote {len(mapping)} entries to {OUT_JSON}")


if __name__ == "__main__":
    main()
