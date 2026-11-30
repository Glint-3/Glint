# Fonts

The app's font, "Glint Sans" (`app/src/main/res/font/glint_sans_*.ttf`), is two open fonts joined
into one file per weight, so English and Arabic share one family on every Android version:

- **Outfit** (Latin): Copyright 2021 The Outfit Project Authors, SIL Open Font License 1.1 (`OFL-Outfit.txt`)
- **Tajawal** (Arabic): Copyright 2018 Boutros International, SIL Open Font License 1.1 (`OFL-Tajawal.txt`)

The joined files are also under the SIL Open Font License 1.1. `scripts/make_fonts.py` makes them
(needs `pip install fonttools` and the original `Outfit-*.ttf` / `Tajawal-*.ttf` beside it).
