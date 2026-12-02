# Play screenshots

The eight phone screenshots in `../metadata/android/en-US/images/phoneScreenshots/` are made
here: a caption over a framed app screen, 1080x1920, the look the listing has had since it
started.

- `shots.json` — the order, each file's name, its caption, and which screen it frames. Play and
  the site both show the shots in file-name order, so the names carry a number.
- `screens/` — the app screens, 740x1480, already masked (below).
- `frame.py` — renders every shot. It refuses a caption wider than the canvas, more than eight
  shots, names out of order, and leaves no PNG in the listing folder that `shots.json` does not
  name (`--prune` deletes them; otherwise it stops and lists them).

```bash
python3 fastlane/frames/frame.py --prune
```

It needs Pillow and Nimbus Sans (`fonts-urw-base35` on Debian/Ubuntu) or macOS's Helvetica.

## Captions

The first four state what a user gets, not how the app does it — those are the ones that decide
an install. The detail belongs in `full_description.txt`. Before captioning a screen, check the
feature is on `master` and will be in the release that carries the screenshots up.

## A new screen

1. Capture on a phone: `adb exec-out screencap -p > raw.png`. Stage the screen without changing
   the router — open the sheet, read the command, don't apply.
2. **Mask it before it goes anywhere near the repo.** Replace client names, hostnames, MACs,
   SSIDs, passwords and public IPs with made-up ones, in the app's own fonts
   (`app/src/main/res/font`), and use the same fake value everywhere it repeats — a MAC in a row
   is in the command below it too. `uiautomator dump` gives each text's bounds, but not text
   drawn on a canvas or wrapped mid-node; look at the whole image. Raw captures and dumps stay
   off the repo.
3. Cut it to the frame's screen: `python3 fastlane/frames/frame.py screen masked.png screens/NN_name.png`
   (below the status bar, 1:2, scaled to 740x1480; `--top` if the status bar is not 136 px at 1080 wide).
4. Add it to `shots.json`, render, and look at every output before committing — the repo, the
   site and the store are public.

## Getting them to Play

The `listing` lane sends text only. A tagged release (`production`) uploads the screenshots with
the build, so screenshots of a new feature go live together with it.
