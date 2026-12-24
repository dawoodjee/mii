# Paints the app icon, "mii" cut from thick moss. Needs numpy and Pillow.
# Run: python3 scripts/icon.py web
import sys
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

out = sys.argv[1]
S = 1536
k = S / 512
rng = np.random.default_rng(5)

# The letters, on a 512 grid: square-shouldered, with softly rounded corners
shape = Image.new('L', (512, 512))
d = ImageDraw.Draw(shape)
d.rounded_rectangle([54, 182, 284, 300], 52, fill=255)
for x in (54, 140, 226):
    d.rounded_rectangle([x, 230, x + 58, 392], 9, fill=255)
d.rectangle([54, 182, 90, 240], fill=255)
for x in (112, 198):  # the two openings
    d.rounded_rectangle([x, 232, x + 28, 420], 13, fill=0)
for x in (312, 396):
    d.rounded_rectangle([x, 186, x + 60, 392], 9, fill=255)
    d.rounded_rectangle([x - 1, 110, x + 61, 168], 24, fill=255)
inside = np.asarray(shape) > 127

# How far each point is from the edge, and which way the edge lies
core = inside.copy()
core[1:-1, 1:-1] = inside[1:-1, 1:-1] & inside[:-2, 1:-1] & inside[2:, 1:-1] & inside[1:-1, :-2] & inside[1:-1, 2:]
edge = np.argwhere(inside & ~core)[:, ::-1].astype('float32')
grid = np.argwhere(inside)[:, ::-1].astype('float32')
near, dist = np.empty_like(grid), np.empty(len(grid), 'float32')
for s in range(0, len(grid), 4000):
    D = ((grid[s:s + 4000, None] - edge[None]) ** 2).sum(2)
    j = D.argmin(1)
    near[s:s + 4000], dist[s:s + 4000] = edge[j], np.sqrt(D[np.arange(len(j)), j])

def smooth(cell):
    n = 512 // cell + 3
    im = Image.fromarray((rng.random((n, n)) * 255).astype('uint8')).resize((n * cell, n * cell), Image.BICUBIC)
    return np.asarray(im)[:512, :512] / 255
clump = smooth(16) * .5 + smooth(6) * .5

def ramp(v, c):
    c = np.array(c, float)
    t = np.clip(v, 0, 1) * (len(c) - 1)
    j = np.minimum(t.astype(int), len(c) - 2)
    return (c[j] * (1 - (t - j)[:, None]) + c[j + 1] * (t - j)[:, None]).astype(int)
FACE = [(14, 40, 4), (30, 74, 8), (52, 110, 14), (84, 148, 26), (130, 190, 52)]
RIM = [(40, 98, 8), (72, 146, 16), (112, 186, 34), (156, 216, 66), (206, 242, 128)]

img = Image.new('RGB', (S, S), (255, 255, 255))
glow = shape.resize((S, S), Image.BICUBIC).filter(ImageFilter.GaussianBlur(7 * k)).point(lambda p: int(p * .3))
img.paste((120, 160, 90), (0, int(5 * k)), glow)
img.paste((30, 74, 8), (0, 0), shape.resize((S, S), Image.BICUBIC))
dr = ImageDraw.Draw(img)

def blades(pick, colours, tone, ang, length, width):
    p = (grid[pick] + rng.random((len(pick), 2))) * k
    dx, dy = np.cos(ang) * length * k, np.sin(ang) * length * k
    low, top = ramp(tone * .72, colours), ramp(tone * 1.1, colours)
    w = max(2, round(width * k))
    bend = rng.normal(0, .18, len(pick))
    for (x, y), a, b, c, e, f in zip(p, dx, dy, low, top, bend):
        mx, my = x + a * .55 - b * f, y + b * .55 + a * f
        dr.line([x, y, mx, my], fill=tuple(c), width=w)
        dr.line([mx, my, x + a, y + b], fill=tuple(e), width=max(1, w - 1))

BAND = 12  # how wide the bright side of the letters is
def rim(count, lo, hi, length):
    pool = np.flatnonzero((dist >= lo) & (dist <= hi))
    pick = rng.choice(pool, count)
    v = near[pick] - grid[pick] + rng.normal(0, .6, (count, 2))
    ang = np.arctan2(v[:, 1], v[:, 0]) + rng.normal(0, .42, count)
    # lit from the upper left, and brighter towards the tips
    facing = -.45 * np.cos(ang) - .75 * np.sin(ang)
    g = grid[pick].astype(int)
    tone = .5 + .17 * facing + .3 * (clump[g[:, 1], g[:, 0]] - .5) + rng.normal(0, .12, count)
    blades(pick, RIM, tone, ang, length * (.55 + .75 * rng.random(count)), .8)

rim(17000, 0, 5, 9.5)
rim(17000, 3, BAND, 8.5)
pool = np.flatnonzero(dist + rng.normal(0, 2.2, len(dist)) > BAND - 1)
pick = rng.choice(pool, 30000)
g = grid[pick].astype(int)
tone = .6 + .5 * (clump[g[:, 1], g[:, 0]] - .5) + rng.normal(0, .19, len(pick)) - .16 * np.clip((dist[pick] - BAND) / 10, 0, 1)
blades(pick, FACE, tone, rng.random(len(pick)) * 2 * np.pi, 2.6 + 2.8 * rng.random(len(pick)), .75)

for s in (512, 192):
    img.resize((s, s), Image.LANCZOS).save(f'{out}/mii-grass-{s}.png')
