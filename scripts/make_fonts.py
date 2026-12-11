"""Makes Glint Sans: Outfit (Latin) + Tajawal (Arabic) in one file per weight.

    pip install fonttools
    python make_fonts.py <output folder>      (with Outfit-*.ttf and Tajawal-*.ttf beside it)

Tajawal is first cut down to its Arabic letters, marks and digits: its own Latin letters and
digits would otherwise replace Outfit's in some text (the merger adds a rule for doubled glyphs).
"""
import io
import sys

from fontTools import subset
from fontTools.merge import Merger
from fontTools.ttLib import TTFont

WEIGHTS = {'ExtraLight': 200, 'Light': 300, 'Regular': 400, 'Medium': 500}
ARABIC = [(0x0600, 0x06FF), (0x0750, 0x077F), (0x08A0, 0x08FF), (0xFB50, 0xFDFF), (0xFE70, 0xFEFF), (0x200C, 0x200F)]


def arabic_only(path):
    font = TTFont(path)
    have = font.getBestCmap()
    keep = [cp for lo, hi in ARABIC for cp in range(lo, hi + 1) if cp in have]
    options = subset.Options()
    options.layout_features = ['*']
    options.layout_scripts = ['arab']
    options.name_IDs = ['*']
    options.notdef_outline = True
    options.glyph_names = True
    sub = subset.Subsetter(options)
    sub.populate(unicodes=keep)
    sub.subset(font)
    if 'DSIG' in font:
        del font['DSIG']
    out = io.BytesIO()
    font.save(out)
    out.seek(0)
    return out


def main(out):
    for w, n in WEIGHTS.items():
        arabic = f'_arabic_{w}.ttf'
        open(arabic, 'wb').write(arabic_only(f'Tajawal-{w}.ttf').read())
        f = Merger().merge([f'Outfit-{w}.ttf', arabic])
        fam = 'Glint Sans'
        for rec in f['name'].names:
            if rec.nameID in (1, 16):
                rec.string = fam
            elif rec.nameID == 4:
                rec.string = f'{fam} {w}'
            elif rec.nameID == 6:
                rec.string = f'GlintSans-{w}'
            elif rec.nameID == 3:
                rec.string = f'GlintSans-{w};Outfit+Tajawal'
        f['OS/2'].usWeightClass = n
        # One line height for every weight, tall enough for Arabic marks above and below.
        asc, desc = 1016, -375
        f['hhea'].ascent = asc; f['hhea'].descent = desc; f['hhea'].lineGap = 0
        f['OS/2'].sTypoAscender = asc; f['OS/2'].sTypoDescender = desc; f['OS/2'].sTypoLineGap = 0
        f['OS/2'].usWinAscent = asc; f['OS/2'].usWinDescent = -desc
        name = f'{out}/glint_sans_{w.lower()}.ttf'
        f.save(name)
        t = TTFont(name)
        c = t.getBestCmap()
        tags = sorted({(s.ScriptTag) for s in t['GSUB'].table.ScriptList.ScriptRecord})
        feats = sorted({fr.FeatureTag for fr in t['GSUB'].table.FeatureList.FeatureRecord})
        print(w, len(c), 'glyphs for', all(ord(ch) in c for ch in 'Glint ولاد رزق ٣ 123 é ·…؟'), tags, 'locl' in feats)


if __name__ == '__main__':
    main(sys.argv[1])
