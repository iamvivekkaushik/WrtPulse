# WrtPulse roadmap designs

This branch holds design mock-ups for the roadmap issues and screenshots for bug reports, and nothing else. It shares no history with `master` and is never merged.

- `img/` — the screens as PNG, embedded in the issues. File names start with the issue number (`04-pause-2-sheet.png` belongs to #4).
- `src/` — each screen's HTML source, `wrt.css` (the stylesheet they share), `tablet.css` (added for #28's screens) and the two example QR codes.
- `screenshots/` — screenshots from a real device, embedded in bug reports. File names start with the issue number, and IP and MAC addresses are masked.

The mock-ups are drawn at the app's 360 dp design width (#28's at tablet and foldable sizes) with its own colours (`ui/theme/Color.kt`), fonts (Instrument Sans, Red Hat Mono), icons (`ui/WrtIcons.kt`) and component sizes (`ui/Components.kt`), using example data. A dashed blue outline marked `NEW` shows what a screen adds to one that already exists.

To view a screen, open its `.dc.html` from `src/` in a browser: it loads `wrt.css` (and `tablet.css` or the two QR images) from the same folder and its fonts from Google Fonts.
