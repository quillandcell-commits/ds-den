# DS Den Play screenshots: 8 portrait (1080x1920) + 8 landscape (1920x1080), in DS Den's own colors.
from PIL import Image, ImageDraw, ImageFont, ImageFilter
import os, sys

RAW = sys.argv[1] if len(sys.argv) > 1 else 'store-assets/screenshots/raw/'
OUT = sys.argv[2] if len(sys.argv) > 2 else 'store-assets/screenshots/composed/'
os.makedirs(OUT + 'portrait', exist_ok=True); os.makedirs(OUT + 'landscape', exist_ok=True)
FD = '/usr/share/fonts/opentype/inter/'
def font(w, s): return ImageFont.truetype(FD + f'Inter-{w}.otf', s)

# DS Den theme (Ui.kt): BG #1C1714, SURFACE #2A221D, SURFACE_2 #3A2F27, ACCENT #F28C38, ACCENT_2 #FFC98B
TOP = (24, 18, 15)
BOT = (58, 40, 29)
GLOW = (110, 58, 24)
ACCENT = (242, 140, 56)
ACCENT2 = (255, 201, 139)
SURF2 = (58, 47, 39)
WHITE = (255, 243, 224)
DIM = (185, 167, 150)
FRAME = (14, 10, 8)
EDGE = (84, 64, 50)

def background(W, H):
    bg = Image.new('RGB', (1, H))
    for y in range(H):
        t = y / (H - 1)
        bg.putpixel((0, y), tuple(int(TOP[i] + (BOT[i] - TOP[i]) * t) for i in range(3)))
    bg = bg.resize((W, H))
    g = Image.new('L', (W // 4, H // 4), 0)
    ImageDraw.Draw(g).ellipse((W // 4 * 0.08, H // 4 * 0.28, W // 4 * 0.92, H // 4 * 0.98), fill=80)
    g = g.filter(ImageFilter.GaussianBlur(40)).resize((W, H))
    return Image.composite(Image.new('RGB', (W, H), GLOW), bg, g)

def rmask(size, r, ss=3):
    w, h = size
    m = Image.new('L', (w * ss, h * ss), 0)
    ImageDraw.Draw(m).rounded_rectangle((0, 0, w * ss - 1, h * ss - 1), r * ss, fill=255)
    return m.resize(size, Image.LANCZOS)

def fit(text, maxw, start, weight='ExtraBold'):
    s = start
    while s > 36 and font(weight, s).getlength(text) > maxw: s -= 2
    return s

def caption(img, l1, l2, y, maxw, start=96):
    W = img.width
    d = ImageDraw.Draw(img)
    s = min(fit(l1, maxw, start), fit(l2, maxw, start)); f = font('ExtraBold', s)
    for i, (t, c) in enumerate(((l1, WHITE), (l2, ACCENT))):
        d.text(((W - f.getlength(t)) / 2, y + i * s * 1.18), t, font=f, fill=c)
    return y + 2 * s * 1.18

def shot(name, box=None):
    im = Image.open(RAW + name).convert('RGB')
    return im.crop(box) if box else im

def phone(img, sc_img, cx, top, maxh, maxw, bezel=18, radius=58):
    W, H = img.size
    sw, sh = sc_img.size
    h = maxh - 2 * bezel; w = round(sw * h / sh)
    if w + 2 * bezel > maxw:
        w = maxw - 2 * bezel; h = round(sh * w / sw)
    fw, fh = w + 2 * bezel, h + 2 * bezel
    x0 = int(cx - fw / 2); y0 = int(top)
    s = Image.new('L', (W // 4, H // 4), 0)
    ImageDraw.Draw(s).rounded_rectangle(((x0 + 6) / 4, (y0 + 30) / 4, (x0 + fw - 6) / 4, (y0 + fh + 24) / 4), radius / 4, fill=160)
    s = s.filter(ImageFilter.GaussianBlur(9)).resize((W, H))
    img.paste(Image.new('RGB', (W, H), (6, 4, 3)), (0, 0), s)
    img.paste(Image.new('RGB', (fw, fh), FRAME), (x0, y0), rmask((fw, fh), radius))
    img.paste(Image.new('RGB', (fw - 4, fh - 4), EDGE), (x0 + 2, y0 + 2), rmask((fw - 4, fh - 4), radius - 2))
    img.paste(Image.new('RGB', (fw - 8, fh - 8), FRAME), (x0 + 4, y0 + 4), rmask((fw - 8, fh - 8), radius - 4))
    img.paste(sc_img.resize((w, h), Image.LANCZOS), (x0 + bezel, y0 + bezel), rmask((w, h), radius - bezel + 4))
    return x0 + bezel, y0 + bezel, w / sw, fh

def ring(img, cx, cy, r, color=ACCENT2, width=8):
    ss = 3; r = int(r); pad = r + width + 4
    m = Image.new('L', (pad * 2 * ss, pad * 2 * ss), 0)
    ImageDraw.Draw(m).ellipse(((pad - r) * ss, (pad - r) * ss, (pad + r) * ss, (pad + r) * ss), outline=255, width=width * ss)
    m = m.resize((pad * 2, pad * 2), Image.LANCZOS)
    img.paste(Image.new('RGB', m.size, color), (int(cx - pad), int(cy - pad)), m)

def pill_ring(img, x0, y0, x1, y1, color=ACCENT2, width=7, pad=12):
    ss = 3; x0 -= pad; y0 -= pad; x1 += pad; y1 += pad
    w, h = int(x1 - x0), int(y1 - y0)
    m = Image.new('L', ((w + 2 * width) * ss, (h + 2 * width) * ss), 0)
    ImageDraw.Draw(m).rounded_rectangle((width * ss, width * ss, (w + width) * ss, (h + width) * ss), (h // 2) * ss, outline=255, width=width * ss)
    m = m.resize((w + 2 * width, h + 2 * width), Image.LANCZOS)
    img.paste(Image.new('RGB', m.size, color), (int(x0 - width), int(y0 - width)), m)

def pill(img, x, y, text, f, fill, fg, padx=28, h=72):
    w = int(f.getlength(text) + 2 * padx)
    img.paste(Image.new('RGB', (w, h), fill), (int(x), int(y)), rmask((w, h), h // 2))
    ImageDraw.Draw(img).text((x + padx, y + h / 2), text, font=f, fill=fg, anchor='lm')
    return w

# app screens: drop the status bar and the gesture bar
APP = (0, 100, 1080, 2340)

def portrait(n, l1, l2, raw, box=None, marks=()):
    img = background(1080, 1920)
    cy = caption(img, l1, l2, 78, 990)
    sc = shot(raw, box)
    ox, oy, s, _ = phone(img, sc, 540, cy + 40, int(1920 - cy - 40 - 50), 1000)
    bx, by = (box[0], box[1]) if box else (0, 0)
    for mk in marks:
        if len(mk) == 3: ring(img, ox + (mk[0] - bx) * s, oy + (mk[1] - by) * s, mk[2] * s)
        else: pill_ring(img, ox + (mk[0] - bx) * s, oy + (mk[1] - by) * s, ox + (mk[2] - bx) * s, oy + (mk[3] - by) * s)
    img.save(OUT + 'portrait/' + n)

def landscape(n, l1, l2, raw, box=None, marks=()):
    img = background(1920, 1080)
    cy = caption(img, l1, l2, 50, 1700, start=76)
    sc = shot(raw, box)
    ox, oy, s, _ = phone(img, sc, 960, cy + 34, int(1080 - cy - 34 - 44), 1820, bezel=16, radius=48)
    bx, by = (box[0], box[1]) if box else (0, 0)
    for mk in marks:
        if len(mk) == 3: ring(img, ox + (mk[0] - bx) * s, oy + (mk[1] - by) * s, mk[2] * s)
        else: pill_ring(img, ox + (mk[0] - bx) * s, oy + (mk[1] - by) * s, ox + (mk[2] - bx) * s, oy + (mk[3] - by) * s)
    img.save(OUT + 'landscape/' + n)

def icon(raw, box, size, circle=False):
    im = shot(raw).crop(box).resize((size, size), Image.LANCZOS)
    if circle:
        m = Image.new('L', (size * 3, size * 3), 0); ImageDraw.Draw(m).ellipse((0, 0, size * 3 - 1, size * 3 - 1), fill=255)
        return im, m.resize((size, size), Image.LANCZOS)
    return im, rmask((size, size), size // 4)

def hero():
    img = background(1080, 1920)
    cy = caption(img, 'Both screens.', 'Zero ads.', 118, 990)
    sc = shot('p01_home.png', APP)
    top = cy + 62; ph = 1130
    phone(img, sc, 330, top, ph, 600)
    c = lambda x, y, r: (x - r, y - r, x + r, y + r)
    feats = [
        ('i01_rewind.png', c(360, 1515, 56), True, 'Rewind', 'Tap or hold to go back'),
        ('c03_menu.png', (172, 256, 272, 356), False, '20 save slots', 'Each with a snapshot'),
        ('p01_home.png', c(636, 1329, 52), False, 'ROM hacks', '.xdelta .bps .ups .ips'),
        ('c03_menu.png', c(220, 1262, 50), False, 'Record & replay', 'Clips with sound'),
        ('d04_layout.png', None, False, 'Screen layouts', 'Six ways to fit both'),
        ('c03_menu.png', c(220, 591, 50), False, 'Fast-forward', 'Skip the slow parts'),
        ('c03_menu.png', c(220, 927, 50), False, 'Cheats', 'Action Replay codes'),
        ('c03_menu.png', c(220, 1852, 50), False, 'Your controls', 'Themes & layouts'),
    ]
    xi, xt = 660, 764
    rowh = ph / len(feats)
    d = ImageDraw.Draw(img); ft, fs = font('Bold', 35), font('Medium', 26)
    for i, (raw, box, circ, t, s) in enumerate(feats):
        yc = top + rowh * (i + 0.5)
        if raw == 'd04_layout.png':
            ic = shot(raw).crop((189, 748, 288, 847)).resize((80, 80), Image.LANCZOS)   # layout preview badge
            img.paste(ic, (xi, int(yc - 40)), rmask((80, 80), 20))
        elif raw == 'c03_menu.png' and box == (172, 256, 272, 356):
            bg = Image.new('RGB', (80, 80), SURF2)
            em = shot(raw).crop((496, 258, 584, 326)).resize((62, 48), Image.LANCZOS)
            img.paste(bg, (xi, int(yc - 40)), rmask((80, 80), 20))
            img.paste(em, (xi + 9, int(yc - 24)))
        else:
            ic, m = icon(raw, box, 80, circle=circ)
            img.paste(ic, (xi, int(yc - 40)), m)
        d.text((xt, yc - 4), t, font=ft, fill=WHITE, anchor='ls')
        d.text((xt, yc + 6), s, font=fs, fill=DIM, anchor='lt')
    fc = font('Bold', 31)
    chips = [('No ads', ACCENT, (42, 20, 5)), ('One-time purchase', ACCENT2, (42, 20, 5)), ('Your games, your files', SURF2, WHITE)]
    widths = [fc.getlength(t) + 56 for t, _, _ in chips]; gap = 16
    x = (1080 - sum(widths) - gap * 2) / 2; y = top + ph + 64
    for (t, bg, fg), w in zip(chips, widths):
        pill(img, x, y, t, fc, bg, fg); x += w + gap
    d.text((540, y + 72 + 74), 'Plays your .nds files  ·  also inside .zip and .7z', font=font('SemiBold', 33), fill=DIM, anchor='mm')
    img.save(OUT + 'portrait/01_hero.png')

hero()
portrait('02_rewind.png', 'Made a mistake?', 'Just rewind.', 'i01_rewind.png', marks=[(360, 1515, 80)])
portrait('03_save_states.png', '20 save slots,', 'each with a snapshot', 'c07_load.png', box=(0, 0, 1080, 2340))
portrait('04_rom_hacks.png', 'ROM hacks in one tap', '.xdelta · .bps · .ups · .ips', 'p02_library.png', APP)
portrait('05_layouts.png', 'Six screen layouts', 'upright or sideways', 'd04_layout.png')
portrait('06_record.png', 'Record your best runs', 'or save the last 30 seconds', 'n02_rec.png', marks=[(42, 42, 273, 118)])
portrait('07_controls.png', 'Controls your way', 'themes, sizes, layouts', 'h01_sunset_editor.png')
portrait('08_stylus.png', 'Your finger', 'is the stylus', 'j03_firefly.png')

landscape('01_side_by_side.png', 'Built for both screens', 'side by side, nice and big', 'k02_after.png')
landscape('02_layouts.png', 'Six screen layouts', 'pick the one you like', 'k02_picker.png')
landscape('03_one_big.png', 'One big, one small', 'keep your eye on the action', 'k04_onebig.png')
landscape('04_full.png', 'Go full size', 'buttons float over the game', 'k03_full.png')
landscape('05_rom_hacks.png', 'ROM hacks play', 'just like any other game', 'l01_aurora.png')
landscape('06_record.png', 'Record with sound', 'and share your best moments', 'l03_rec.png', marks=[(42, 42, 273, 118)])
landscape('07_menu.png', 'Everything one tap away', 'save, load, speed, cheats', 'k00_menu.png')
landscape('08_one_screen.png', 'One screen at a time', 'swap them with one tap', 'k05_one.png')

def sheet(folder, cols, tw, th, name):
    files = sorted(f for f in os.listdir(OUT + folder) if f[0].isdigit())
    rows = (len(files) + cols - 1) // cols
    s = Image.new('RGB', (cols * tw + (cols + 1) * 16, rows * th + (rows + 1) * 16), (230, 226, 222))
    for i, f in enumerate(files):
        s.paste(Image.open(OUT + folder + '/' + f).resize((tw, th), Image.LANCZOS), (16 + (i % cols) * (tw + 16), 16 + (i // cols) * (th + 16)))
    s.save(OUT + name)
sheet('portrait', 4, 270, 480, 'contact_sheet_portrait.png')
sheet('landscape', 4, 384, 216, 'contact_sheet_landscape.png')
print('ok')
