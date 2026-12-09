#!/usr/bin/env node
// Converts the sky data of the Plooum website (frontend/js/sky-data.js and frontend/js/sky-deep-data.js of the SiteWeb
// repository) into the JSON asset app/src/main/assets/sky/sky-data.json read by the app, and copies the Milky Way map
// (frontend/vendor/celestial/milkyway.png) into app/src/main/assets/sky/milkyway.png.
//
// Usage: node scripts/convert-sky-data.mjs [path/to/SiteWeb]   (default: ../SiteWeb)
//
// The data comes from d3-celestial (https://github.com/ofrohn/d3-celestial, BSD-3-Clause, (c) Olaf Frohn) and from
// the IMO Working List of Meteor Showers; the French names were added for Plooum. See NOTICE and assets/LICENSES.
//
// Output:
//   stars:              [[ra, dec, mag]]          J2000 degrees, magnitude <= 4.5
//   constellationLines: [[[ra, dec], ...]]        polylines of the 88 constellations
//   constellationNames: [[nameFr, ra, dec]]       label positions, French names resolved here (see frName below)
//   meteorShowers:      [[nameFr, solarLon, zhr]] peak solar longitude in degrees, ZHR at the peak
//   deepSky:            [[id, nameFr, kind, ra, dec, mag, major, minor, pa]]  kind: galaxy, globular, open or nebula;
//                       sizes in arcminutes, position angle in degrees; brightest first (Messier to magnitude 7 and
//                       the other bright objects of d3-celestial, 65 in all)
// milkyway.png: equirectangular map of the Milky Way, 2 px per degree, RA 0 on the left, north up, gray level =
// number of the 5 contours of d3-celestial's mw.json covering the pixel.
import { copyFileSync, readFileSync, writeFileSync, mkdirSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const site = resolve(process.argv[2] || join(here, "..", "..", "SiteWeb"));
const source = join(site, "frontend", "js", "sky-data.js");
readFileSync(source);   // fail early with a clear error when the path is wrong
const data = await import(pathToFileURL(source).href);
const deepSource = join(site, "frontend", "js", "sky-deep-data.js");
const deep = await import(pathToFileURL(deepSource).href);
const milkyWay = join(site, "frontend", "vendor", "celestial", "milkyway.png");

// Port of frName (frontend/js/sky-astro.js): the names hold U+2005 spaces, and "Compass" appears twice (Circinus,
// then Pyxis at RA 132).
const frName = (name, ra) => {
  const plain = name.replace(/\s/g, " ");
  const key = plain === "Compass" && ra < 180 ? "Compass (Pyxis)" : plain;
  const fr = data.CONSTELLATION_NAMES_FR[key];
  if (!fr) throw new Error(`No French name for ${JSON.stringify(plain)}`);
  return fr;
};

const round = v => Math.round(v * 1000) / 1000;
const out = {
  source: "d3-celestial (BSD-3-Clause, (c) Olaf Frohn), IMO meteor showers; French names from Plooum",
  stars: data.STARS.map(([ra, dec, mag]) => [round(ra), round(dec), mag]),
  constellationLines: data.CONSTELLATION_LINES.map(poly => poly.map(([ra, dec]) => [round(ra), round(dec)])),
  constellationNames: data.CONSTELLATION_NAMES.map(([name, ra, dec]) => [frName(name, ra), round(ra), round(dec)]),
  meteorShowers: data.METEOR_SHOWERS.map(([name, lon, zhr]) => [data.METEOR_SHOWER_NAMES_FR[name] || name, lon, zhr]),
  deepSky: deep.DEEP_SKY.map(([id, name, kind, ra, dec, mag, major, minor, pa]) =>
    [id, name, kind, round(ra), round(dec), mag, major, minor, pa]),
};
const kinds = new Set(out.deepSky.map(o => o[2]));
for (const k of kinds) if (!["galaxy", "globular", "open", "nebula"].includes(k)) throw new Error(`Unknown kind ${k}`);

const target = join(here, "..", "app", "src", "main", "assets", "sky", "sky-data.json");
mkdirSync(dirname(target), { recursive: true });
writeFileSync(target, JSON.stringify(out) + "\n");
copyFileSync(milkyWay, join(dirname(target), "milkyway.png"));
console.log(`${target}: ${out.stars.length} stars, ${out.constellationLines.length} lines, `
  + `${out.constellationNames.length} names, ${out.meteorShowers.length} meteor showers, ${out.deepSky.length} deep-sky objects`
  + `; milkyway.png copied`);
