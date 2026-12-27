"""Draws the logo: "mii" in glossy moss green, with all letters the same height and the same fade, pale above and green below.

Each letter is a round tube along a few lines. The distance to those lines gives its height at every point, the height
gives which way the surface faces, and that gives the light. Run: python3 scripts/logo.py   (needs numpy, scipy, Pillow)
"""

import numpy as np
from PIL import Image
from scipy.ndimage import gaussian_filter

R = 33  # half the thickness of a letter
ARCH = 46  # the radius of the two arches of the m
GAP, DOT = 20, 8  # between letters, and between an i and its dot
WIDTH, HEIGHT = 2 * R + 4 * ARCH + 2 * (2 * R + GAP), 192

CREAM, TINT, MID, DEEP = (np.array(c, float) for c in ((236, 242, 212), (178, 218, 158), (118, 184, 104), (78, 152, 82)))
FADE = [(0, TINT), (0.10, (CREAM + TINT) / 2), (0.20, CREAM), (0.28, CREAM), (0.46, TINT), (0.66, MID), (0.88, DEEP), (1, DEEP)]
PAPER, SHADE = np.array((251.0, 250, 248)), np.array((120.0, 134, 124))
ORANGE, LIGHT, DARK = (np.array(c, float) for c in ((244, 119, 11), (247, 153, 54), (196, 62, 0)))


def segment(x, y, x1, y1, x2, y2):
    t = np.clip(((x - x1) * (x2 - x1) + (y - y1) * (y2 - y1)) / ((x2 - x1) ** 2 + (y2 - y1) ** 2 + 1e-9), 0, 1)
    return np.hypot(x - x1 - t * (x2 - x1), y - y1 - t * (y2 - y1))


def arch(x, y, cx, cy, r):
    ends = np.minimum(np.hypot(x - cx + r, y - cy), np.hypot(x - cx - r, y - cy))
    return np.where(y <= cy, np.abs(np.hypot(x - cx, y - cy) - r), ends)


def blend(a, b, k=9):
    """The smaller of two distances, with a soft seam where the tubes meet."""
    h = np.clip(0.5 + 0.5 * (b - a) / k, 0, 1)
    return b * (1 - h) + a * h - k * h * (1 - h)


def letters(x, y, join=np.minimum):
    """How far each point is from the middle line of the nearest letter."""
    top, foot = R + ARCH, HEIGHT - R
    a, b, c = R, R + 2 * ARCH, R + 4 * ARCH
    left = np.minimum(arch(x, y, a + ARCH, top, ARCH), segment(x, y, a, top, a, foot))
    right = np.minimum(arch(x, y, b + ARCH, top, ARCH), segment(x, y, c, top, c, foot))
    d = join(np.minimum(left, segment(x, y, b, top, b, foot)), right)
    for i in (WIDTH - 3 * R - GAP, WIDTH - R):
        d = np.minimum(d, np.minimum(np.hypot(x - i, y - R), segment(x, y, i, 3 * R + DOT, i, foot)))
    return d


def mix(a, b, t):
    return a + (b - a) * t[..., None]


def render(size, across, clear=False, over=2, tile=None):
    """The logo in a picture of [size], [across] of its width, on paper or on a [clear] background.

    With [tile] it is on orange, lit from the top left, as on adam.dawoodjee.com. The tile is that part of the picture.
    """
    w, h = size[0] * over, size[1] * over
    scale = w * across / WIDTH
    py, px = np.mgrid[0:h, 0:w].astype(np.float32)
    x, y = (px + 0.5 - w / 2) / scale + WIDTH / 2, (py + 0.5 - h / 2) / scale + HEIGHT / 2
    noise = np.random.default_rng(2)

    q = np.clip(letters(x, y, blend) / R, 0, 1)
    z = gaussian_filter(R * (1 - q**2.3) ** (1 / 2.3), 2.4 * scale)
    gy, gx = np.gradient(z, 1 / scale)
    n = 1 / np.sqrt(1 + gx**2 + gy**2)
    nx, ny = -gx * n, -gy * n

    color = np.stack([np.interp(y / HEIGHT, [at for at, _ in FADE], [c[i] for _, c in FADE]) for i in range(3)], -1)
    pale = np.clip((color.mean(-1) - 110) / 110, 0, 1)
    color = color * (0.80 + 0.24 * np.clip(-0.40 * nx - 0.52 * ny + 0.76 * n, 0, 1))[..., None]
    # At the rim the pale part turns green, and the green part glows on the side where the light leaves it.
    rim = np.clip(1.25 * (1 - n) ** 1.25, 0, 0.75)
    color = mix(color, TINT * 0.97, rim * pale)
    color = mix(color, MID * 0.55 + np.array((190, 255, 215)) * 0.45, rim * np.clip(0.45 + 0.7 * (nx + ny), 0.1, 1) * (1 - pale))
    shine = np.clip(-0.46 * nx - 0.56 * ny + 0.69 * n, 0, 1)
    grain = gaussian_filter(noise.standard_normal(z.shape).astype(np.float32), 1.1 * scale)
    color = mix(color, 255.0, np.clip(shine**38 * 0.42 * (1 + grain / grain.std() * 0.10), 0, 1) + shine**9 * 0.07)

    def body(dx=0, dy=0):
        return np.clip((R - letters(x - dx, y - dy)) * scale + 0.5, 0, 1)

    far = gaussian_filter(body(14, 16), 15 * scale) * 0.22
    near = gaussian_filter(body(6, 8), 7 * scale) * 0.40 * (0.35 + 0.65 * np.clip((y - 60) / 90, 0, 1))
    inside = body()
    glow = MID * 0.8 + 40
    if tile:
        u, v = ((p + 0.5 - full / 2) / (full * tile) + 0.5 for p, full in ((px, w), (py, h)))
        light = 0.08 * np.logaddexp(0, (1.25 - 0.9 * u - 1.35 * v) / 0.08)
        under = mix(mix(ORANGE, LIGHT, np.minimum(light, 1.15)), DARK, np.clip(far * 0.6 + near * 0.8, 0, 1))
    if tile:
        out = mix(under, color, inside)
    elif clear:
        alpha = 1 - (1 - inside) * (1 - near) * (1 - far)
        under = mix(np.ones((h, w, 3)) * SHADE, glow, near / np.maximum(near + far, 1e-6))
        out = np.dstack([mix(under, color, inside), alpha * 255])
    else:
        out = mix(mix(mix(np.ones((h, w, 3)) * PAPER, SHADE, far), glow, near), color, inside)
    out += noise.uniform(-0.5, 0.5, (h, w, 1))  # keeps the soft shadow free of visible steps
    return Image.fromarray(np.clip(out.round(), 0, 255).astype(np.uint8)).resize(size, Image.LANCZOS)


if __name__ == "__main__":
    for size in (512, 192):
        render((size, size), 0.76).save(f"web/mii-moss-{size}.png")
    render((720, 400), 0.80, clear=True).save("web/mii-moss.webp", quality=90)
    # The native apps: on the login screen, and on orange as the icon. Android shows only the middle two thirds of its
    # picture, in a shape that each maker chooses.
    render((540, 300), 0.80, clear=True).save("native/ui/logo.webp", quality=85)
    render((1024, 1024), 0.795, tile=1).save("native/ios/Mii/Assets.xcassets/AppIcon.appiconset/icon.png")
    render((432, 432), 0.53, tile=2 / 3).save("native/android/src/main/res/mipmap-xxxhdpi/icon_front.png")
