#!/usr/bin/env python3
"""Draws the Glint brand pictures: launcher icon, TV banner, in-app logo and wordmark.

Logo E (approved 2026-11-13): a rounded play triangle, white to Royal, with a bright sparkle on
its tip and a soft glow, on near-black with a navy glow at the top. Wordmark: light "Glint" with
the sparkle as the dot of the i. Needs Pillow and Outfit-ExtraLight.ttf (pass its path).

    python scripts/make_brand.py path/to/Outfit-ExtraLight.ttf
    python scripts/make_brand.py path/to/Outfit-ExtraLight.ttf --splash   (start screen only)
"""
import math
import os
import sys

from PIL import Image, ImageDraw, ImageFilter, ImageFont

RES = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res")
BG, NAVY, ROYAL, WHITE = (7, 8, 11), (20, 26, 42), (47, 91, 216), (255, 255, 255)
SS = 4  # draw big, shrink for smooth edges


def background(w, h):
    """Near-black with the navy glow at the top centre."""
    img = Image.new("RGB", (w, h), BG)
    glow = Image.new("L", (w, h), 0)
    d = ImageDraw.Draw(glow)
    r = int(max(w, h) * 0.72)
    cx, cy = w // 2, int(-0.10 * h)
    for i in range(r, 0, -max(1, r // 160)):
        d.ellipse([cx - i, cy - i, cx + i, cy + i], fill=int(255 * (1 - i / r) ** 1.3))
    return Image.composite(Image.new("RGB", (w, h), NAVY), img, glow)


def sparkle(size):
    """A four-point star with thin points."""
    img = Image.new("L", (size, size), 0)
    d = ImageDraw.Draw(img)
    c = size / 2
    pts = []
    for k in range(8):
        a = math.pi / 4 * k - math.pi / 2
        rad = c * (1.0 if k % 4 == 0 else 0.62 if k % 2 == 0 else 0.15)
        pts.append((c + rad * math.cos(a), c + rad * math.sin(a)))
    d.polygon(pts, fill=255)
    return img.filter(ImageFilter.GaussianBlur(size / 90))


def tinted(mask, color):
    out = Image.new("RGBA", mask.size, color + (0,))
    out.putalpha(mask)
    return out


def mark(size):
    """The play triangle with its sparkle and glow, transparent around. Returns RGBA."""
    s = size * SS
    mask = Image.new("L", (s, s), 0)
    d = ImageDraw.Draw(mask)
    # Triangle pointing right, drawn inset and thickened so its corners come out round.
    r = s * 0.075
    left, right, top, bottom = s * 0.30, s * 0.70, s * 0.25, s * 0.75
    tri = [(left + r, top + r * 1.6), (right - r * 1.9, s / 2), (left + r, bottom - r * 1.6)]
    d.polygon(tri, fill=255)
    d.line(tri + [tri[0]], fill=255, width=int(r * 2), joint="curve")
    for x, y in tri:
        d.ellipse([x - r, y - r, x + r, y + r], fill=255)
    # White at the top left running to Royal at the bottom right.
    small = 64
    grad = Image.new("RGB", (small, small))
    gp = grad.load()
    for y in range(small):
        for x in range(small):
            fx, fy = x / small * s, y / small * s
            t = min(1.0, max(0.0, ((fx - left) + (fy - top)) / ((right - left) + (bottom - top)) * 1.45 - 0.22))
            gp[x, y] = tuple(int(WHITE[i] + (ROYAL[i] - WHITE[i]) * t) for i in range(3))
    grad = grad.resize((s, s), Image.BILINEAR)
    out = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    out.paste(grad, (0, 0), mask)
    # Glow and sparkle on the tip.
    tip = (int(right - r * 0.4), s // 2)
    glow = Image.new("L", (s, s), 0)
    gr = int(s * 0.17)
    ImageDraw.Draw(glow).ellipse([tip[0] - gr, tip[1] - gr, tip[0] + gr, tip[1] + gr], fill=150)
    glow = glow.filter(ImageFilter.GaussianBlur(s * 0.06))
    out = Image.alpha_composite(out, tinted(glow, (157, 184, 255)))
    st = sparkle(int(s * 0.30))
    out.alpha_composite(tinted(st, WHITE), (tip[0] - st.size[0] // 2, tip[1] - st.size[1] // 2))
    return out.resize((size, size), Image.LANCZOS)


def wordmark(height, font_path, color=WHITE, star=True, info=None):
    """Light "Glint", the sparkle as the dot of the i. Returns RGBA, cropped tight.

    star=False: the same picture (same size and place) without the sparkle and its glow, for the
    start screen, where the sparkle drops in. info (a dict) receives the sparkle's centre and size
    in the returned picture's pixels."""
    s = height * SS
    font = ImageFont.truetype(font_path, int(s * 0.80))
    text = "Glınt"  # dotless i: the sparkle is its dot
    w = int(font.getlength(text)) + s
    img = Image.new("RGBA", (w, int(s * 1.25)), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    x0, base = s // 2, int(s * 0.95)
    d.text((x0, base), text, font=font, fill=color + (255,), anchor="ls")
    ix = x0 + font.getlength("Gl") + font.getlength("ı") / 2
    xh = font.getbbox("ı", anchor="ls")[1]  # top of the small letters (negative)
    size = int(s * 0.26)
    cy = base + xh - int(size * 0.42)  # the star floats just above the stem, where the dot would be
    glow = Image.new("L", img.size, 0)
    gr = int(size * 0.55)
    ImageDraw.Draw(glow).ellipse([ix - gr, cy - gr, ix + gr, cy + gr], fill=110)
    glow = glow.filter(ImageFilter.GaussianBlur(size * 0.22))
    plain = img.copy()
    img = Image.alpha_composite(img, tinted(glow, (120, 160, 255)))
    st = sparkle(size)
    img.alpha_composite(tinted(st, WHITE), (int(ix - size / 2), int(cy - size / 2)))
    box = img.getbbox()
    if not star:
        img = plain
    img = img.crop(box)
    if info is not None:
        info.update(x=(ix - box[0]) / SS, y=(cy - box[1]) / SS, size=size / SS)
    return img.resize((max(1, img.width // SS), max(1, img.height // SS)), Image.LANCZOS)


def splash(font):
    """Start screen: the whole wordmark as one animated vector. Each letter is traced, then filled,
    one after another; last, the sparkle drops onto the i. It moves on the TV's drawing thread, so
    it keeps going while the app is busy. At rest (no animation) it is the finished wordmark."""
    from fontTools.ttLib import TTFont
    from fontTools.pens.svgPathPen import SVGPathPen
    from fontTools.pens.transformPen import TransformPen
    from fontTools.pens.boundsPen import BoundsPen
    tt = TTFont(font)
    glyphs, cmap, hmtx = tt.getGlyphSet(), tt.getBestCmap(), tt["hmtx"]
    upem = tt["head"].unitsPerEm
    text = "Glınt"  # dotless i: the sparkle is its dot
    H = 228.0  # viewport height, in the start screen's pixels (its size is half this, in dp)
    star_u = 0.26 * upem / 0.80  # sparkle size in font units (as in wordmark())
    pen_x, items = 0, []
    for ch in text:
        name = cmap[ord(ch)]
        items.append((name, pen_x))
        pen_x += hmtx[name][0]
    i_name, i_x = items[2]
    bp = BoundsPen(glyphs)
    glyphs[i_name].draw(bp)
    i_top = bp.bounds[3]
    star_cx = i_x + hmtx[i_name][0] / 2
    star_cy = i_top + 0.42 * star_u
    glow_u = star_u * 0.85
    allb = BoundsPen(glyphs)
    for name, x0 in items:
        glyphs[name].draw(TransformPen(allb, (1, 0, 0, 1, x0, 0)))
    xmin, ymin, xmax, ymax = allb.bounds
    xmin, xmax = min(xmin, star_cx - glow_u), max(xmax, star_cx + glow_u)
    ymax = max(ymax, star_cy + glow_u)
    pad = 0.04 * upem
    xmin, ymin, xmax, ymax = xmin - pad, ymin - pad, xmax + pad, ymax + pad
    k = H / (ymax - ymin)
    W = round((xmax - xmin) * k)

    letters = []
    for name, x0 in items:
        sp = SVGPathPen(glyphs, ntos=lambda v: "%.1f" % v)
        glyphs[name].draw(TransformPen(sp, (k, 0, 0, -k, (x0 - xmin) * k, ymax * k)))
        letters.append(sp.getCommands())
    sx, sy = (star_cx - xmin) * k, (ymax - star_cy) * k
    c, glow = star_u * k / 2, glow_u * k
    pts = []
    for n in range(8):
        a = math.pi / 4 * n - math.pi / 2
        rad = c * (1.0 if n % 4 == 0 else 0.62 if n % 2 == 0 else 0.15)
        pts.append((sx + rad * math.cos(a), sy + rad * math.sin(a)))
    star_path = "M" + " L".join("%.1f,%.1f" % p for p in pts) + " Z"

    paths = "\n".join(
        '    <path android:name="l%d" android:pathData="%s" android:fillColor="#FFFFFFFF" '
        'android:strokeColor="#FFFFFFFF" android:strokeWidth="1.6" android:strokeAlpha="0" />' % (n, d)
        for n, d in enumerate(letters))
    vector = """<?xml version="1.0" encoding="utf-8"?>
<!-- Made by scripts/make_brand.py (splash): the Glint wordmark (the sparkle as the dot of the i), as
     a vector. At rest it is the finished wordmark; glint_splash_draw draws it. Its own size is 1dp:
     it is the background of a view of the right size, so it never sizes anything itself. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="1dp" android:height="1dp"
    android:viewportWidth="{W}" android:viewportHeight="{H:.0f}">
{paths}
    <group android:name="star" android:pivotX="{sx:.1f}" android:pivotY="{sy:.1f}">
        <path android:name="glow" android:pathData="M{gx:.1f},{sy:.1f} a{glow:.1f},{glow:.1f} 0 1,0 {g2:.1f},0 a{glow:.1f},{glow:.1f} 0 1,0 {gm:.1f},0 Z">
            <aapt:attr name="android:fillColor">
                <gradient android:type="radial" android:centerX="{sx:.1f}" android:centerY="{sy:.1f}" android:gradientRadius="{glow:.1f}"
                    android:startColor="#6E78A0FF" android:endColor="#0078A0FF" />
            </aapt:attr>
        </path>
        <path android:name="sparkle" android:fillColor="#FFFFFFFF" android:pathData="{star}" />
    </group>
</vector>
""".format(W=W, H=H, paths=paths, sx=sx, sy=sy, gx=sx - glow, glow=glow, g2=2 * glow, gm=-2 * glow, star=star_path)

    # ms: next letter starts, outline drawn, letter filled. About 2.2 s in all (owner, 2026-11-15): with
    # the TV's animations at a true 1x the earlier 3.5 s was still drawing when Home's start screen
    # took over (about 3 s after the start), and the word jumped to finished.
    STEP, TRACE, FILL = 230, 600, 320
    one = """    <target android:name="l{n}">
        <aapt:attr name="android:animation">
            <set>
                <objectAnimator android:propertyName="trimPathEnd" android:valueFrom="0" android:valueTo="1" android:valueType="floatType"
                    android:startOffset="{t0}" android:duration="{trace}" android:interpolator="@android:interpolator/fast_out_slow_in" />
                <objectAnimator android:propertyName="strokeAlpha" android:valueFrom="1" android:valueTo="1" android:valueType="floatType" android:duration="{t1}" />
                <objectAnimator android:propertyName="strokeAlpha" android:valueFrom="1" android:valueTo="0" android:valueType="floatType"
                    android:startOffset="{t1}" android:duration="140" />
                <objectAnimator android:propertyName="fillAlpha" android:valueFrom="0" android:valueTo="0" android:valueType="floatType" android:duration="{tf}" />
                <objectAnimator android:propertyName="fillAlpha" android:valueFrom="0" android:valueTo="1" android:valueType="floatType"
                    android:startOffset="{tf}" android:duration="{fill}" />
            </set>
        </aapt:attr>
    </target>"""
    targets = "\n".join(one.format(n=n, t0=n * STEP, trace=TRACE, t1=n * STEP + TRACE, tf=n * STEP + TRACE - 100, fill=FILL)
                        for n in range(len(letters)))
    star_at = (len(letters) - 1) * STEP + TRACE + 60
    BEAT = 900  # ms: one half of the glow's pulse while waiting
    anim = """<?xml version="1.0" encoding="utf-8"?>
<!-- Made by scripts/make_brand.py (splash): the letters of Glint are traced and filled one after
     another, then the sparkle falls onto the i, turning and growing, and its glow comes up. -->
<animated-vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:drawable="@drawable/glint_splash_word">
{targets}
    <target android:name="star">
        <aapt:attr name="android:animation">
            <set>
                <objectAnimator android:propertyName="translateY" android:valueFrom="{drop:.1f}" android:valueTo="{drop:.1f}" android:valueType="floatType" android:duration="{s}" />
                <objectAnimator android:propertyName="translateY" android:valueFrom="{drop:.1f}" android:valueTo="0" android:valueType="floatType"
                    android:startOffset="{s}" android:duration="480" android:interpolator="@android:interpolator/decelerate_cubic" />
                <objectAnimator android:propertyName="scaleX" android:valueFrom="0.4" android:valueTo="1" android:valueType="floatType"
                    android:startOffset="{s}" android:duration="480" android:interpolator="@android:interpolator/overshoot" />
                <objectAnimator android:propertyName="scaleY" android:valueFrom="0.4" android:valueTo="1" android:valueType="floatType"
                    android:startOffset="{s}" android:duration="480" android:interpolator="@android:interpolator/overshoot" />
                <objectAnimator android:propertyName="rotation" android:valueFrom="-90" android:valueTo="0" android:valueType="floatType"
                    android:startOffset="{s}" android:duration="480" android:interpolator="@android:interpolator/decelerate_cubic" />
            </set>
        </aapt:attr>
    </target>
    <target android:name="sparkle">
        <aapt:attr name="android:animation">
            <set>
                <objectAnimator android:propertyName="fillAlpha" android:valueFrom="0" android:valueTo="0" android:valueType="floatType" android:duration="{s}" />
                <objectAnimator android:propertyName="fillAlpha" android:valueFrom="0" android:valueTo="1" android:valueType="floatType" android:startOffset="{s}" android:duration="240" />
            </set>
        </aapt:attr>
    </target>
    <target android:name="glow">
        <aapt:attr name="android:animation">
            <set>
                <objectAnimator android:propertyName="fillAlpha" android:valueFrom="0" android:valueTo="0" android:valueType="floatType" android:duration="{g}" />
                <objectAnimator android:propertyName="fillAlpha" android:valueFrom="0" android:valueTo="1" android:valueType="floatType" android:startOffset="{g}" android:duration="320" />
                <objectAnimator android:propertyName="fillAlpha" android:valueFrom="1" android:valueTo="0.35" android:valueType="floatType" android:startOffset="{p}"
                    android:duration="{beat}" android:repeatCount="infinite" android:repeatMode="reverse" android:interpolator="@android:interpolator/accelerate_decelerate" />
            </set>
        </aapt:attr>
    </target>
</animated-vector>
""".format(targets=targets, drop=-H * 0.55, s=star_at, g=star_at + 300, p=star_at + 620, beat=BEAT)
    # While Home finishes behind the finished word: the same soft pulse of the sparkle's glow.
    breathe = """<?xml version="1.0" encoding="utf-8"?>
<!-- Made by scripts/make_brand.py (splash): the finished Glint word with its sparkle's glow softly
     pulsing, over Home while its pictures arrive. -->
<animated-vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:drawable="@drawable/glint_splash_word">
    <target android:name="glow">
        <aapt:attr name="android:animation">
            <objectAnimator android:propertyName="fillAlpha" android:valueFrom="1" android:valueTo="0.35" android:valueType="floatType"
                android:duration="{beat}" android:repeatCount="infinite" android:repeatMode="reverse" android:interpolator="@android:interpolator/accelerate_decelerate" />
        </aapt:attr>
    </target>
</animated-vector>
""".format(beat=BEAT)
    # Leaving: the word fades away (on the drawing thread, so it stays smooth while Home settles).
    out_targets = "\n".join("""    <target android:name="{n}">
        <aapt:attr name="android:animation">
            <objectAnimator android:propertyName="fillAlpha" android:valueFrom="1" android:valueTo="0" android:valueType="floatType"
                android:duration="800" android:interpolator="@android:interpolator/accelerate_quad" />
        </aapt:attr>
    </target>""".format(n=n) for n in ["l%d" % i for i in range(len(letters))] + ["sparkle", "glow"])
    out = """<?xml version="1.0" encoding="utf-8"?>
<!-- Made by scripts/make_brand.py (splash): the finished Glint word fades away as Home shows. -->
<animated-vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:drawable="@drawable/glint_splash_word">
{targets}
</animated-vector>
""".format(targets=out_targets)
    for name, body in (("glint_splash_word.xml", vector), ("glint_splash_draw.xml", anim), ("glint_splash_breathe.xml", breathe), ("glint_splash_out.xml", out)):
        with open(os.path.join(RES, "drawable", name), "w", encoding="utf-8", newline="\n") as f:
            f.write(body)
        print("wrote drawable/%s (%dx%.0f; whole drawing %d ms)" % (name, W, H, star_at + 950))


def save(img, *path):
    full = os.path.join(RES, *path)
    os.makedirs(os.path.dirname(full), exist_ok=True)
    img.save(full, optimize=True)
    print("wrote", "/".join(path), img.size)


def main():
    font = sys.argv[1]
    if len(sys.argv) > 2 and sys.argv[2] == "--splash":
        splash(font)
        return
    # Launcher icon: adaptive layers (108dp, the middle 72dp always shows) and the plain one.
    for name, dp in (("mdpi", 1), ("hdpi", 1.5), ("xhdpi", 2), ("xxhdpi", 3), ("xxxhdpi", 4)):
        layer = int(108 * dp)
        save(background(layer, layer), "mipmap-" + name, "ic_launcher_background.png")
        fg = Image.new("RGBA", (layer, layer), (0, 0, 0, 0))
        m = mark(int(layer * 0.86))
        fg.alpha_composite(m, ((layer - m.width) // 2, (layer - m.height) // 2))
        save(fg, "mipmap-" + name, "ic_launcher_foreground.png")
        plain = int(48 * dp)
        big = background(plain * SS, plain * SS).convert("RGBA")
        m = mark(int(plain * SS * 1.18))
        big.alpha_composite(m, ((big.width - m.width) // 2, (big.height - m.height) // 2))
        corner = Image.new("L", big.size, 0)
        ImageDraw.Draw(corner).rounded_rectangle([0, 0, big.width - 1, big.height - 1], radius=int(big.width * 0.22), fill=255)
        big.putalpha(corner)
        save(big.resize((plain, plain), Image.LANCZOS), "mipmap-" + name, "ic_launcher.png")
    # TV banner 320x180dp at xhdpi: mark on the left, wordmark beside it.
    w, h = 640, 360
    banner = background(w, h).convert("RGBA")
    m = mark(250)
    word = wordmark(150, font)
    # The mark's drawn part sits between 30% and 82% of its square.
    gap = 26
    total = m.width * 0.52 + gap + word.width
    x = int((w - total) / 2 - m.width * 0.30)
    banner.alpha_composite(m, (x, (h - m.height) // 2))
    banner.alpha_composite(word, (int(x + m.width * 0.82 + gap), (h - word.height) // 2 - 6))
    save(banner.convert("RGB"), "drawable-xhdpi", "banner.png")
    # Inside the app: the mark and the wordmark on their own (start screens, About, Home).
    save(mark(512), "drawable-nodpi", "glint_mark.png")
    save(wordmark(220, font), "drawable-nodpi", "glint_wordmark.png")


if __name__ == "__main__":
    main()
