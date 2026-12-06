# Third-party code and assets

## Workstream 2 — Notation and rendering (`:core:notation`)

| Item | Licence | Source | Where |
| --- | --- | --- | --- |
| Bravura music font 1.482 (SMuFL) | SIL Open Font License 1.1 | Official repository: https://github.com/steinbergmedia/bravura (`redist/otf/Bravura.otf`) | `core/notation/src/main/res/font/bravura.otf`; licence shipped as `core/notation/src/main/assets/licenses/Bravura-OFL.txt` |

Notes:
- Engraving choice: Verovio (C++, LGPL) was the plan's suggestion. Building and binding it with the NDK
  was not attempted here; instead `:core:notation` contains a native Kotlin/Canvas engraver
  (`engrave/Engraver.kt`) that draws SMuFL glyphs from Bravura. No Verovio code is included.
- Bravura is used unmodified (the OFL forbids distributing modified versions under the reserved name).
  Glyph metrics hard-coded in `engrave/Glyphs.kt` come from Bravura's published metadata (`redist/Bravura.json`).
- SHA-256 of the bundled font: `cdf0f893ee1fdb64b7f6713d71ee0dcfc349c0ac01429a8e451b01a9e79f5f3b`.
