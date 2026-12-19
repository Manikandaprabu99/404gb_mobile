// Renders the four switchable launcher icons (Settings › Appearance › App icon) from the web app's
// public/icons/app/<id>.svg: adaptive layers, legacy PNGs and themed (monochrome) vectors per icon,
// the default ic_launcher set and splash from "portal", and the web app's PWA icons.
// Run with `npm run assets` (needs the web repo next to this one, or WEB_DIR) and commit the output.

import { mkdir, readFile, writeFile } from "node:fs/promises";
import path from "node:path";
import { fileURLToPath } from "node:url";
import sharp from "sharp";

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const res = path.join(root, "android", "app", "src", "main", "res");
const web = path.resolve(process.env.WEB_DIR ?? path.join(root, "..", "web"));
const sources = path.join(web, "public", "icons", "app");

export const ICONS = ["portal", "frames", "glitch", "orb"];
const DEFAULT_ICON = "portal";
const DENSITIES = { mdpi: 1, hdpi: 1.5, xhdpi: 2, xxhdpi: 3, xxxhdpi: 4 };
// The launcher shows the middle 72dp of the 108dp adaptive canvas.
const VISIBLE = 1024 * (72 / 108);

const fmt = (n) => {
  const s = n.toFixed(2);
  return s.includes(".") ? s.replace(/\.?0+$/, "") : s;
};

async function write(rel, data, base = res) {
  const out = path.join(base, rel);
  await mkdir(path.dirname(out), { recursive: true });
  await writeFile(out, data);
  console.log("wrote", path.relative(path.dirname(root), out));
}

async function png(svg, px) {
  return sharp(svg, { density: Math.max(72, (72 * px) / 1024) })
    .resize(px, px)
    .png({ compressionLevel: 9 })
    .toBuffer();
}

/** The visible middle of the canvas under a mask: a rounded square or a circle. */
async function legacy(svg, px, shape) {
  const crop = Math.round(VISIBLE);
  const offset = Math.round((1024 - VISIBLE) / 2);
  const full = await png(svg, 1024);
  const cropped = await sharp(full).extract({ left: offset, top: offset, width: crop, height: crop }).png().toBuffer();
  const mask =
    shape === "circle"
      ? `<svg xmlns="http://www.w3.org/2000/svg" width="${crop}" height="${crop}"><circle cx="${crop / 2}" cy="${crop / 2}" r="${crop / 2}"/></svg>`
      : `<svg xmlns="http://www.w3.org/2000/svg" width="${crop}" height="${crop}"><rect width="${crop}" height="${crop}" rx="${crop * 0.225}"/></svg>`;
  const masked = await sharp(cropped).composite([{ input: Buffer.from(mask), blend: "dest-in" }]).png().toBuffer();
  return sharp(masked).resize(px, px).png({ compressionLevel: 9 }).toBuffer();
}

// ---- monochrome (themed icon) vectors, in the same 1024 canvas ----

const circle = (cx, cy, r, ccw = false) =>
  `M${fmt(cx - r)},${fmt(cy)}A${fmt(r)},${fmt(r)} 0 1 ${ccw ? 1 : 0} ${fmt(cx + r)},${fmt(cy)}` +
  `A${fmt(r)},${fmt(r)} 0 1 ${ccw ? 1 : 0} ${fmt(cx - r)},${fmt(cy)}Z`;

function roundRect(x, y, w, h, r, ccw = false) {
  const a = `A${fmt(r)},${fmt(r)} 0 0 ${ccw ? 0 : 1} `;
  if (ccw) {
    return (
      `M${fmt(x + r)},${fmt(y)}${a}${fmt(x)},${fmt(y + r)}V${fmt(y + h - r)}${a}${fmt(x + r)},${fmt(y + h)}` +
      `H${fmt(x + w - r)}${a}${fmt(x + w)},${fmt(y + h - r)}V${fmt(y + r)}${a}${fmt(x + w - r)},${fmt(y)}Z`
    );
  }
  return (
    `M${fmt(x + r)},${fmt(y)}H${fmt(x + w - r)}${a}${fmt(x + w)},${fmt(y + r)}V${fmt(y + h - r)}${a}${fmt(x + w - r)},${fmt(y + h)}` +
    `H${fmt(x + r)}${a}${fmt(x)},${fmt(y + h - r)}V${fmt(y + r)}${a}${fmt(x + r)},${fmt(y)}Z`
  );
}

function ellipse(cx, cy, rx, ry, deg, steps = 28) {
  const t = (deg * Math.PI) / 180;
  const pts = Array.from({ length: steps }, (_, i) => {
    const a = (i / steps) * Math.PI * 2;
    const [x, y] = [rx * Math.cos(a), ry * Math.sin(a)];
    return `${fmt(cx + x * Math.cos(t) - y * Math.sin(t))},${fmt(cy + x * Math.sin(t) + y * Math.cos(t))}`;
  });
  return `M${pts.join("L")}Z`;
}

const attrs = (o, pad) =>
  Object.entries(o)
    .map(([k, v]) => `\n${pad}    android:${k}="${typeof v === "number" ? fmt(v) : v}"`)
    .join("");
const vPath = (o) => (pad) => `${pad}<path${attrs(o, pad)} />`;
const vClip = (d) => (pad) => `${pad}<clip-path${attrs({ pathData: d }, pad)} />`;
const vGroup = (o, children) => (pad) =>
  `${pad}<group${attrs(o, pad)}>\n${children.map((c) => c(pad + "    ")).join("\n")}\n${pad}</group>`;
const WHITE = "#FFFFFFFF";
const fill = (d, evenOdd = false) => vPath({ fillColor: WHITE, ...(evenOdd ? { fillType: "evenOdd" } : {}), pathData: d });

const MOUNTAINS = "M270,760L418,582Q440,556 462,582L548,682L598,626Q618,604 638,626L770,760Z";
const PIXELS = {
  "4": ["...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#."],
  "0": [".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."],
};

function pixelText(text, p) {
  const cols = text.length * 6 - 1;
  const [x0, y0] = [512 - (cols * p) / 2, 512 - (7 * p) / 2];
  let d = "";
  [...text].forEach((ch, i) =>
    PIXELS[ch].forEach((row, r) => {
      for (let c = 0; c < 5; c++) {
        if (row[c] !== "#") continue;
        let e = c;
        while (e < 5 && row[e] === "#") e++;
        d += `M${fmt(x0 + (i * 6 + c) * p)},${fmt(y0 + r * p)}h${fmt((e - c) * p)}v${p}h${fmt(-(e - c) * p)}Z`;
        c = e - 1;
      }
    })
  );
  return d;
}

const MONOCHROME = {
  portal: [
    vGroup({ name: "view" }, [vClip(circle(512, 512, 236)), fill(MOUNTAINS), fill(circle(596, 446, 42))]),
    fill(circle(512, 512, 300) + circle(512, 512, 236, true)),
  ],
  frames: [
    vGroup({ name: "back" }, [
      vClip("M-1024,-1024H2048V2048H-1024Z" + roundRect(302, 334, 420, 356, 74, true)),
      vGroup({ rotation: -14, pivotX: 512, pivotY: 512 }, [
        vPath({ fillColor: "#00000000", strokeColor: WHITE, strokeWidth: 26, pathData: roundRect(300, 330, 424, 364, 58) }),
      ]),
      vGroup({ rotation: 8, pivotX: 512, pivotY: 512 }, [
        vPath({ fillColor: "#00000000", strokeColor: WHITE, strokeWidth: 26, pathData: roundRect(306, 336, 412, 352, 56) }),
      ]),
    ]),
    fill(roundRect(322, 354, 380, 316, 58) + roundRect(346, 378, 332, 244, 34, true)),
    fill("M346,622L452,516Q470,498 488,516L560,588L600,552Q616,538 632,552L678,596L678,622Z" + circle(602, 448, 34)),
  ],
  glitch: [fill(pixelText("404", 33)), fill("M196,566h190v12h-190ZM670,404h170v10h-170Z")],
  orb: [
    fill(
      circle(512, 512, 282) +
        ellipse(420, 380, 96, 50, -32) +
        "M272,640C356,598 440,712 540,668C640,628 700,610 752,634L752,658C700,634 640,652 540,692C440,736 356,622 272,664Z",
      true
    ),
  ],
};

const vectorXml = (body) => `<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by scripts/generate-app-icons.mjs. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="1024"
    android:viewportHeight="1024">
${body.map((node) => node("    ")).join("\n")}
</vector>
`;

const adaptiveXml = (name) => `<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by scripts/generate-app-icons.mjs. -->
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background"/>
    <foreground android:drawable="@mipmap/${name}_foreground"/>
    <monochrome android:drawable="@drawable/${name}_monochrome"/>
</adaptive-icon>
`;

/** One PNG inside an .ico container (every current browser reads PNG-compressed icons). */
function ico(pngs) {
  const header = Buffer.alloc(6 + 16 * pngs.length);
  header.writeUInt16LE(0, 0);
  header.writeUInt16LE(1, 2);
  header.writeUInt16LE(pngs.length, 4);
  let offset = header.length;
  pngs.forEach(({ px, data }, i) => {
    const at = 6 + 16 * i;
    header.writeUInt8(px >= 256 ? 0 : px, at);
    header.writeUInt8(px >= 256 ? 0 : px, at + 1);
    header.writeUInt16LE(1, at + 4);
    header.writeUInt16LE(32, at + 6);
    header.writeUInt32LE(data.length, at + 8);
    header.writeUInt32LE(offset, at + 12);
    offset += data.length;
  });
  return Buffer.concat([header, ...pngs.map((p) => p.data)]);
}

async function main() {
  for (const id of ICONS) {
    const svg = await readFile(path.join(sources, `${id}.svg`));
    const names = id === DEFAULT_ICON ? [`ic_launcher_${id}`, "ic_launcher"] : [`ic_launcher_${id}`];
    for (const [dpi, k] of Object.entries(DENSITIES)) {
      const foreground = await png(svg, Math.round(108 * k));
      const square = await legacy(svg, Math.round(48 * k), "square");
      const round = await legacy(svg, Math.round(48 * k), "circle");
      for (const name of names) {
        await write(`mipmap-${dpi}/${name}_foreground.png`, foreground);
        await write(`mipmap-${dpi}/${name}.png`, square);
        await write(`mipmap-${dpi}/${name}_round.png`, round);
      }
    }
    for (const name of names) {
      await write(`drawable/${name}_monochrome.xml`, vectorXml(MONOCHROME[id]));
      if (name !== "ic_launcher") {
        await write(`mipmap-anydpi-v26/${name}.xml`, adaptiveXml(name));
        await write(`mipmap-anydpi-v26/${name}_round.xml`, adaptiveXml(name));
      }
    }
  }

  const brand = await readFile(path.join(sources, `${DEFAULT_ICON}.svg`));
  // Splash: the round icon in the middle of a transparent 288dp canvas (192dp visible circle).
  for (const [dpi, k] of Object.entries(DENSITIES)) {
    const canvas = Math.round(288 * k);
    const size = Math.round(178 * k);
    const icon = await legacy(brand, size, "circle");
    const splash = await sharp({ create: { width: canvas, height: canvas, channels: 4, background: { r: 0, g: 0, b: 0, alpha: 0 } } })
      .composite([{ input: icon, left: Math.round((canvas - size) / 2), top: Math.round((canvas - size) / 2) }])
      .png({ compressionLevel: 9 })
      .toBuffer();
    await write(`drawable-${dpi}/splash_icon.png`, splash);
  }

  // Web app: install icons, favicon and the SVG brand.
  const icons = path.join(web, "public");
  await write("icons/icon-192.png", await legacy(brand, 192, "square"), icons);
  await write("icons/icon-512.png", await legacy(brand, 512, "square"), icons);
  await write("icons/icon-maskable-512.png", await png(brand, 512), icons);
  await write("icons/apple-touch-icon.png", await sharp(await png(brand, 1024)).extract({ left: 120, top: 120, width: 784, height: 784 }).resize(180, 180).png().toBuffer(), icons);
  await write(
    "favicon.ico",
    ico(await Promise.all([32, 48].map(async (px) => ({ px, data: await legacy(brand, px, "circle") })))),
    icons
  );
  const body = brand.toString("utf8").replace(/^<svg[^>]*>/, "").replace(/<\/svg>\s*$/, "");
  const clip = `<clipPath id="tile"><rect x="171" y="171" width="682" height="682" rx="154"/></clipPath>`;
  await write(
    "icons/brand.svg",
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="171 171 682 682"><defs>${clip}</defs><g clip-path="url(#tile)">${body}</g></svg>\n`,
    icons
  );
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
