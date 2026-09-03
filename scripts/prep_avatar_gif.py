#!/usr/bin/env python3
"""Prepares an animated gif for use as the bot's Discord avatar.

Bots have supported animated gif avatars since Feb 2024 (PATCH /users/@me with a gif data URI),
but AvatarUtil used to push every source through ImageIO and write a JPEG, so a 190-frame gif
arrived at Discord as one frozen frame. owner (100000000000000001), 2026-09-03 15:13:20 EST:
"Fix that first man" - so a gif source now keeps its animation all the way to Icon.from.

Same crop/downscale ladder as scripts/gen_persona_emojis.py, retargeted from the 128px/256KB
emoji limits to the 256px avatar size and Discord's avatar byte cap.

Usage:  prep_avatar_gif.py IN.gif OUT.gif

Exit codes (AvatarUtil depends on these):
  0  OUT written; a JSON line describing it is printed on stdout
  3  input has fewer than 2 frames - caller should use the ordinary still-image path
  1  could not produce an acceptable gif; reason on stderr
"""
import io
import json
import os
import shutil
import sys

from PIL import Image, ImageSequence

SIZE = 256           # matches AvatarUtil.AVATAR_SIZE
# Discord documents 10MB for an avatar upload; stay well under it because JDA sends the bytes
# base64'd inside a JSON body, which inflates them by a third.
MAX_BYTES = 6_000_000
PALETTE_SAMPLES = 9  # frames sampled to build the one shared palette
# A source this close to square is already framed the way the avatar circle wants it, so it can
# go to Discord byte-for-byte instead of being re-encoded (re-encoding only loses quality).
SQUARE_TOLERANCE = 0.05
MAX_PASSTHROUGH_EDGE = 1024


def frames_of(im):
    """Composited full frames plus their delays in ms. PIL applies gif disposal while seeking,
    so converting each frame to RGB yields a complete picture, not a diff rectangle."""
    out, durs = [], []
    for fr in ImageSequence.Iterator(im):
        out.append(fr.convert("RGB"))
        durs.append(fr.info.get("duration", 80) or 80)
    return out, durs


def crop_box(w, h):
    """Centre crop to square, biased upward on tall sources - the same framing rule AvatarUtil
    applies to stills, so a gif and a png of the same subject crop alike."""
    edge = min(w, h)
    x = (w - edge) // 2
    y = max(0, (h - edge) // 3) if h > w else (h - edge) // 2
    return x, y, x + edge, y + edge


def encode(frames, idx, colors, px, box):
    """Frames -> gif palette images sharing ONE palette, undithered.

    Both details are load-bearing. A per-frame ADAPTIVE palette (what the emoji script uses, where
    24 frames at 128px is nothing) stops gif delta-encoding cold, and dithering makes every pixel
    of static background differ frame to frame. Measured on the 190-frame Frieren gif at 256px:
    per-frame palette + dither 9.3MB, shared palette + dither 4.1MB, shared palette undithered
    0.81MB - same frames, same size, an order of magnitude smaller.
    """
    crops = [frames[i].crop(box).resize((px, px), Image.LANCZOS) for i in idx]
    # Sample across the whole animation, not one frame: a gif that fades or shifts colour has
    # no single representative frame, and picking one collapses every other frame onto its few
    # colours (which silently merged 6 differently-coloured frames into 1 in testing).
    step = max(1, len(crops) // PALETTE_SAMPLES)
    sample = crops[::step][:PALETTE_SAMPLES]
    montage = Image.new("RGB", (px, px * len(sample)))
    for i, c in enumerate(sample):
        montage.paste(c, (0, i * px))
    master = montage.convert("P", palette=Image.ADAPTIVE, colors=colors)
    return [c.quantize(palette=master, dither=Image.NONE) for c in crops]


def build(frames, durs, loop):
    """Crop/resize every frame and re-encode as an animated gif under MAX_BYTES.

    Walks a ladder that gives up resolution and colours before it gives up frames, because
    dropping frames is the one thing this change exists to avoid.
    """
    box = crop_box(*frames[0].size)
    n = len(frames)
    data = None
    for keep, colors, px in [(n, 256, SIZE), (n, 128, SIZE), (n, 128, 192), (n, 64, 160),
                             (max(1, n // 2), 128, SIZE), (max(1, n // 2), 64, 160),
                             (max(1, n // 4), 64, 128)]:
        step = max(1, n / keep)
        idx = sorted({int(i * step) for i in range(keep)} & set(range(n)))
        sel = encode(frames, idx, colors, px, box)
        # Roll the delay of every dropped frame into the kept frame that stands in for it, so
        # the animation still runs at its original speed.
        delays = []
        for j, i in enumerate(idx):
            end = idx[j + 1] if j + 1 < len(idx) else n
            delays.append(max(20, sum(durs[i:end])))
        buf = io.BytesIO()
        sel[0].save(buf, format="GIF", save_all=True, append_images=sel[1:], loop=loop,
                    duration=delays, optimize=True, disposal=1)
        data = buf.getvalue()
        if len(data) <= MAX_BYTES:
            return data, len(sel), px
    raise ValueError(
        f"gif will not fit under {MAX_BYTES} bytes: smallest attempt was {len(data)} bytes "
        f"at {px}px with {len(sel)} of {n} frames")


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    src, dst = sys.argv[1], sys.argv[2]

    im = Image.open(src)
    if getattr(im, "n_frames", 1) < 2:
        sys.stderr.write("single-frame image, not an animation\n")
        sys.exit(3)

    w, h = im.size
    nbytes = os.path.getsize(src)
    if (abs(w - h) / max(w, h) <= SQUARE_TOLERANCE and nbytes <= MAX_BYTES
            and max(w, h) <= MAX_PASSTHROUGH_EDGE):
        shutil.copyfile(src, dst)
        print(json.dumps({"frames": im.n_frames, "size": max(w, h), "bytes": nbytes,
                          "passthrough": True}))
        return

    loop = im.info.get("loop", 0)
    frames, durs = frames_of(im)
    data, kept, px = build(frames, durs, loop)
    with open(dst, "wb") as f:
        f.write(data)
    print(json.dumps({"frames": kept, "source_frames": len(frames), "size": px,
                      "bytes": len(data), "passthrough": False}))


if __name__ == "__main__":
    try:
        main()
    except SystemExit:
        raise
    except Exception as e:  # noqa: BLE001 - the message is what AvatarUtil reports to chat
        sys.stderr.write(f"{type(e).__name__}: {e}\n")
        sys.exit(1)
