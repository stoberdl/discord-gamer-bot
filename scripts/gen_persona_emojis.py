#!/usr/bin/env python3
"""Builds and uploads a persona's own custom emojis as Discord app emojis.

Each face is one Tenor gif cropped square around the character, shrunk to a 128px animated gif
under Discord's 256KB emoji limit, and uploaded as `<persona>_<face>`. The run is idempotent: any
existing app emoji with a name in this config is deleted first, then re-uploaded.

Writes data/persona_emojis.json (persona -> [{name, tag, use}]), which PersonaEmojis reads at
runtime to tell the character which faces it owns and to resolve `:frieren_stare:` in a reply into
the real `<a:frieren_stare:id>` tag.

Usage:
  python3 scripts/gen_persona_emojis.py --build-only [--out DIR]   # build gifs, no Discord calls
  python3 scripts/gen_persona_emojis.py                            # build + upload (needs .env)
"""
import argparse
import base64
import io
import json
import os
import sys
import time
import urllib.error
import urllib.request

from PIL import Image, ImageSequence

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_JSON = os.path.join(REPO, "data", "persona_emojis.json")
API = "https://discord.com/api/v10"
UA = ("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
      "Chrome/124.0.0.0 Safari/537.36")

SIZE = 128           # discord renders emoji at 32-48px; 128 is the usual upload size
MAX_BYTES = 256_000  # discord's hard limit for an emoji image
MAX_FRAMES = 24

FACES = json.load(open(os.path.join(REPO, "data", "persona_emoji_sources.json")))


def fetch(url):
    r = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(r, timeout=60) as f:
        return f.read()


def _is_skin(r, g, b):
    mx, mn = max(r, g, b), min(r, g, b)
    return (r > 60 and g > 30 and b > 15 and r > b and r >= g
            and mx - mn > 12 and abs(r - g) > 8)


def auto_focus(im):
    """Rough face position as (x, y) in 0..1. Same skin-band heuristic as the avatar fetcher
    (no OpenCV on this host): largest band of skin-toned pixels, upper half of it."""
    px = im.convert("RGB").resize((80, 80), Image.BILINEAR).load()
    pts = [(x, y) for y in range(80) for x in range(80) if _is_skin(*px[x, y])]
    if len(pts) < 40:
        return 0.5, 0.40
    rows = {}
    for _, y in pts:
        rows[y] = rows.get(y, 0) + 1
    peak = max(rows.values())
    dense = sorted(y for y, c in rows.items() if c >= peak * 0.55)
    band = set(dense[:max(1, len(dense) // 2)])
    xs = [x for x, y in pts if y in band]
    ys = [y for _, y in pts if y in band]
    return sum(xs) / len(xs) / 80.0, sum(ys) / len(ys) / 80.0


def frames_of(raw):
    im = Image.open(io.BytesIO(raw))
    out, durs = [], []
    for fr in ImageSequence.Iterator(im):
        out.append(fr.convert("RGB"))
        durs.append(fr.info.get("duration", 80) or 80)
    return out, durs


def crop_box(sample, zoom, focus):
    w, h = sample.size
    edge = int(min(w, h) * zoom)
    fx, fy = focus if focus else auto_focus(sample)
    x = max(0, min(w - edge, int(fx * w - edge / 2)))
    # faces sit better slightly above the centre of a square crop
    y = max(0, min(h - edge, int(fy * h - edge * 0.45)))
    return x, y, x + edge, y + edge


def build(raw, zoom=0.78, focus=None, size=SIZE):
    """Tenor gif bytes -> a square animated gif small enough to be an emoji."""
    frames, durs = frames_of(raw)
    box = crop_box(frames[len(frames) // 2], zoom, focus)
    for keep, colors, px in [(MAX_FRAMES, 128, size), (16, 128, size), (12, 96, size),
                             (10, 64, 112), (8, 48, 96), (6, 32, 96), (4, 24, 80)]:
        step = max(1, len(frames) / keep)
        idx = sorted({int(i * step) for i in range(keep)} & set(range(len(frames))))
        sel = [frames[i].crop(box).resize((px, px), Image.LANCZOS).convert(
            "P", palette=Image.ADAPTIVE, colors=colors) for i in idx]
        dur = max(40, int(sum(durs) / max(1, len(sel))))
        buf = io.BytesIO()
        sel[0].save(buf, format="GIF", save_all=True, append_images=sel[1:], loop=0,
                    duration=dur, optimize=True, disposal=2)
        data = buf.getvalue()
        if len(data) <= MAX_BYTES:
            return data, len(sel), px
    return data, len(sel), px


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
            print(f"  {method} {path} -> HTTP {e.code}: {e.read().decode()[:300]}")
            return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--build-only", action="store_true", help="write gifs locally, no upload")
    ap.add_argument("--out", default=os.path.join(REPO, "target", "persona-emojis"))
    ap.add_argument("--new-only", action="store_true",
                    help="skip faces already in data/persona_emojis.json - their ids are live in "
                         "messages that have already been posted, and re-uploading changes them")
    ap.add_argument("personas", nargs="*", help="limit to these persona slugs")
    args = ap.parse_args()

    wanted = args.personas or list(FACES)
    os.makedirs(args.out, exist_ok=True)

    known = {}
    if os.path.exists(OUT_JSON):
        known = {p: {e["name"] for e in v} for p, v in json.load(open(OUT_JSON)).items()}

    built = {}
    for persona in wanted:
        built[persona] = []
        for face in FACES[persona]:
            name = f"{persona}_{face['face']}"
            if args.new_only and name in known.get(persona, set()):
                continue
            try:
                raw = fetch(face["url"])
                data, nframes, px = build(raw, face.get("zoom", 0.78), face.get("focus"))
            except Exception as e:
                print(f"  {name}: FAILED ({e})")
                continue
            with open(os.path.join(args.out, name + ".gif"), "wb") as f:
                f.write(data)
            print(f"  {name}: {len(data)//1024}KB, {nframes} frames @ {px}px")
            built[persona].append({"name": name, "use": face["use"], "data": data})

    if args.build_only:
        print(f"built into {args.out} (no upload)")
        return

    token = os.environ.get("DISCORD_BOT_TOKEN")
    if not token:
        sys.exit("DISCORD_BOT_TOKEN not set - source .env first")
    app_id = api("GET", "/oauth2/applications/@me", token=token)["id"]
    existing = {e["name"]: e["id"] for e in api("GET", f"/applications/{app_id}/emojis",
                                                token=token)["items"]}

    mapping = {}
    if os.path.exists(OUT_JSON):
        mapping = json.load(open(OUT_JSON))

    for persona, faces in built.items():
        entries = list(mapping.get(persona, []))
        for f in faces:
            if f["name"] in existing:
                api("DELETE", f"/applications/{app_id}/emojis/{existing[f['name']]}", token=token)
                time.sleep(0.25)
            payload = {"name": f["name"],
                       "image": "data:image/gif;base64," + base64.b64encode(f["data"]).decode()}
            r = api("POST", f"/applications/{app_id}/emojis", payload, token=token)
            if not r:
                sys.exit(f"upload failed at {f['name']} - mapping NOT written")
            tag = ("<a:" if r["animated"] else "<:") + r["name"] + ":" + r["id"] + ">"
            print(f"uploaded {f['name']} {tag}")
            entries = [e for e in entries if e["name"] != f["name"]]
            entries.append({"name": f["name"], "tag": tag, "use": f["use"]})
            time.sleep(0.3)
        mapping[persona] = entries

    os.makedirs(os.path.dirname(OUT_JSON), exist_ok=True)
    with open(OUT_JSON, "w") as f:
        json.dump(mapping, f, indent=1)
    print(f"wrote {sum(len(v) for v in mapping.values())} faces to {OUT_JSON}")


if __name__ == "__main__":
    main()
