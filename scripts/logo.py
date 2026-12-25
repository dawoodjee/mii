"""Draws the logo: "mii" in soft, frosted green, with all three letters the same height.

Each letter is a round tube along a few lines. The distance to those lines gives its height at every point, the height
gives which way the surface faces, and that gives the light. Run: python3 scripts/logo.py   (needs numpy, scipy, Pillow)
"""

import numpy as np
from PIL import Image
from scipy.ndimage import gaussian_filter

R = 30  # half the thickness of a letter
WIDTH, HEIGHT = 424, 192

LIGHT, MID, DEEP = (np.array(c) / 255 for c in ((172, 240, 190), (62, 208, 140), (0, 184, 120)))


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
    foot, r = HEIGHT - R, 47
    a, b, c = R, R + 2 * r, R + 4 * r
    left = np.minimum(arch(x, y, a + r, R + r, r), segment(x, y, a, R + r, a, foot))
    right = np.minimum(arch(x, y, b + r, R + r, r), segment(x, y, c, R + r, c, foot))
    m = join(np.minimum(left, segment(x, y, b, R + r, b, foot)), right)
    d = m
    for i in (WIDTH - R - 86, WIDTH - R):
        d = np.minimum(d, np.minimum(np.hypot(x - i, y - R), segment(x, y, i, 2 * R + 11 + R, i, foot)))
    return d


def mix(a, b, t):
    return a + (b - a) * t[..., None]


def render(size, across, background=(252, 251, 249), over=3):
    """The logo in a picture of [size], [across] of its width. No background gives a transparent one."""
    w, h = size[0] * over, size[1] * over
    scale = w * across / WIDTH
    py, px = np.mgrid[0:h, 0:w].astype(np.float32)
    x, y = (px + 0.5 - w / 2) / scale + WIDTH / 2, (py + 0.5 - h / 2) / scale + HEIGHT / 2
    d = letters(x, y)
    inside = np.clip((R - d) * scale + 0.5, 0, 1)

    q = np.clip(letters(x, y, blend) / R, 0, 1)
    z = R * (1 - q**2.4) ** (1 / 2.4)
    z = gaussian_filter(z, 2.2 * scale)
    grain = gaussian_filter(np.random.default_rng(1).standard_normal(z.shape).astype(np.float32), 0.8 * scale)
    z = z + grain / grain.std() * 0.035
    gy, gx = np.gradient(z, 1 / scale)
    n = 1 / np.sqrt(1 + gx**2 + gy**2)
    nx, ny = -gx * n, -gy * n

    # Light passes through at the upper left, and the colour deepens to the lower right.
    t = np.clip(0.60 * y / HEIGHT + 0.50 * x / WIDTH, 0, 1)
    color = np.where((t < 0.42)[..., None], mix(LIGHT, MID, np.clip(t / 0.42, 0, 1)), mix(MID, DEEP, np.clip((t - 0.42) / 0.33, 0, 1)))
    diffuse = np.clip(-0.42 * nx - 0.55 * ny + 0.72 * n, 0, 1)
    color = color * (0.90 + 0.15 * diffuse)[..., None]
    # Thin edges let the light through, most of all on the side away from it.
    edge = (1 - n) ** 1.6
    away = np.clip(0.5 + 0.6 * (nx + ny), 0.15, 1)
    color = mix(color, np.array([0.60, 0.95, 0.74]), np.clip(1.5 * edge * away, 0, 0.85))
    shine = np.clip(-0.40 * nx - 0.50 * ny + 0.77 * n, 0, 1) ** 16
    color = np.clip(color + 0.14 * shine[..., None], 0, 1)

    def shadow(dx, dy, blur, strength):
        body = np.clip((R - letters(x - dx, y - dy)) * scale + 0.5, 0, 1)
        return gaussian_filter(body, blur * scale) * strength

    near, far = shadow(4, 6, 6, 0.40), shadow(9, 13, 13, 0.20)
    if background:
        ground = np.ones((h, w, 3)) * np.array(background) / 255
        ground = mix(ground, np.array([0.45, 0.52, 0.47]), far)
        ground = mix(ground, np.array([0.38, 0.78, 0.56]), near)
        out = mix(ground, color, inside)
    else:
        alpha = 1 - (1 - inside) * (1 - near) * (1 - far)
        under = mix(np.ones((h, w, 3)) * np.array([0.45, 0.52, 0.47]), np.array([0.38, 0.78, 0.56]), near / np.maximum(near + far, 1e-6))
        out = np.dstack([mix(under, color, inside), alpha])
    return Image.fromarray((np.clip(out, 0, 1) * 255).round().astype(np.uint8)).resize(size, Image.LANCZOS)


if __name__ == "__main__":
    for size in (512, 192):
        render((size, size), 0.74).save(f"web/mii-soft-{size}.png")
    render((720, 400), 0.80, background=None).save("web/mii-logo.webp", quality=90)
