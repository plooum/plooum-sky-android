#!/usr/bin/env node
// Converts the world map of the world-atlas package (https://github.com/topojson/world-atlas, ISC, (c) Michael
// Bostock; made from Natural Earth, public domain) into the binary asset app/src/main/assets/world/world-map.bin
// drawn by the position picker.
//
// Usage: node scripts/convert-world-map.mjs path/to/world-atlas   (the unpacked package, which holds
//        countries-50m.json; npm pack world-atlas@2.0.2 gives it)
//
// Output, big-endian (java.io.DataInputStream):
//   magic "PSKW", version int (1)
//   land:  int ringCount, then per ring (the countries, for the fill): int pointCount, then
//          pointCount x (short lon100, short lat100)
//   lines: int lineCount, then per line the same; coastlines and borders, each arc once
// Coordinates are degrees x 100 (0.01 degree, about 1 km), consecutive duplicates removed. Longitudes are continuous
// along each ring or line, so they may pass +-180 (up to about +-190): the map is drawn repeated every 360 degrees.
import { readFileSync, writeFileSync, mkdirSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
if (!process.argv[2]) {
  console.error("Usage: node scripts/convert-world-map.mjs path/to/world-atlas");
  process.exit(1);
}
const atlas = resolve(process.argv[2]);
const out = join(here, "..", "app", "src", "main", "assets", "world", "world-map.bin");

/** The absolute arcs of a topology, in degrees. */
function decodeArcs(topo) {
  const [sx, sy] = topo.transform.scale;
  const [tx, ty] = topo.transform.translate;
  return topo.arcs.map((arc) => {
    let x = 0;
    let y = 0;
    return arc.map(([dx, dy]) => {
      x += dx;
      y += dy;
      return [x * sx + tx, y * sy + ty];
    });
  });
}

/** A ring from its arc indexes (~i is arc i reversed); each next arc starts where the last ended. */
function ring(indexes, arcs) {
  const points = [];
  for (const i of indexes) {
    const arc = i >= 0 ? arcs[i] : arcs[~i].slice().reverse();
    points.push(...(points.length ? arc.slice(1) : arc));
  }
  return points;
}

/** The rings of a Polygon or MultiPolygon geometry. */
function rings(geometry, arcs) {
  if (geometry.type === "Polygon") return geometry.arcs.map((r) => ring(r, arcs));
  if (geometry.type === "MultiPolygon") return geometry.arcs.flatMap((p) => p.map((r) => ring(r, arcs)));
  return [];
}

/**
 * Makes the longitudes continuous: a line that crosses the antimeridian (Russia, Fiji: world-atlas does not cut
 * them) goes on past +-180 instead of jumping to the other side of the map.
 */
function unwrap(points) {
  const out = [];
  let offset = 0;
  for (const [lon, lat] of points) {
    const prev = out[out.length - 1];
    if (prev) {
      const d = lon + offset - prev[0];
      if (d > 180) offset -= 360;
      else if (d < -180) offset += 360;
    }
    out.push([lon + offset, lat]);
  }
  return out;
}

/** Shifts a line by whole turns so that it is centred on the map (an unwrapped line may start a turn away). */
function recenter(points) {
  let min = Infinity;
  let max = -Infinity;
  for (const [lon] of points) {
    min = Math.min(min, lon);
    max = Math.max(max, lon);
  }
  const shift = -360 * Math.round((min + max) / 2 / 360);
  return shift ? points.map(([lon, lat]) => [lon + shift, lat]) : points;
}

/** A ring that goes all around the pole (Antarctica) is closed through the pole, so that it fills the right side. */
function closeAroundPole(r) {
  const first = r[0];
  const last = r[r.length - 1];
  if (Math.abs(last[0] - first[0]) < 180) return r;
  const pole = r.reduce((sum, p) => sum + p[1], 0) < 0 ? -90 : 90;
  return [...r, [last[0], pole], [first[0], pole]];
}

/** Degrees x 100, consecutive duplicates removed. */
function quantize(points) {
  const q = [];
  for (const [lon, lat] of points) {
    const p = [Math.round(lon * 100), Math.round(lat * 100)];
    const last = q[q.length - 1];
    if (!last || last[0] !== p[0] || last[1] !== p[1]) q.push(p);
  }
  return q;
}

const countries = JSON.parse(readFileSync(join(atlas, "countries-50m.json"), "utf8"));
const arcs = decodeArcs(countries);

const landRings = countries.objects.countries.geometries
  .flatMap((g) => rings(g, arcs))
  .map((r) => quantize(closeAroundPole(recenter(unwrap(r)))))
  .filter((r) => r.length >= 3);
// Every arc of the countries is a coastline or a border, drawn once.
const lines = arcs.map((a) => quantize(recenter(unwrap(a)))).filter((l) => l.length >= 2);

const all = [...landRings, ...lines];
// Only the edge added along a pole may run across the map.
const jump = (p, q) => Math.abs(p[0] - q[0]) > 18000 && !(Math.abs(p[1]) === 9000 && p[1] === q[1]);
const jumps = all.filter((r) => r.some((p, i) => i > 0 && jump(p, r[i - 1]))).length;
if (jumps) throw new Error(`${jumps} lines still jump across the map`);
const widest = all.flat().reduce((m, p) => Math.max(m, Math.abs(p[0])), 0);
if (widest > 32767) throw new Error(`longitude ${widest / 100} does not fit in a short`);

const points = all.reduce((n, r) => n + r.length, 0);
const buf = Buffer.alloc(16 + all.length * 4 + points * 4);
let at = buf.write("PSKW", 0, "latin1");
at = buf.writeInt32BE(1, at);
for (const list of [landRings, lines]) {
  at = buf.writeInt32BE(list.length, at);
  for (const r of list) {
    at = buf.writeInt32BE(r.length, at);
    for (const [lon, lat] of r) {
      at = buf.writeInt16BE(lon, at);
      at = buf.writeInt16BE(lat, at);
    }
  }
}
mkdirSync(dirname(out), { recursive: true });
writeFileSync(out, buf.subarray(0, at));
console.log(`${out}: ${landRings.length} land rings, ${lines.length} lines, ${points} points, widest ${widest / 100}°, ${at} bytes`);
