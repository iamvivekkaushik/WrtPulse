#!/usr/bin/env python3
"""Frame the Play Store phone screenshots: a caption over the app screen, 1080x1920.

    python3 fastlane/frames/frame.py                 # render every shot in shots.json
    python3 fastlane/frames/frame.py --prune         # ...and delete listed-dir PNGs it does not render
    python3 fastlane/frames/frame.py screen RAW OUT  # cut a raw phone capture down to a screen

The screens in screens/ are already masked: no client names, hostnames, MACs, SSIDs or public
addresses from a real network. Mask a capture before it is saved there (see README.md); this
script only frames what it is given.

Needs Pillow and a Helvetica-metric sans: Nimbus Sans (fonts-urw-base35 on Debian/Ubuntu,
urw-base35-fonts on Fedora) or macOS's own Helvetica.
"""
import argparse
import json
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

HERE = Path(__file__).resolve().parent
OUT_DIR = HERE.parent / "metadata/android/en-US/images/phoneScreenshots"

W, H = 1080, 1920
BG = (14, 20, 19)
RULE = (18, 26, 24)  # 1 px horizontal rules, every 80 px from y=120
TITLE = (232, 244, 239)
SUBTITLE = (143, 166, 158)
FRAME = (32, 48, 43)

TITLE_SIZE, TITLE_BASELINE = 60, 209
SUB_SIZE, SUB_BASELINE = 33.4, 267
MAX_TEXT_W = W - 2 * 48

# The phone: a 3 px rounded outline, and the screen inside it at 740x1480 (1:2).
FRAME_BOX = (167, 337, 913, 1823)  # outer edge, exclusive right/bottom
FRAME_R = 42
FRAME_W = 3
SCREEN_XY = (170, 340)
SCREEN_WH = (740, 1480)
SCREEN_R = FRAME_R - FRAME_W

FONT_CANDIDATES = {
    "bold": [
        ("/usr/share/fonts/opentype/urw-base35/NimbusSans-Bold.otf", 0),
        ("/usr/share/fonts/urw-base35/NimbusSans-Bold.otf", 0),
        ("/usr/share/fonts/type1/urw-base35/NimbusSans-Bold.t1", 0),
        ("/System/Library/Fonts/Helvetica.ttc", 1),
    ],
    "regular": [
        ("/usr/share/fonts/opentype/urw-base35/NimbusSans-Regular.otf", 0),
        ("/usr/share/fonts/urw-base35/NimbusSans-Regular.otf", 0),
        ("/usr/share/fonts/type1/urw-base35/NimbusSans-Regular.t1", 0),
        ("/System/Library/Fonts/Helvetica.ttc", 0),
    ],
}


def load_font(kind, size):
    for path, index in FONT_CANDIDATES[kind]:
        if Path(path).exists():
            return ImageFont.truetype(path, size, index=index)
    sys.exit(f"No {kind} Nimbus Sans or Helvetica found. Install fonts-urw-base35 (Debian/Ubuntu).")


def rounded_mask(size, radius):
    # Drawn at 4x and scaled down, so the corners are antialiased like the outline's.
    big = Image.new("L", (size[0] * 4, size[1] * 4), 0)
    ImageDraw.Draw(big).rounded_rectangle((0, 0, big.width - 1, big.height - 1), radius * 4, fill=255)
    return big.resize(size, Image.LANCZOS)


def caption(draw, text, font, baseline, fill, what):
    width = draw.textlength(text, font=font)
    if width > MAX_TEXT_W:
        sys.exit(f"{what} is {width:.0f} px wide, over the {MAX_TEXT_W} px limit: {text!r}")
    draw.text((W / 2, baseline), text, font=font, fill=fill, anchor="ms")


def render(shot, title_font, sub_font):
    screen = Image.open(HERE / shot["screen"]).convert("RGB")
    if screen.size != SCREEN_WH:
        sys.exit(f"{shot['screen']} is {screen.size[0]}x{screen.size[1]}, not {SCREEN_WH[0]}x{SCREEN_WH[1]}")

    im = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(im)
    for y in range(120, H, 80):
        d.line((0, y, W - 1, y), fill=RULE)

    caption(d, shot["title"], title_font, TITLE_BASELINE, TITLE, "Title")
    caption(d, shot["subtitle"], sub_font, SUB_BASELINE, SUBTITLE, "Subtitle")

    # Outline: a filled rounded rect in the frame colour, then the screen over its inside.
    fw, fh = FRAME_BOX[2] - FRAME_BOX[0], FRAME_BOX[3] - FRAME_BOX[1]
    im.paste(Image.new("RGB", (fw, fh), FRAME), FRAME_BOX[:2], rounded_mask((fw, fh), FRAME_R))
    inner = (fw - 2 * FRAME_W, fh - 2 * FRAME_W)
    im.paste(Image.new("RGB", inner, BG), (FRAME_BOX[0] + FRAME_W, FRAME_BOX[1] + FRAME_W), rounded_mask(inner, SCREEN_R))
    im.paste(screen, SCREEN_XY, rounded_mask(SCREEN_WH, SCREEN_R))
    return im


def frame_all(prune):
    shots = json.loads((HERE / "shots.json").read_text())["shots"]
    names = [s["file"] for s in shots]
    if len(names) > 8:
        sys.exit(f"{len(names)} shots; Play takes at most 8 phone screenshots.")
    if len(set(names)) != len(names):
        sys.exit("Two shots share a file name.")
    if names != sorted(names):
        sys.exit("File names must sort in listing order: Play and the site show them by name.")

    title_font = load_font("bold", TITLE_SIZE)
    sub_font = load_font("regular", SUB_SIZE)
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    for shot in shots:
        im = render(shot, title_font, sub_font)
        assert im.size == (W, H) and im.mode == "RGB"
        im.save(OUT_DIR / shot["file"], optimize=True)
        print(f"{shot['file']}: {shot['title']}")

    stale = sorted(p.name for p in OUT_DIR.glob("*.png") if p.name not in names)
    if stale and prune:
        for name in stale:
            (OUT_DIR / name).unlink()
        print("removed " + ", ".join(stale))
    elif stale:
        sys.exit("Not in shots.json, so Play would still get them: " + ", ".join(stale) + " (--prune deletes them)")


def cut_screen(raw, out, top):
    """A raw capture, below the status bar, cut to 1:2 and scaled to the frame's screen."""
    im = Image.open(raw).convert("RGB")
    w = im.width
    top = round(top if top is not None else 136 * w / 1080)
    box = (0, top, w, top + 2 * w)
    if box[3] > im.height:
        sys.exit(f"{raw}: {im.width}x{im.height} is too short for a 1:2 cut from y={top}")
    im.crop(box).resize(SCREEN_WH, Image.LANCZOS).save(out, optimize=True)
    print(f"{out}: {box} -> {SCREEN_WH[0]}x{SCREEN_WH[1]}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--prune", action="store_true", help="delete listed-dir PNGs that shots.json does not name")
    sub = ap.add_subparsers(dest="cmd")
    sc = sub.add_parser("screen", help="cut a raw capture to a 740x1480 screen (mask it first)")
    sc.add_argument("raw")
    sc.add_argument("out")
    sc.add_argument("--top", type=float, help="first row under the status bar (default 136 px at 1080 wide)")
    args = ap.parse_args()
    if args.cmd == "screen":
        cut_screen(args.raw, args.out, args.top)
    else:
        frame_all(args.prune)


if __name__ == "__main__":
    main()
