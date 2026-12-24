# Paints the app icon, "mii" as a small moss garden. Needs numpy and Pillow.
# Run: python3 scripts/icon.py web
import sys
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

out = sys.argv[1]
S = 1536
k = S / 512
R = 31
rng = np.random.default_rng(int(sys.argv[2]) if len(sys.argv) > 2 else 5)
LIGHT = np.array([.52, -.62, .59])  # from the upper right

# The centre line of the letters, on a 512 grid
line = []
def leg(x, a, b): line.extend((x, y) for y in np.arange(a, b, 1.5))
def arch(a, b):
    r = (b - a) / 2
    line.extend((a + r - r * np.cos(t), 252 - r * 1.1 * np.sin(t)) for t in np.linspace(0, np.pi, 120))
leg(88, 252, 368); arch(88, 171); leg(171, 252, 368); arch(171, 254); leg(254, 252, 368)
leg(341, 218, 368); leg(427, 218, 368)
DOTS = [(341, 142), (427, 142)]
line = np.array(line)

def ramp(*c):
    c = np.array(c, float)
    def f(v):
        t = np.clip(v, 0, 1) * (len(c) - 1)
        j = np.minimum(t.astype(int), len(c) - 2)
        return c[j] * (1 - (t - j)[:, None]) + c[j + 1] * (t - j)[:, None]
    return f
DEEP = ramp((24, 36, 14), (44, 66, 22), (74, 102, 34), (110, 142, 50), (152, 180, 78))
CUSHION = ramp((26, 46, 14), (48, 80, 24), (80, 122, 38), (120, 164, 58), (172, 204, 100))
PURPLE = ramp((70, 16, 74), (122, 34, 124), (178, 66, 176), (226, 138, 222))

# White page, with one long shadow falling to the lower left
img = Image.new('RGB', (S, S), (253, 253, 251))
mask = Image.new('L', (S // 2, S // 2))
d = ImageDraw.Draw(mask)
for s in range(0, 58, 2):
    for x, y in line[::4]:
        d.ellipse([(x - R - s) * k / 2, (y - R + s * .55) * k / 2, (x + R - s) * k / 2, (y + R + s * .55) * k / 2], fill=95)
    for x, y in DOTS:
        d.ellipse([(x - 33 - s) * k / 2, (y - 33 + s * .55) * k / 2, (x + 33 - s) * k / 2, (y + 33 + s * .55) * k / 2], fill=95)
mask = mask.filter(ImageFilter.GaussianBlur(6 * k)).resize((S, S), Image.BICUBIC)
img.paste((104, 112, 96), (0, 0), mask)
dr = ImageDraw.Draw(img)

def fuzz(X, n, u, order_by, colours, length, width, spread=.5):
    """Short blades at X, leaning out along the surface normal n * u."""
    m = len(X)
    h = np.sqrt(np.clip(1 - u * u * .98, 0, 1))
    light = n[:, 0] * u * LIGHT[0] + n[:, 1] * u * LIGHT[1] + h * LIGHT[2]
    v = .3 + .55 * light + rng.normal(0, .08, m)
    ang = np.arctan2(n[:, 1] * u + rng.normal(0, spread, m) - .2, n[:, 0] * u + rng.normal(0, spread, m))
    ln = length * (.6 + .8 * rng.random(m))
    dark, lite = colours(v * .8).astype(int), colours(v * 1.12).astype(int)
    w = max(1, round(width * k))
    for j in np.argsort(order_by(h) + rng.random(m) * .15):
        x, y = X[j] * k
        dx, dy = np.cos(ang[j]) * ln[j] * k, np.sin(ang[j]) * ln[j] * k
        dr.line([x, y, x + dx * .6, y + dy * .6], fill=tuple(dark[j]), width=w + 1)
        dr.line([x + dx * .5, y + dy * .5, x + dx, y + dy], fill=tuple(lite[j]), width=w)

def shade(x, y, r, strength=110):
    """A soft contact shadow on the moss, under something that sits on it."""
    p = int(r * 2.2 * k)
    m = Image.new('L', (2 * p, 2 * p))
    ImageDraw.Draw(m).ellipse([p - r * k, p - r * k, p + r * k, p + r * k], fill=strength)
    m = m.filter(ImageFilter.GaussianBlur(r * .22 * k))
    img.paste((20, 30, 12), (int(x * k - p - r * .22 * k), int(y * k - p + r * .22 * k)), m)

def ball(x, y, r, colours=CUSHION, dense=20, length=3.4, width=.75):
    shade(x, y, r)
    dr.ellipse([(x - r * .93) * k, (y - r * .93) * k, (x + r * .93) * k, (y + r * .93) * k], fill=tuple(int(c) for c in colours(np.array([.18]))[0]))
    m = int(r * r * dense)
    a, u = rng.random(m) * 2 * np.pi, np.sqrt(rng.random(m))
    n = np.c_[np.cos(a), np.sin(a)]
    fuzz(np.array([x, y]) + n * (u * r)[:, None], n, u, lambda h: h, colours, length, width, .35)

def petals(x, y, r, count, dark, mid, lite, fat, turn=0., centre=None):
    """A rosette of leaves, or a flower: each petal has a light half and a dark half."""
    shade(x, y, r * .72, 120)
    for i in np.argsort([-np.sin(turn + 2 * np.pi * i / count) for i in range(count)])[::-1]:
        a = turn + 2 * np.pi * i / count + rng.normal(0, .08)
        q = r * rng.uniform(.86, 1.06)
        t = np.linspace(0, 1, 18)
        half = q * fat * np.sin(np.pi * t ** 1.35) ** .8
        ux, uy = np.cos(a), np.sin(a)
        side = lambda s: [((x + ux * q * p + s * -uy * w) * k, (y + uy * q * p + s * ux * w) * k) for p, w in zip(t, half)]
        L, M = side(1), side(-1)
        lit = (-uy) * LIGHT[0] + ux * LIGHT[1] > 0
        g = .5 + .5 * (ux * LIGHT[0] + uy * LIGHT[1])
        mix = lambda c1, c2, f: tuple(int(p * (1 - f) + q_ * f) for p, q_ in zip(c1, c2))
        dr.polygon(L + M[::-1], fill=mix(dark, mid, .3))
        inner = side(0)
        dr.polygon(L + inner[::-1], fill=mix(mid, lite, g) if lit else mix(dark, mid, .35 + .6 * g))
        dr.polygon(M + inner[::-1], fill=mix(dark, mid, .35 + .6 * g) if lit else mix(mid, lite, g))
    if centre:
        c = r * .15
        dr.ellipse([(x - c) * k, (y - c) * k, (x + c) * k, (y + c) * k], fill=centre)

def leaf(x, y, r, t=0.): petals(x, y, r, int(rng.integers(6, 8)), (44, 92, 26), (116, 178, 56), (196, 232, 120), .2, t)
def flower(x, y, r, t=0.): petals(x, y, r, 5, (150, 24, 98), (222, 66, 150), (250, 150, 204), .25, t, (250, 214, 120))
def pompom(x, y, r): ball(x, y, r, PURPLE, 34, 1.7, .7)

def twig(x, y, a, length):
    pts = [(x, y)]
    for _ in range(7):
        a += rng.normal(0, .22)
        pts.append((pts[-1][0] + np.cos(a) * length / 7, pts[-1][1] + np.sin(a) * length / 7))
    dr.line([(p * k, q * k) for p, q in pts], fill=(122, 66, 44), width=round(.9 * k), joint='curve')
    for p, q in pts[3::2]:
        b = rng.uniform(.9, 1.4)
        p, q = p + rng.normal(0, 1.6), q + rng.normal(0, 1.6)
        dr.ellipse([(p - b) * k, (q - b) * k, (p + b) * k, (q + b) * k], fill=(150, 78, 56))
        dr.ellipse([(p) * k, (q - b * .7) * k, (p + b * .6) * k, (q - b * .1) * k], fill=(214, 150, 116))

# 1. Low moss all over the strokes
for x, y in line[::3]:
    dr.ellipse([(x - R * .92) * k, (y - R * .92) * k, (x + R * .92) * k, (y + R * .92) * k], fill=(28, 40, 16))
N = 52000
i, a, q = rng.integers(0, len(line), N), rng.random(N) * 2 * np.pi, np.sqrt(rng.random(N)) * R
X = line[i] + np.c_[np.cos(a), np.sin(a)] * q[:, None]
C = line[::3]
D = np.concatenate([((X[s:s + 4000, None] - C[None]) ** 2).sum(2) for s in range(0, N, 4000)])
j = D.argmin(1)
dist = np.sqrt(D[np.arange(N), j])
fuzz(X, (X - C[j]) / np.maximum(dist, .1)[:, None], np.clip(dist / R, 0, 1), lambda h: h, DEEP, 4.6, 1)

# 2. Everything that grows on it, spaced so that nothing crowds
placed = []
def spots(count, r, reach, gap=1.):
    got = []
    for _ in range(4000):
        if len(got) == count: break
        a, q = rng.random() * 2 * np.pi, rng.random() * reach
        x, y = line[rng.integers(len(line))] + np.array([np.cos(a), np.sin(a)]) * q
        if np.sqrt(((line - (x, y)) ** 2).sum(1)).min() < reach * .25 and reach > 14: continue
        if all((x - p) ** 2 + (y - s) ** 2 > ((r + t) * gap) ** 2 for p, s, t in placed):
            placed.append((x, y, r)); got.append((x, y))
    return got
def outwards(x, y):
    c = line[((line - (x, y)) ** 2).sum(1).argmin()]
    return np.arctan2(y - c[1], x - c[0])

cushions = [(p, 17) for p in spots(9, 17, 17, .95)] + [(p, 12) for p in spots(12, 12, 21, .9)]
leaves, blooms, poms = spots(12, 13, 22, .8), spots(11, 9, 23, .8), spots(24, 5, 26, .85)
for x, y in spots(80, 2, 28, .7): twig(x, y, outwards(x, y) + rng.normal(0, .8), rng.uniform(9, 15))
for (x, y), r in cushions: ball(x, y, r * rng.uniform(.95, 1.12))
for x, y in DOTS: ball(x, y, 34)
for x, y in poms: pompom(x, y, rng.uniform(4.6, 6.4))
for x, y in leaves: leaf(x, y, rng.uniform(20, 24), rng.random() * 6)
for x, y in blooms: flower(x, y, rng.uniform(13, 16), rng.random() * 6)
# the dots of the i's: one in leaf, one in flower
leaf(325, 158, 19, .4); pompom(349, 168, 6); flower(357, 125, 13, .2); pompom(333, 121, 5)
flower(412, 131, 14, 1.); leaf(444, 155, 19, .9); pompom(420, 162, 6); pompom(441, 121, 5.5)

for s in (512, 192):
    img.resize((s, s), Image.LANCZOS).save(f'{out}/mii-garden-{s}.png')
