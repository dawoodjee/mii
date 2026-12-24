// Draws the app icon: a mossy "m" with a face. Run it after changing the drawing: node scripts/icon.mjs
import { chromium } from '@playwright/test';

let seed = 7;
const random = () => (seed = (seed * 16807) % 2147483647) / 2147483647;

// The m as points along its three legs and two arches, on a 512 by 512 square.
const points = [];
const leg = (x) => { for (let y = 236; y <= 330; y += 10) points.push([x, y]); };
const arch = (from, to) => {
  const r = (to - from) / 2;
  for (let a = 0; a <= 180; a += 8) points.push([from + r - r * Math.cos((a * Math.PI) / 180), 236 - 76 * Math.sin((a * Math.PI) / 180)]);
};
leg(142); points.reverse(); arch(142, 256); leg(256); points.push(...points.slice(-10).reverse()); arch(256, 370); leg(370);

const tuft = (spread, size, color) => points.flatMap(([x, y]) => [0, 1].map(() => {
  const a = random() * 2 * Math.PI;
  return `<circle cx="${(x + Math.cos(a) * spread).toFixed(1)}" cy="${(y + Math.sin(a) * spread).toFixed(1)}" r="${(size * (0.75 + random() * 0.5)).toFixed(1)}" fill="${color}"/>`;
})).join('');
const solid = (width, color) => `<path d="M${points.map((p) => p.map((n) => n.toFixed(1)).join(' ')).join('L')}" stroke="${color}" stroke-width="${width}" stroke-linecap="round" stroke-linejoin="round" fill="none"/>`;
const sprout = (x, y, lean, h) => `<path d="M${x} ${y}q${lean / 4} ${-h * 0.6} ${lean} ${-h}" stroke="#56603c" stroke-width="7" fill="none" stroke-linecap="round"/>
  <ellipse cx="${x + lean}" cy="${y - h - 8}" rx="10" ry="14" transform="rotate(${lean} ${x + lean} ${y - h - 8})" fill="#c98f3c"/>`;
const eye = (x) => `<circle cx="${x}" cy="196" r="29" fill="#fafbf6"/><circle cx="${x + 4}" cy="199" r="16" fill="#2b2d26"/><circle cx="${x + 10}" cy="192" r="6" fill="#fafbf6"/>`;

const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 512 512">
  <rect width="512" height="512" fill="#d3dcb4"/>
  <g transform="translate(256 276) scale(1.06) translate(-256 -240)">
  ${sprout(182, 134, -14, 36)}${sprout(212, 130, 10, 48)}${sprout(322, 130, 12, 36)}
  ${tuft(36, 13, '#56603c')}${solid(80, '#56603c')}${tuft(27, 13, '#74853f')}${solid(64, '#74853f')}${tuft(24, 5, '#9aac55')}
  ${eye(200)}${eye(312)}
  <path d="M234 226q22 26 44 0" stroke="#2b2d26" stroke-width="10" fill="none" stroke-linecap="round"/>
  </g>
</svg>`;

const browser = await chromium.launch();
for (const size of [192, 512]) {
  const page = await browser.newPage({ viewport: { width: size, height: size } });
  await page.setContent(`<style>body{margin:0}svg{display:block;width:${size}px}</style>${svg}`);
  await page.screenshot({ path: `web/moss-${size}.png` });
}
await browser.close();
