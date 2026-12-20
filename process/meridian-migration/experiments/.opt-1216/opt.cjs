var __create = Object.create;
var __defProp = Object.defineProperty;
var __getOwnPropDesc = Object.getOwnPropertyDescriptor;
var __getOwnPropNames = Object.getOwnPropertyNames;
var __getProtoOf = Object.getPrototypeOf;
var __hasOwnProp = Object.prototype.hasOwnProperty;
var __export = (target, all) => {
  for (var name in all)
    __defProp(target, name, { get: all[name], enumerable: true });
};
var __copyProps = (to, from, except, desc) => {
  if (from && typeof from === "object" || typeof from === "function") {
    for (let key of __getOwnPropNames(from))
      if (!__hasOwnProp.call(to, key) && key !== except)
        __defProp(to, key, { get: () => from[key], enumerable: !(desc = __getOwnPropDesc(from, key)) || desc.enumerable });
  }
  return to;
};
var __toESM = (mod, isNodeMode, target) => (target = mod != null ? __create(__getProtoOf(mod)) : {}, __copyProps(
  // If the importer is in node compatibility mode or this is not an ESM
  // file that has been converted to a CommonJS file using a Babel-
  // compatible transform (i.e. "__esModule" has not been set), then set
  // "default" to the CommonJS "module.exports" for node compatibility.
  isNodeMode || !mod || !mod.__esModule ? __defProp(target, "default", { value: mod, enumerable: true }) : target,
  mod
));
var __toCommonJS = (mod) => __copyProps(__defProp({}, "__esModule", { value: true }), mod);

// <stdin>
var stdin_exports = {};
__export(stdin_exports, {
  buildRouteFitBytes: () => buildRouteFitBytes,
  buildRouteGeoJson: () => buildRouteGeoJson,
  buildRouteGpxXml: () => buildRouteGpxXml,
  degToSemicircles: () => degToSemicircles,
  exportRouteToFile: () => exportRouteToFile,
  generateAutoNavigationCuePoints: () => generateAutoNavigationCuePoints,
  truncateUtf8Bytes: () => truncateUtf8Bytes
});
module.exports = __toCommonJS(stdin_exports);
var import_fs = __toESM(require("fs"));
var import_node_path = __toESM(require("node:path"));
var import_fitsdk = require("@garmin/fitsdk");

// src/shared/geodesic.ts
var EARTH_RADIUS_M = 63710088e-1;
var DEG_TO_RAD = Math.PI / 180;
function fastHaversineMeters(lon1, lat1, lon2, lat2) {
  if (lon1 === lon2 && lat1 === lat2) return 0;
  const dLat = (lat2 - lat1) * DEG_TO_RAD;
  const dLon = (lon2 - lon1) * DEG_TO_RAD;
  const rLat1 = lat1 * DEG_TO_RAD;
  const rLat2 = lat2 * DEG_TO_RAD;
  const sinDLat = Math.sin(dLat * 0.5);
  const sinDLon = Math.sin(dLon * 0.5);
  const a = sinDLat * sinDLat + Math.cos(rLat1) * Math.cos(rLat2) * sinDLon * sinDLon;
  const c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0, 1 - a)));
  return EARTH_RADIUS_M * c;
}
function wrapLongitude(value) {
  return value >= -180 && value <= 180 ? value : value - 360 * Math.floor((value + 180) / 360);
}
function longitudeAt(a, b, fraction) {
  return wrapLongitude(a + wrapLongitude(b - a) * fraction);
}

// src/shared/elevation-quality.ts
function isValidElevation(value) {
  return typeof value === "number" && Number.isFinite(value) && value >= -450 && value <= 9e3;
}
function alongTrack(line) {
  const d = new Float64Array(line.length);
  for (let i = 1; i < line.length; i++) {
    const a = line[i - 1], b = line[i];
    d[i] = d[i - 1] + fastHaversineMeters(a[0], a[1], b[0], b[1]);
  }
  return d;
}
function* elevationRuns(line, edges) {
  let start = -1;
  for (let i = 0; i <= line.length; i++) {
    const valid = line[i]?.[2] !== void 0;
    if (start >= 0 && (!valid || edges?.has(i))) {
      yield { start, end: i - 1 };
      start = -1;
    }
    if (start < 0 && valid) start = i;
  }
}
function pointAtDistance(line, d, start, end, at) {
  if (at <= d[start]) return line[start];
  if (at >= d[end]) return line[end];
  while (end - start > 1) {
    const mid = start + end >>> 1;
    if (d[mid] < at) start = mid;
    else end = mid;
  }
  if (d[end] === at) return line[end];
  const a = line[start], b = line[end], t = (at - d[start]) / (d[end] - d[start]);
  return [longitudeAt(a[0], b[0], t), a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t];
}
function extremeSlope(line, d, a, b) {
  for (let i = a; i <= b; i++) {
    const z = line[i][2];
    if (i > a) {
      const change = Math.abs(z - line[i - 1][2]);
      if (change >= 6 && change > 0.35 * (d[i] - d[i - 1])) return true;
    }
    for (const width of [50, 100]) {
      for (const x of [d[i] - width, d[i] + width]) {
        if (x < d[a] || x > d[b]) continue;
        if (Math.abs(pointAtDistance(line, d, a, b, x)[2] - z) > width * 0.3) return true;
      }
    }
  }
  return false;
}
function unsupportedGrade(line, d, i, start, end) {
  const length2 = d[i] - d[i - 1];
  if (Math.round(length2) < 200) return false;
  const slope = (line[i][2] - line[i - 1][2]) / length2;
  if (Math.abs(slope) <= 0.2) return false;
  for (const step of [-1, 1]) {
    const anchor = step < 0 ? i - 1 : i;
    for (let j = anchor + step; j >= start && j <= end; j += step) {
      const span = d[j] - d[anchor];
      const change = line[j][2] - line[anchor][2];
      if (Math.abs(span) < 20 || Math.abs(span) < 50 && Math.abs(change) < 5) continue;
      const ratio = change / span / slope;
      if (ratio >= 0.75 && ratio <= 1 / 0.75) return false;
      break;
    }
  }
  return true;
}
function sparseExcursion(line, d, a, peak, b, unsupported) {
  const [x, y] = line[a], [u, v] = line[b];
  if (fastHaversineMeters(x, y, u, v) < 0.9 * (d[b] - d[a])) return false;
  let sparseLeft = 0, sparseRight = 0, dominant = false;
  let leftError = 0, rightError = 0;
  for (let j = a + 1; j <= b; j++) {
    const anchor = j <= peak ? a : b;
    const relief = line[peak][2] - line[anchor][2];
    const expected = line[anchor][2] + relief * (d[j] - d[anchor]) / (d[peak] - d[anchor]);
    const error = Math.abs((line[j][2] - expected) / relief);
    if (j <= peak) leftError = Math.max(leftError, error);
    else rightError = Math.max(rightError, error);
    const span = d[j] - d[j - 1];
    if (span < 100) continue;
    if (j <= peak) sparseLeft += span;
    else sparseRight += span;
    if (unsupported.has(j) && Math.abs(line[j][2] - line[j - 1][2]) >= 0.6 * Math.abs(relief)) dominant = true;
  }
  return dominant && Math.min(leftError, rightError) > 0.1 && sparseLeft >= 0.5 * (d[peak] - d[a]) && sparseRight >= 0.5 * (d[b] - d[peak]);
}
function assessElevations(coords, unknown, protectedEdges = unknown?.protectedEdges, d = alongTrack(coords)) {
  let line = coords;
  let unsupported;
  function replace(i, z) {
    if (line === coords) line = coords.slice();
    const [lon, lat] = coords[i];
    line[i] = z === void 0 ? [lon, lat] : [lon, lat, z];
  }
  for (let i = 0; i < coords.length; i++) {
    if (coords[i].length > 2 && !isValidElevation(coords[i][2])) replace(i);
  }
  const barrier = protectedEdges?.size ? /* @__PURE__ */ new Set([...unknown ?? [], ...protectedEdges]) : unknown;
  for (const { start, end } of elevationRuns(line, barrier)) {
    for (let i = start + 1; i < end; i++) {
      const left = d[i] - d[i - 1], right = d[i + 1] - d[i];
      if (Math.max(left, right) > 150) continue;
      const a = line[i - 1][2], b = line[i + 1][2], z = line[i][2];
      const jump = Math.min(Math.abs(z - a), Math.abs(z - b));
      if ((z - a) * (z - b) <= 0 || Math.abs(a - b) > Math.max(1.5, 0.15 * (left + right))) continue;
      if (jump >= 6 && Math.abs(z - a) > 0.35 * left && Math.abs(z - b) > 0.35 * right || Math.min(left, right) < 3 && jump > 2 && jump > Math.abs(b - a)) {
        replace(i, left + right > 0 ? a + (b - a) * left / (left + right) : a);
      }
    }
    for (let i = start + 1; i <= end; i++) {
      if (!unsupportedGrade(line, d, i, start, end)) continue;
      unsupported ??= /* @__PURE__ */ new Set();
      unsupported.add(i);
    }
    for (let i = start + 1; i < end; i++) {
      const z = line[i][2];
      if (z === void 0 || line[i - 1][2] === void 0) continue;
      const sign = Math.sign(z - line[i - 1][2]);
      if (!sign || sign * (line[i + 1][2] - z) > 0) continue;
      const shoulder = (step, span) => {
        let best = i;
        for (let j = i + step; j >= start && j <= end && Math.abs(d[j] - d[i]) <= span; j += step) {
          const h = line[j][2];
          if (h === void 0) break;
          const change = sign * (line[best][2] - h);
          if (change < -2) break;
          if (sign * (z - line[best][2]) >= 18 && change <= 0.05 * Math.abs(d[j] - d[best])) break;
          if (change > 0) best = j;
        }
        return best;
      };
      const excursion = (a2, b2, wide) => {
        if (b2 - a2 < 3 || a2 === i || b2 === i) return false;
        const left = line[a2][2], right = line[b2][2];
        const prominence = Math.min(sign * (z - left), sign * (z - right));
        if (prominence < (wide ? 40 : 18) || Math.abs(left - right) > Math.max(6, 0.35 * prominence)) return false;
        return wide ? sparseExcursion(line, d, a2, i, b2, unsupported) : extremeSlope(line, d, a2, b2);
      };
      let a = shoulder(-1, 400), b = shoulder(1, 400);
      if (!excursion(a, b, false)) {
        if (!unsupported?.has(i) && !unsupported?.has(i + 1)) continue;
        a = shoulder(-1, 1500);
        b = shoulder(1, 1500);
        if (!excursion(a, b, true)) continue;
      }
      for (let j = a + 1; j < b; j++) replace(j);
      i = b;
    }
  }
  if (unsupported && unknown) for (const edge of unknown) unsupported.add(edge);
  return { line, d, unknown, gradeGaps: unsupported ?? unknown };
}

// src/shared/route-ferry.ts
function ferryStatus(path2) {
  if (path2.mode === "ferry") return "manual";
  let status;
  for (const part of path2.parts ?? []) {
    if (!part.ferry) continue;
    const { startIndex, endIndex } = part;
    if (part.source === "direct" || !Number.isInteger(startIndex) || !Number.isInteger(endIndex) || startIndex < 0 || endIndex <= startIndex || endIndex >= path2.coordinates.length) return "unknown";
    if (part.ferry.bicycle !== "allowed" && part.ferry.bicycle !== "dismount") return "unknown";
    if (!status || part.ferry.bicycle === "dismount") status = part.ferry.bicycle;
  }
  if (!status && path2.warning?.includes("\u8DEF\u7EBF\u542B\u8F6E\u6E21")) return "unknown";
  return status;
}

// src/shared/route-choices.ts
var ROUTE_LEG_LIMIT_M = 25e4;
function isCyclingMode(mode) {
  return mode === "cycle-main" || mode === "cycle-low-climb" || mode === "cycle-shortest" || mode === "cycle-frontage";
}
function lacksRoutingCoverage(issue) {
  return issue?.code === "missing-map" || issue?.code === "outside-coverage";
}

// src/shared/route-projection.ts
var BLOCK = 64;
var indexes = /* @__PURE__ */ new WeakMap();
var length = (a, b) => fastHaversineMeters(a[0], a[1], b[0], b[1]);
function blocks(line) {
  const hit = indexes.get(line);
  if (hit) return hit;
  const data = new Float64Array(Math.ceil((line.length - 1) / BLOCK) * 5);
  let prefix = 0;
  for (let j = 0, start = 0; j < data.length; j += 5, start += BLOCK) {
    let x0 = Infinity, x1 = -Infinity, y0 = Infinity, y1 = -Infinity;
    data[j + 4] = prefix;
    for (let i = start; i <= Math.min(start + BLOCK, line.length - 1); i++) {
      const [x, y] = line[i];
      x0 = Math.min(x0, x);
      x1 = Math.max(x1, x);
      y0 = Math.min(y0, y);
      y1 = Math.max(y1, y);
      if (i > start) prefix += length(line[i - 1], line[i]);
    }
    data[j] = x0;
    data[j + 1] = y0;
    data[j + 2] = x1;
    data[j + 3] = y1;
  }
  indexes.set(line, data);
  return data;
}
function projectLine(line, lon, lat, start = 0, end = line.length - 1, preferredM) {
  let best = Infinity, distanceM = 0, snappedLon = lon, snappedLat = lat, segmentEndIndex = 0, fraction = 0;
  const cos = Math.max(0.1, Math.cos(lat * DEG_TO_RAD));
  const scan = (lo, hi, offset) => {
    for (let i = lo + 1; i <= hi; i++) {
      const a = line[i - 1], b = line[i];
      const dx = wrapLongitude(b[0] - a[0]) * cos, dy = b[1] - a[1];
      const sq = dx * dx + dy * dy;
      if (!sq) continue;
      const px = wrapLongitude(lon - a[0]) * cos, py = lat - a[1];
      const t = Math.max(0, Math.min(1, (px * dx + py * dy) / sq));
      const x = longitudeAt(a[0], b[0], t), y = a[1] + t * dy;
      const gap = (wrapLongitude(lon - x) * cos) ** 2 + (lat - y) ** 2;
      const meters = length(a, b), along = offset + meters * t;
      const tied = preferredM !== void 0 && Math.abs(gap - best) <= 1e-18;
      if (tied ? Math.abs(along - preferredM) < Math.abs(distanceM - preferredM) : gap < best || gap === best && i < segmentEndIndex) {
        best = gap;
        distanceM = along;
        snappedLon = x;
        snappedLat = y;
        segmentEndIndex = i;
        fraction = t;
      }
      offset += meters;
    }
    return offset;
  };
  if (end - start <= BLOCK * 2) {
    scan(start, end, 0);
  } else {
    const data = blocks(line);
    const first = Math.floor(start / BLOCK) * 5, limit = Math.ceil(end / BLOCK) * 5;
    let origin = data[first + 4];
    for (let i = first / 5 * BLOCK; i < start; i++) origin += length(line[i], line[i + 1]);
    const gap = (i) => {
      const a = data[i], b = data[i + 2];
      const dx = b - a > 180 || lon >= a && lon <= b ? 0 : Math.min(Math.abs(wrapLongitude(a - lon)), Math.abs(wrapLongitude(b - lon))) * cos;
      const dy = Math.max(data[i + 1] - lat, 0, lat - data[i + 3]);
      return dx * dx + dy * dy;
    };
    let near = Infinity, at = first;
    for (let i = first; i < limit; i += 5) {
      const d = gap(i);
      if (d < near) {
        near = d;
        at = i;
      }
    }
    const visit = (i) => {
      const lo = i / 5 * BLOCK;
      scan(Math.max(start, lo), Math.min(lo + BLOCK, end), i === first ? 0 : data[i + 4] - origin);
    };
    visit(at);
    for (let i = first; i < limit; i += 5) if (i !== at && gap(i) <= best + 1e-18) visit(i);
  }
  return { distanceM, snappedLon, snappedLat, segmentEndIndex, fraction, gap: best };
}

// src/shared/elevation-gain.ts
function elevationGain(line, gaps, start, end, gains) {
  const band = 1.5;
  let ascentM = 0, descentM = 0;
  let anchor = start, peak = start, direction = 0;
  let low = start, high = start;
  function commitPeak() {
    if (!direction || peak <= anchor) return;
    const delta = line[peak][2] - line[anchor][2];
    if (delta > 0) ascentM += delta;
    else descentM -= delta;
    if (gains) {
      let extreme = line[anchor][2];
      for (let i = anchor + 1; i <= peak; i++) {
        const z = line[i][2];
        if (direction * (z - extreme) > 0) {
          gains[i] = z - extreme;
          extreme = z;
        }
      }
    }
    anchor = peak;
  }
  for (let i = start; i <= end; i++) {
    const z = line[i][2];
    if (i === start || gaps?.has(i) || !Number.isFinite(z) || !Number.isFinite(line[i - 1][2])) {
      commitPeak();
      direction = 0;
      anchor = peak = low = high = i;
    } else if (!direction) {
      if (z < line[low][2]) low = i;
      if (z > line[high][2]) high = i;
      if (line[high][2] - line[low][2] > band) {
        direction = i === high ? 1 : -1;
        anchor = direction === 1 ? low : high;
        peak = i;
      }
    } else {
      const step = direction * (z - line[peak][2]);
      if (step > 0) peak = i;
      else if (step < -band) {
        commitPeak();
        peak = i;
        direction = -direction;
      }
    }
  }
  commitPeak();
  return { ascentM, descentM };
}

// src/shared/geo.ts
var RAD_TO_DEG = 180 / Math.PI;
var ROAD_JOIN_M = 2;
var ROUTE_LEG_LIMIT_MESSAGE = "\u5355\u6BB5\u8D85\u8FC7 250 km\uFF0C\u5EFA\u8BAE\u8BBE\u7F6E\u66F4\u5BC6\u96C6\u7684\u9014\u7ECF\u70B9";
function bearingRadians(lon1, lat1, lon2, lat2) {
  const phi1 = lat1 * DEG_TO_RAD;
  const phi2 = lat2 * DEG_TO_RAD;
  const dLambda = (lon2 - lon1) * DEG_TO_RAD;
  const y = Math.sin(dLambda) * Math.cos(phi2);
  const x = Math.cos(phi1) * Math.sin(phi2) - Math.sin(phi1) * Math.cos(phi2) * Math.cos(dLambda);
  return Math.atan2(y, x);
}
function computeGeodesicLengthMeters(coords) {
  if (coords.length < 2) return 0;
  let total = 0;
  for (let i = 1; i < coords.length; i++) {
    total += fastHaversineMeters(coords[i - 1][0], coords[i - 1][1], coords[i][0], coords[i][1]);
  }
  return total;
}
function sumGain({ line, unknown }, start, end, gains) {
  return elevationGain(line, unknown, start, end, gains);
}
function heightCursor(line, d, start, end) {
  let lo = start;
  return (t) => {
    if (t <= d[start]) return line[start][2];
    if (t >= d[end]) return line[end][2];
    while (lo + 1 < end && d[lo + 1] < t) lo++;
    if (d[lo + 1] === t) return line[lo + 1][2];
    const z = line[lo][2];
    return z + (line[lo + 1][2] - z) * ((t - d[lo]) / (d[lo + 1] - d[lo]));
  };
}
function sampleTrack({ line, d, gradeGaps }) {
  const samples = line.map(([lon, lat, ele], i) => ({ distanceM: d[i], lon, lat, ele: ele ?? NaN, gradePct: null }));
  for (const { start, end } of elevationRuns(line, gradeGaps)) {
    const width = Math.min(50, d[end] - d[start]);
    if (width < 3) continue;
    const from = heightCursor(line, d, start, end);
    const initial = pointAtDistance(line, d, start, end, d[start] + width)[2];
    for (let i = start + 1; i <= end; i++) {
      const x = Math.max(d[start], d[i] - width);
      const to = d[i] - d[start] >= width ? line[i][2] : initial;
      samples[i].gradePct = (to - from(x)) * 100 / width;
    }
  }
  return samples;
}
function analyzeElevations(coords, unknown, distances) {
  const track = assessElevations(coords, unknown, unknown?.protectedEdges, distances);
  const gains = new Float64Array(coords.length);
  const totals = sumGain(track, 0, coords.length - 1, gains);
  return { line: track.line, gradeGaps: track.gradeGaps, gains, ...totals, samples: sampleTrack(track), risks: steepIntervals(track) };
}
function exceedsSegmentLimit(leg) {
  if (!isCyclingMode(leg.mode)) return false;
  if (leg.limitExceededM != null) return true;
  if (leg.distanceM <= ROUTE_LEG_LIMIT_M) return false;
  const cuts = leg.mergedBreaks;
  if (!cuts?.length || cuts.length > (leg.viaCoords?.length ?? 0)) return true;
  let start = 0, total = 0;
  for (const end of [...cuts, leg.coordinates.length - 1]) {
    if (!Number.isInteger(end) || end <= start || end >= leg.coordinates.length) return true;
    const meters = computeGeodesicLengthMeters(leg.coordinates.slice(start, end + 1));
    if (!Number.isFinite(meters) || meters <= 0 || Math.round(meters) > ROUTE_LEG_LIMIT_M) return true;
    total += meters;
    start = end;
  }
  const tolerance = (cuts.length + 1) * 0.5 + cuts.length * 2;
  return Math.abs(total - leg.distanceM) > tolerance;
}
function completedRouteParts(leg) {
  if (leg.mode === "transfer" || leg.isPending || leg.coordinates.length < 2) return [];
  const cycling = isCyclingMode(leg.mode);
  if (exceedsSegmentLimit(leg)) return [];
  if (leg.parts?.length) {
    return leg.parts.filter((part) => (!cycling || part.source !== "direct") && Number.isInteger(part.startIndex) && Number.isInteger(part.endIndex) && part.startIndex >= 0 && part.endIndex > part.startIndex && part.endIndex < leg.coordinates.length);
  }
  if (cycling && leg.isDirectFallback) return [];
  return [{ startIndex: 0, endIndex: leg.coordinates.length - 1 }];
}
function hasProhibitedCrossing(leg) {
  return leg.routingIssue?.code === "blocked-crossing" || leg.risks?.some((r) => r.access === "prohibited");
}
function navigationExportIssue(legs) {
  if (!legs.length) return "\u8BF7\u5148\u89C4\u5212\u8DEF\u7EBF";
  if (legs.every((leg) => leg.mode === "transfer")) return "\u4EC5\u6709\u975E\u9A91\u884C\u63A5\u7EED\uFF0C\u6CA1\u6709\u53EF\u5BFC\u51FA\u7684\u9A91\u884C\u8DEF\u6BB5";
  if (legs.some((leg) => leg.isPending)) return "\u8DEF\u7EBF\u4ECD\u6709\u672A\u5B8C\u6210\u7684\u5206\u6BB5\uFF0C\u8BF7\u5148\u5B8C\u6210\u7B97\u8DEF";
  if (legs.some(exceedsSegmentLimit)) {
    return ROUTE_LEG_LIMIT_MESSAGE;
  }
  if (legs.some((leg) => leg.routingIssue?.code === "blocked-ferry")) {
    return "\u8F6E\u6E21\u672A\u5141\u8BB8\u666E\u901A\u81EA\u884C\u8F66\u767B\u8239\uFF0C\u8BF7\u7ED5\u884C\u6216\u4F7F\u7528 GeoJSON \u4FDD\u5B58\u8349\u7A3F";
  }
  if (legs.some(hasProhibitedCrossing)) {
    return "\u8DEF\u7EBF\u5305\u542B\u660E\u786E\u7981\u9A91\u7684\u8DEF\u6BB5\uFF0C\u8BF7\u7ED5\u884C\u6216\u4F7F\u7528 GeoJSON \u4FDD\u5B58\u8349\u7A3F";
  }
  for (const leg of legs) {
    const status = ferryStatus(leg);
    if (status === "manual") return "\u624B\u7ED8\u6C34\u4E0A\u6BB5\u7F3A\u5C11\u5B9E\u9645\u6E21\u7EBF\uFF0C\u8BF7\u6539\u7528\u9A91\u884C\u7B97\u8DEF\u6216\u7528 GeoJSON \u4FDD\u5B58\u8349\u7A3F";
  }
  if (legs.some((leg) => isCyclingMode(leg.mode) && lacksRoutingCoverage(leg.routingIssue))) {
    return "\u8DEF\u7EBF\u7F3A\u5C11\u90E8\u5206\u5730\u533A\u7684\u8DEF\u7F51\uFF0C\u8BF7\u5728\u300C\u7B97\u8DEF\u4E0E\u7F13\u5B58\u300D\u8865\u9F50\u540E\u91CD\u7B97";
  }
  if (legs.some((leg) => leg.mode !== "transfer" && leg.coordinates.length < 2)) {
    return "\u8DEF\u7EBF\u6709\u672A\u63A5\u901A\u7684\u5206\u6BB5\uFF0C\u8BF7\u5148\u91CD\u7B97\u8BE5\u6BB5";
  }
  if (legs.some((leg) => isCyclingMode(leg.mode) && (leg.isDirectFallback || leg.parts?.some((part) => part.source === "direct")))) {
    return "\u8DEF\u7EBF\u5B58\u5728\u672A\u7ECF\u7B97\u8DEF\u786E\u8BA4\u7684\u9A91\u884C\u76F4\u8FDE\uFF0C\u8BF7\u5148\u91CD\u7B97\u8BE5\u6BB5\uFF0C\u6216\u4F7F\u7528 GeoJSON \u4FDD\u5B58\u8349\u7A3F";
  }
  for (let i = 1; i < legs.length; i++) {
    const previous = legs[i - 1], current = legs[i];
    if (![previous, current].every((leg) => isCyclingMode(leg.mode))) continue;
    const end = previous.coordinates.at(-1), start = current.coordinates[0];
    if (!end || !start) return "\u9A91\u884C\u8DEF\u7EBF\u7F3A\u5C11\u8DEF\u6BB5\uFF0C\u8BF7\u91CD\u65B0\u7B97\u8DEF";
    const distance = fastHaversineMeters(end[0], end[1], start[0], start[1]);
    if (distance > ROAD_JOIN_M) return `\u7B2C ${i + 1} \u4E2A\u9014\u7ECF\u70B9\u4E24\u4FA7\u9053\u8DEF\u672A\u63A5\u901A\uFF08${distance < 3 ? (Math.ceil(distance * 100) / 100).toFixed(2) : Math.round(distance)} \u7C73\uFF09\uFF0C\u8BF7\u8C03\u6574\u70B9\u4F4D\u540E\u91CD\u7B97`;
  }
  return void 0;
}
function steepIntervals({ line, d, gradeGaps }) {
  const risks = [];
  const width = 100, threshold = 8;
  for (const { start, end } of elevationRuns(line, gradeGaps)) {
    if (d[end] - d[start] < 199.5) continue;
    const point = (x2) => pointAtDistance(line, d, start, end, x2);
    let first = 0, last = 0, peak = 0, sign = 0, cursor = start;
    const flush = () => {
      if (!sign) return;
      while (cursor < end && d[cursor + 1] <= first) cursor++;
      let tail = cursor;
      while (tail < end && d[tail] < last) tail++;
      const below = (i) => sign * (line[i][2] - line[i - 1][2]) * 100 < (threshold - 1e-8) * (d[i] - d[i - 1]);
      const from = first, to = last;
      while (cursor < tail && d[cursor + 1] <= from + width && below(cursor + 1)) first = d[++cursor];
      while (tail > cursor && d[tail - 1] >= to - width && below(tail)) last = d[--tail];
      const length2 = last - first;
      const a = point(first), b = point(last), change = b[2] - a[2];
      const average = sign * change * 100 / length2;
      if (Math.round(length2) >= 200 && average >= threshold - 1e-8) {
        const coordinates = [a];
        for (let i = cursor + 1; i <= end && d[i] < last; i++) coordinates.push(line[i]);
        coordinates.push(b);
        const distanceM = Math.round(length2);
        risks.push({
          kind: "steep",
          label: `${sign > 0 ? "\u9661\u4E0A\u5761" : "\u9661\u4E0B\u5761"} ${average.toFixed(1)}% \xB7 ${distanceM} m`,
          distanceM,
          averageGradePct: +average.toFixed(1),
          maxGradePct: +peak.toFixed(1),
          elevationChangeM: change,
          startOffsetM: first,
          coordinates
        });
      }
      sign = peak = 0;
    };
    const left = heightCursor(line, d, start, end), right = heightCursor(line, d, start, end);
    const grade = (t) => (right(t + width) - left(t)) * 100 / width;
    const limit = d[end] - width;
    let x = d[start], g = grade(x), u = start + 1, v = start + 1;
    const include = (dir, y, h) => {
      const p = dir * g, q = dir * h;
      if (Math.max(p, q) < threshold - 1e-8 || Math.min(p, q) > 35) return;
      const crossing = (at) => x + (y - x) * (at - p) / (q - p);
      const a = p < threshold - 1e-8 ? crossing(threshold) : p > 35 ? crossing(35) : x;
      const b = q < threshold - 1e-8 ? crossing(threshold) : q > 35 ? crossing(35) : y;
      if (a > b) return;
      if (sign && (dir !== sign || a - last > 150)) flush();
      if (!sign) first = a;
      sign = dir;
      last = b + width;
      peak = Math.max(peak, Math.min(35, Math.max(p, q)));
    };
    while (v < end && d[v] <= d[start] + width) v++;
    while (x < limit) {
      const y = Math.min(d[u], d[v] - width, limit);
      if (u < end && d[u] <= y) u++;
      if (v < end && d[v] - width <= y) v++;
      if (y <= x) continue;
      const h = grade(y);
      if (Math.max(Math.abs(g), Math.abs(h)) >= threshold - 1e-8) {
        const firstSign = g <= h ? -1 : 1;
        include(firstSign, y, h);
        include(-firstSign, y, h);
      }
      if (Math.abs(h) > 35) flush();
      x = y;
      g = h;
    }
    flush();
  }
  return risks;
}
function computeRiskKey(risk) {
  const coords = risk.coordinates;
  if (!coords || coords.length === 0) {
    return `${risk.kind}|${risk.label}`;
  }
  const first = coords[0];
  const last = coords[coords.length - 1] ?? first;
  return `${risk.kind}|${first[0].toFixed(4)},${first[1].toFixed(4)}|${last[0].toFixed(4)},${last[1].toFixed(4)}`;
}

// src/shared/route-measurements.ts
var measured = /* @__PURE__ */ new WeakMap();
function analyzeRoute(legs) {
  const cached = measured.get(legs);
  if (cached) return cached;
  const result = {
    legs: [],
    ranges: [],
    profiles: [],
    distanceM: 0,
    ascentM: 0,
    descentM: 0,
    partialElevation: false
  };
  const normalized = legs.map((leg) => ({
    ...leg,
    coordinates: leg.coordinates.slice(),
    risks: (leg.risks ?? []).filter((r) => r.kind !== "steep")
  }));
  let originalM = 0, chartM = 0;
  let chain = [], sections = [];
  let distances = [];
  let gaps = /* @__PURE__ */ new Set(), protectedEdges = /* @__PURE__ */ new Set();
  const finish = () => {
    if (!chain.length) return;
    const edges = Object.assign(gaps, { protectedEdges });
    const { line, samples, gains, risks, gradeGaps } = analyzeElevations(chain, edges, Float64Array.from(distances));
    const origin = sections[0].range.startM;
    for (const sample of samples) sample.distanceM += origin;
    for (const { start, end } of elevationRuns(line, gradeGaps)) {
      result.profiles.push(samples.slice(start, end + 1));
    }
    for (const { range, offset } of sections) {
      const metrics = result.legs[range.legIndex];
      for (let i = range.startIndex; i <= range.endIndex; i++) {
        const j = offset + i - range.startIndex;
        if (i !== range.startIndex || !range.joined || !isValidElevation(line[j][2])) normalized[range.legIndex].coordinates[i] = line[j];
        if (i === range.startIndex) continue;
        if (gradeGaps?.has(j)) (metrics.gradeGaps ??= /* @__PURE__ */ new Set()).add(i);
        if (gaps.has(j) || line[j - 1][2] === void 0 || line[j][2] === void 0) {
          result.partialElevation ||= samples[j].distanceM > samples[j - 1].distanceM;
        } else metrics.elevationM += samples[j].distanceM - samples[j - 1].distanceM;
        if (gains[j] > 0) metrics.ascentM += gains[j];
        else metrics.descentM -= gains[j];
      }
    }
    let section = 0;
    for (const risk of risks) {
      const startM = origin + risk.startOffsetM;
      while (section + 1 < sections.length && sections[section + 1].range.startM <= startM) section++;
      const { range } = sections[section];
      const leg = normalized[range.legIndex];
      risk.startOffsetM = startM - range.startM + range.originalStartM - sections[section].legStartM;
      leg.risks.push(risk);
    }
    chain = [];
    distances = [];
    sections = [];
    gaps = /* @__PURE__ */ new Set();
    protectedEdges = /* @__PURE__ */ new Set();
  };
  for (const [legIndex, leg] of legs.entries()) {
    const parts = completedRouteParts(leg);
    const startM = chartM, legStartM = originalM;
    let partIndex = 0, edges = 0;
    let range;
    result.legs.push({ distanceM: 0, ascentM: 0, descentM: 0, elevationM: 0, hasPath: false, complete: false });
    if (!parts.length) finish();
    for (let i = 1; i < leg.coordinates.length; i++) {
      while (partIndex < parts.length && parts[partIndex].endIndex < i) partIndex++;
      const part = parts[partIndex];
      const a = leg.coordinates[i - 1], b = leg.coordinates[i];
      const edgeM = fastHaversineMeters(a[0], a[1], b[0], b[1]);
      if (part && part.startIndex < i) {
        if (!range) {
          const last = chain.at(-1);
          const before = legs[legIndex - 1];
          const exact = last && last[0] === a[0] && last[1] === a[1] && last[2] === a[2];
          const joined = !!exact || !!last && i === 1 && isCyclingMode(leg.mode) && isCyclingMode(before.mode) && !part.gradeCorrected && !part.gradeUnknown && !part.ferry && !gaps.has(chain.length - 1) && !protectedEdges.has(chain.length - 1) && isValidElevation(last[2]) && isValidElevation(a[2]) && Math.abs(last[2] - a[2]) <= 1 && fastHaversineMeters(last[0], last[1], a[0], a[1]) <= ROAD_JOIN_M;
          if (!joined) {
            finish();
            chain.push(a);
            distances.push(0);
          }
          range = { joined, legIndex, startIndex: i - 1, endIndex: i, originalStartM: originalM, originalEndM: originalM, startM: chartM };
          result.ranges.push(range);
          sections.push({ range, offset: chain.length - 1, legStartM });
        }
        range.originalEndM = originalM + edgeM;
        range.endIndex = i;
        if (part.gradeUnknown || part.ferry || leg.mode === "ferry") gaps.add(chain.length);
        if (part.gradeCorrected) protectedEdges.add(chain.length);
        distances.push(distances[distances.length - 1] + edgeM);
        chain.push(b);
        edges++;
        chartM += edgeM;
      } else {
        range = void 0;
        finish();
      }
      originalM += edgeM;
    }
    const metrics = result.legs[legIndex];
    metrics.hasPath = edges > 0;
    metrics.complete = metrics.hasPath && edges === leg.coordinates.length - 1;
    metrics.distanceM = metrics.complete ? leg.distanceM : Math.round(chartM - startM);
    result.distanceM += metrics.distanceM;
  }
  finish();
  let up = 0, down = 0;
  for (const [i, m] of result.legs.entries()) {
    up += m.ascentM;
    down += m.descentM;
    m.ascentM = Math.round(up) - result.ascentM;
    m.descentM = Math.round(down) - result.descentM;
    result.ascentM += m.ascentM;
    result.descentM += m.descentM;
    normalized[i].ascentM = m.ascentM;
    normalized[i].descentM = m.descentM;
  }
  const analysis = { result, normalized };
  measured.set(legs, analysis);
  measured.set(normalized, analysis);
  return analysis;
}
var visible = /* @__PURE__ */ new WeakMap();
function normalizeRouteElevations(legs, dismissed) {
  const analysis = analyzeRoute(legs);
  if (!dismissed?.length) return analysis.normalized;
  const hit = visible.get(legs);
  if (hit?.keys === dismissed) return hit.legs;
  const keys = new Set(dismissed);
  const filtered = analysis.normalized.map((leg) => ({
    ...leg,
    risks: leg.risks?.filter((r) => r.access || !keys.has(computeRiskKey(r)))
  }));
  visible.set(legs, { keys: dismissed, legs: filtered });
  measured.set(filtered, analysis);
  return filtered;
}
function measureCompletedRoutes(legs) {
  return analyzeRoute(legs).result;
}
function projectOnCompletedRoute(legs, lon, lat, legIndex, preferredM) {
  let best;
  let nearestM = Infinity;
  for (const range of measureCompletedRoutes(legs).ranges) {
    if (legIndex !== void 0 && range.legIndex !== legIndex) continue;
    const line = legs[range.legIndex].coordinates;
    const hit = projectLine(
      line,
      lon,
      lat,
      range.startIndex,
      range.endIndex,
      preferredM === void 0 ? void 0 : preferredM - range.startM
    );
    if (!Number.isFinite(hit.gap)) continue;
    const offset = fastHaversineMeters(lon, lat, hit.snappedLon, hit.snappedLat);
    const distanceM = Math.round(range.startM + hit.distanceM);
    if (preferredM !== void 0 && best && Math.abs(offset - nearestM) <= 1e-3 ? Math.abs(distanceM - preferredM) < Math.abs(best.distanceM - preferredM) : offset < nearestM) {
      nearestM = offset;
      best = { legIndex: range.legIndex, distanceM, snappedLon: hit.snappedLon, snappedLat: hit.snappedLat };
    }
  }
  return best;
}

// src/shared/route-cues.ts
function syncCueDistances(cuePoints, legs) {
  if (!cuePoints.length) return cuePoints;
  const measured2 = measureCompletedRoutes(legs);
  const pending = legs.some((l) => l.isPending);
  return cuePoints.map((cp) => {
    const index = cp.anchor ? legs.findIndex((l) => l.id === cp.anchor.legId) : -1;
    if (pending && (index < 0 || legs.slice(0, index + 1).some((l) => l.isPending))) return cp;
    const range = measured2.ranges.find((r) => r.legIndex === index);
    const expected = range && cp.anchor ? range.startM + measured2.legs[index].distanceM * cp.anchor.fraction : cp.distanceM;
    const prior = range && projectOnCompletedRoute(legs, cp.lon, cp.lat, index, expected);
    const offset = (p) => fastHaversineMeters(cp.lon, cp.lat, p.snappedLon, p.snappedLat);
    const hit = prior && offset(prior) <= 2 ? prior : projectOnCompletedRoute(legs, cp.lon, cp.lat, void 0, expected);
    if (!hit || cp.anchor && offset(hit) > Math.max(50, cp.anchor.offsetM + 25)) {
      return { ...cp, detached: true };
    }
    const start = measured2.ranges.find((r) => r.legIndex === hit.legIndex).startM;
    const fraction = Math.min(1, Math.max(0, (hit.distanceM - start) / Math.max(1, measured2.legs[hit.legIndex].distanceM)));
    return {
      ...cp,
      distanceM: hit.distanceM,
      detached: void 0,
      anchor: { legId: legs[hit.legIndex].id, fraction, offsetM: offset(hit) }
    };
  }).sort((a, b) => a.distanceM - b.distanceM);
}

// src/shared/opacity.ts
var LAYER_COLORS = {
  draft: "#A855F7",
  // 待核验草线层
  hold: "#F59E0B",
  // 待核 (Hold)
  rawTrack: "#06B6D4",
  // 原始 GPS 参考线
  pauseMarker: "#F97316",
  // 停表/断点标记
  plannerFrontage: "#10B981",
  plannerMain: "#F97316",
  // 规划主路
  plannerFerry: "#0891B2",
  // 规划渡轮
  plannerFreehand: "#EC4899"
  // 手绘折线
};
var CYCLING_ROUTE_PALETTE = {
  "cycle-main": { active: LAYER_COLORS.plannerMain, pale: "#F5C299", outline: "#C99670", ink: "#65330D" },
  "cycle-frontage": { active: LAYER_COLORS.plannerFrontage, pale: "#A5D8C5", outline: "#76AD99", ink: "#124B37" },
  "cycle-low-climb": { active: LAYER_COLORS.plannerFrontage, pale: "#A5D8C5", outline: "#76AD99", ink: "#124B37" },
  "cycle-shortest": { active: "#2563EB", pale: "#B9CDF7", outline: "#7D9ACD", ink: "#1E3A67" }
};
var CUE_TYPE_META = {
  lodging: { label: "\u4F4F\u5BBF", color: "#8b5cf6" },
  water: { label: "\u8865\u6C34", color: "#0ea5e9" },
  food: { label: "\u8865\u7ED9", color: "#f59e0b" },
  summit: { label: "\u57AD\u53E3", color: "#10b981" },
  generic: { label: "\u63D0\u793A", color: "#64748b" }
};

// src/shared/transfer-sections.ts
function transferSections(plan) {
  if (!plan.legs.some((leg) => leg.mode === "transfer")) return [plan];
  const sections = [];
  let start = 0;
  for (let end = 0; end <= plan.legs.length; end++) {
    if (end < plan.legs.length && plan.legs[end].mode !== "transfer") continue;
    if (end > start) {
      const number = String(sections.length + 1).padStart(2, "0");
      const legs = normalizeRouteElevations(plan.legs.slice(start, end).map((leg, index) => ({
        ...leg,
        fromIndex: index,
        toIndex: index + 1
      })));
      const stats = measureCompletedRoutes(legs);
      sections.push({
        id: `${plan.id}-${number}`,
        name: `${number} \xB7 ${plan.name}`,
        waypoints: plan.waypoints.slice(start, end + 1),
        legs,
        cuePoints: [],
        totalDistanceM: stats.distanceM,
        totalAscentM: stats.ascentM,
        totalDescentM: stats.descentM
      });
    }
    start = end + 1;
  }
  for (const cue of plan.cuePoints) {
    let best;
    let priorM = 0;
    for (const section of sections) {
      const hit = projectOnCompletedRoute(section.legs, cue.lon, cue.lat, void 0, cue.distanceM - priorM);
      if (hit) {
        const offset = fastHaversineMeters(cue.lon, cue.lat, hit.snappedLon, hit.snappedLat);
        const error = Math.abs(priorM + hit.distanceM - cue.distanceM);
        if (!best || offset < best.offset || offset === best.offset && error < best.error) {
          best = { section, offset, error, distanceM: hit.distanceM };
        }
      }
      priorM += section.totalDistanceM;
    }
    if (best) best.section.cuePoints.push({ ...cue, distanceM: best.distanceM });
  }
  for (const section of sections) section.cuePoints.sort((a, b) => a.distanceM - b.distanceM);
  return sections;
}

// <stdin>
var DEG_TO_SEMICIRCLE = 2147483648 / 180;
function degToSemicircles(deg) {
  if (!Number.isFinite(deg)) {
    throw new Error(`\u975E\u6CD5\u7ECF\u7EAC\u5EA6\u5750\u6807: ${String(deg)}`);
  }
  const clamped = Math.max(-180, Math.min(180, deg));
  return Math.round(clamped * DEG_TO_SEMICIRCLE);
}
function truncateUtf8Bytes(str, maxBytes) {
  if (Buffer.byteLength(str, "utf8") <= maxBytes) return str;
  let out = "";
  let bytes = 0;
  for (const ch of str) {
    const chBytes = Buffer.byteLength(ch, "utf8");
    if (bytes + chBytes > maxBytes) break;
    out += ch;
    bytes += chBytes;
  }
  return out;
}
function assertValidCoordRange(lon, lat) {
  if (!Number.isFinite(lon) || !Number.isFinite(lat) || Math.abs(lon) > 180 || Math.abs(lat) > 90) {
    throw new Error(`\u5750\u6807\u8D85\u51FA\u6709\u6548 WGS-84 \u8303\u56F4: [${lon}, ${lat}]`);
  }
}
function escapeXml(str) {
  return str.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&apos;");
}
function prepareExport(plan, mode) {
  const draftIssue = navigationExportIssue(plan.legs);
  if (draftIssue && mode === "navigation") throw new Error(draftIssue);
  const legs = normalizeRouteElevations(plan.legs);
  const coords = [];
  if (!draftIssue && !legs.some((leg) => leg.mode === "transfer")) {
    const joined = new Set(measureCompletedRoutes(legs).ranges.filter((r) => r.joined).map((r) => r.legIndex));
    for (const [index, leg] of legs.entries()) for (const [i, point] of leg.coordinates.entries()) {
      if (!i && joined.has(index)) continue;
      const last = coords.at(-1);
      if (last && last[0] === point[0] && last[1] === point[1]) {
        if (!Number.isFinite(last[2]) && Number.isFinite(point[2])) coords[coords.length - 1] = point;
      } else {
        coords.push(point);
      }
    }
  }
  const cuePoints = plan.cuePoints.filter((cp) => !cp.detached);
  return { ...plan, legs, coords, draftIssue, cuePoints };
}
function forwardSampler(coords, cumDist) {
  let i = 1;
  return (target) => {
    while (i < coords.length - 1 && cumDist[i] < target) i++;
    const a = coords[i - 1], b = coords[i], span = cumDist[i] - cumDist[i - 1];
    const t = span > 0 ? (target - cumDist[i - 1]) / span : 1;
    return [longitudeAt(a[0], b[0], t), a[1] + t * (b[1] - a[1])];
  };
}
function generateAutoNavigationCuePoints(plan) {
  if (navigationExportIssue(plan.legs)) return [];
  let offset = 0;
  return transferSections(plan).flatMap((section) => {
    const cues = autoNavigationCues(prepareExport(section, "draft")).map((cue) => ({ ...cue, distanceM: offset + cue.distanceM }));
    offset += section.totalDistanceM;
    return cues;
  });
}
function autoNavigationCues(plan) {
  const { coords } = plan;
  if (coords.length < 3) return [];
  const cumDist = new Array(coords.length).fill(0);
  for (let i = 1; i < coords.length; i++) {
    cumDist[i] = cumDist[i - 1] + fastHaversineMeters(coords[i - 1][0], coords[i - 1][1], coords[i][0], coords[i][1]);
  }
  const totalLen = cumDist[cumDist.length - 1];
  if (totalLen < 80) return [];
  const candidates = [];
  let lastTurnDistM = -Infinity;
  const behind = forwardSampler(coords, cumDist), ahead = forwardSampler(coords, cumDist);
  for (let i = 1; i < coords.length - 1; i++) {
    const d = cumDist[i];
    if (d < 35 || totalLen - d < 35) continue;
    if (d - lastTurnDistM < 180) continue;
    const backPt = behind(d - 25);
    const aheadPt = ahead(d + 25);
    const bIn = bearingRadians(backPt[0], backPt[1], coords[i][0], coords[i][1]);
    const bOut = bearingRadians(coords[i][0], coords[i][1], aheadPt[0], aheadPt[1]);
    let deltaDeg = (bOut - bIn) * 180 / Math.PI;
    while (deltaDeg <= -180) deltaDeg += 360;
    while (deltaDeg > 180) deltaDeg -= 360;
    if (Math.abs(deltaDeg) >= 48 && Math.abs(deltaDeg) <= 165) {
      const turnType = deltaDeg > 0 ? "right" : "left";
      candidates.push({
        id: `auto_turn_${i}`,
        name: turnType === "right" ? "\u53F3\u8F6C" : "\u5DE6\u8F6C",
        type: turnType,
        lon: coords[i][0],
        lat: coords[i][1],
        distanceM: Math.round(d)
      });
      lastTurnDistM = d;
    }
  }
  const origins = new Map(measureCompletedRoutes(plan.legs).ranges.map((r) => [r.legIndex, r.startM]));
  const steepRisks = plan.legs.flatMap((leg, index) => (leg.risks ?? []).filter((r) => r.kind === "steep").map((r) => ({ r, origin: origins.get(index) ?? 0 })));
  for (let rIdx = 0; rIdx < steepRisks.length; rIdx++) {
    const { r, origin } = steepRisks[rIdx];
    if (r.coordinates.length < 2 || (r.elevationChangeM === void 0 ? r.label.includes("\u4E0B\u5761") : r.elevationChangeM <= 0)) continue;
    let peakCoord = r.coordinates[0];
    const startEle = peakCoord[2];
    if (startEle === void 0 || !Number.isFinite(startEle)) continue;
    let peakEle = startEle;
    for (const pt of r.coordinates) {
      if (pt[2] !== void 0 && Number.isFinite(pt[2]) && pt[2] > peakEle) {
        peakEle = pt[2];
        peakCoord = pt;
      }
    }
    const gain = peakEle - startEle;
    if (gain >= 25 || typeof r.maxGradePct === "number" && r.maxGradePct >= 7 && gain >= 20) {
      const snapped = projectOnCompletedRoute(
        plan.legs,
        peakCoord[0],
        peakCoord[1],
        void 0,
        origin + (r.startOffsetM ?? 0) + r.distanceM
      );
      if (!snapped) continue;
      candidates.push({
        id: `auto_summit_${rIdx}`,
        name: `\u5761\u9876 +${Math.round(gain)}m`,
        type: "summit",
        lon: peakCoord[0],
        lat: peakCoord[1],
        distanceM: Math.round(snapped.distanceM)
      });
    }
  }
  const kept = [];
  const manual = plan.cuePoints.map((m) => m.distanceM).sort((a, b) => a - b);
  let cursor = 0;
  const last = /* @__PURE__ */ new Map();
  for (const cand of candidates.sort((a, b) => a.distanceM - b.distanceM)) {
    while (cursor < manual.length && manual[cursor] <= cand.distanceM - 100) cursor++;
    if (manual[cursor] < cand.distanceM + 100 || cand.distanceM - (last.get(cand.type) ?? -Infinity) < 100) continue;
    kept.push(cand);
    last.set(cand.type, cand.distanceM);
  }
  if (kept.length <= 80) return kept;
  const summits = kept.filter((c) => c.type === "summit");
  const turns = kept.filter((c) => c.type !== "summit");
  const spread = (items, slots) => Array.from({ length: slots }, (_, i) => items[slots === 1 ? items.length - 1 : Math.round(i * (items.length - 1) / (slots - 1))]);
  const count = Math.min(summits.length, Math.max(40, 80 - turns.length));
  return [...spread(summits, count), ...spread(turns, 80 - count)].sort((a, b) => a.distanceM - b.distanceM);
}
function getAllExportCuePoints(plan) {
  const manual = plan.cuePoints.map((c) => ({ ...c }));
  const autoCues = autoNavigationCues(plan);
  return [...manual, ...autoCues].sort((a, b) => a.distanceM - b.distanceM);
}
function buildRouteGpxXml(input) {
  const issue = navigationExportIssue(input.legs);
  if (issue) throw new Error(issue);
  const sections = transferSections(input).map((section) => prepareExport(section, "navigation"));
  const allCues = sections.flatMap(getAllExportCuePoints);
  const wpts = allCues.map((cp) => {
    const fallbackLabel = cp.type === "left" ? "\u5DE6\u8F6C" : cp.type === "right" ? "\u53F3\u8F6C" : CUE_TYPE_META[cp.type]?.label || "Waypt";
    const wpName = cp.name.trim() || fallbackLabel;
    return `  <wpt lat="${cp.lat.toFixed(7)}" lon="${cp.lon.toFixed(7)}">
    <name>${escapeXml(wpName)}</name>
    <type>${escapeXml(cp.type)}</type>
  </wpt>`;
  }).join("\n");
  const segments = sections.map(({ coords }) => {
    if (coords.length < 2) throw new Error("\u8DEF\u7EBF\u81F3\u5C11\u9700\u8981 2 \u4E2A\u5750\u6807\u70B9\u624D\u80FD\u5BFC\u51FA GPX \u8DEF\u4E66");
    const trkpts = coords.map((c) => {
      assertValidCoordRange(c[0], c[1]);
      const eleTag = Number.isFinite(c[2]) ? `<ele>${c[2].toFixed(1)}</ele>` : "";
      return `      <trkpt lat="${c[1].toFixed(7)}" lon="${c[0].toFixed(7)}">${eleTag}</trkpt>`;
    }).join("\n");
    return `    <trkseg>
${trkpts}
    </trkseg>`;
  });
  return `<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="RoadPlan Studio" xmlns="http://www.topografix.com/GPX/1/1">
  <metadata>
    <name>${escapeXml(input.name)}</name>
    <time>${(/* @__PURE__ */ new Date()).toISOString()}</time>
  </metadata>
${wpts ? wpts + "\n" : ""}  <trk>
    <name>${escapeXml(input.name)}</name>
${segments.join("\n")}
  </trk>
</gpx>
`;
}
var CUE_TO_FIT_TYPE = {
  generic: "generic",
  summit: "summit",
  water: "water",
  food: "food",
  lodging: "campsite",
  left: "left",
  right: "right"
};
function buildRouteFitBytes(input, startTime = /* @__PURE__ */ new Date()) {
  const plan = prepareExport(input, "navigation");
  if (plan.legs.some((leg) => leg.mode === "transfer")) throw new Error("\u542B\u975E\u9A91\u884C\u63A5\u7EED\u7684\u8DEF\u4E66\u9700\u8981\u5206\u5F00\u5BFC\u51FA FIT \u6587\u4EF6");
  const { coords } = plan;
  if (coords.length < 2) {
    throw new Error("\u8DEF\u7EBF\u81F3\u5C11\u9700\u8981 2 \u4E2A\u5750\u6807\u70B9\u624D\u80FD\u5BFC\u51FA FIT \u8DEF\u4E66");
  }
  for (const c of coords) assertValidCoordRange(c[0], c[1]);
  const encoder = new import_fitsdk.Encoder();
  encoder.writeMesg({
    mesgNum: import_fitsdk.Profile.MesgNum.FILE_ID,
    type: "course",
    manufacturer: "development",
    product: 1001,
    serialNumber: 1,
    timeCreated: startTime
  });
  encoder.writeMesg({
    mesgNum: import_fitsdk.Profile.MesgNum.COURSE,
    sport: "cycling",
    name: truncateUtf8Bytes(plan.name || "RoadPlan Route", 31)
  });
  let cumDistM = 0;
  const { ascentM, descentM, profiles } = measureCompletedRoutes(plan.legs);
  const assumedSpeedMps = 5.5;
  for (let i = 0; i < coords.length; i++) {
    const c = coords[i];
    if (i > 0) {
      const prev = coords[i - 1];
      cumDistM += fastHaversineMeters(prev[0], prev[1], c[0], c[1]);
    }
    const ptTime = new Date(startTime.getTime() + Math.round(cumDistM / assumedSpeedMps * 1e3));
    encoder.writeMesg({
      mesgNum: import_fitsdk.Profile.MesgNum.RECORD,
      timestamp: ptTime,
      positionLat: degToSemicircles(c[1]),
      positionLong: degToSemicircles(c[0]),
      ...Number.isFinite(c[2]) ? { altitude: c[2] } : {},
      distance: cumDistM
    });
  }
  const allCues = getAllExportCuePoints(plan);
  for (const cp of allCues) {
    assertValidCoordRange(cp.lon, cp.lat);
    const cpTime = new Date(startTime.getTime() + Math.round(cp.distanceM / assumedSpeedMps * 1e3));
    const fallbackLabel = cp.type === "left" ? "\u5DE6\u8F6C" : cp.type === "right" ? "\u53F3\u8F6C" : CUE_TYPE_META[cp.type]?.label || "Waypt";
    const cpName = cp.name.trim() || fallbackLabel;
    encoder.writeMesg({
      mesgNum: import_fitsdk.Profile.MesgNum.COURSE_POINT,
      timestamp: cpTime,
      positionLat: degToSemicircles(cp.lat),
      positionLong: degToSemicircles(cp.lon),
      distance: cp.distanceM,
      name: truncateUtf8Bytes(cpName, 15),
      type: CUE_TO_FIT_TYPE[cp.type] ?? "generic"
    });
  }
  const endTime = new Date(startTime.getTime() + Math.round(cumDistM / assumedSpeedMps * 1e3));
  encoder.writeMesg({
    mesgNum: import_fitsdk.Profile.MesgNum.LAP,
    timestamp: endTime,
    startTime,
    totalElapsedTime: Math.max(1, Math.round(cumDistM / assumedSpeedMps)),
    totalTimerTime: Math.max(1, Math.round(cumDistM / assumedSpeedMps)),
    totalDistance: cumDistM,
    ...ascentM || descentM || profiles.some((profile) => profile.length > 1) ? { totalAscent: ascentM, totalDescent: descentM } : {}
  });
  return encoder.close();
}
function buildRouteGeoJson(input) {
  const plan = prepareExport(input, "draft");
  const measurements = measureCompletedRoutes(plan.legs);
  const { draftIssue } = plan;
  const features = plan.legs.map((leg, idx) => ({
    type: "Feature",
    properties: {
      legIndex: idx,
      fromPlace: plan.waypoints[leg.fromIndex]?.place,
      toPlace: plan.waypoints[leg.toIndex]?.place,
      mode: leg.mode,
      distanceM: measurements.legs[idx].distanceM,
      ascentM: measurements.legs[idx].ascentM,
      descentM: measurements.legs[idx].descentM,
      limitExceededM: leg.limitExceededM,
      waypoints: leg.mode === "transfer" || leg.limitExceededM && !leg.coordinates.length ? [plan.waypoints[leg.fromIndex], plan.waypoints[leg.toIndex]].filter(Boolean).map(({ lon, lat }) => [lon, lat]) : void 0,
      pending: !!leg.isPending,
      directFallback: !!leg.isDirectFallback,
      auditIncomplete: !!leg.auditIncomplete,
      draftOnly: draftIssue ? true : void 0,
      navigationWarning: leg.mode === "transfer" ? "\u975E\u9A91\u884C\u63A5\u7EED\uFF0C\u4EC5\u8BB0\u5F55\u4E24\u7AEF\u4F4D\u7F6E\uFF0C\u5BFC\u822A\u6309\u6BB5\u5BFC\u51FA" : draftIssue,
      parts: leg.parts,
      ferryStatus: ferryStatus(leg),
      risks: leg.risks,
      warning: leg.warning
    },
    geometry: leg.mode !== "transfer" && leg.coordinates.length >= 2 ? {
      type: "LineString",
      coordinates: leg.coordinates
    } : null
  }));
  const cues = draftIssue ? syncCueDistances(plan.cuePoints, plan.legs) : plan.legs.some((l) => l.mode === "transfer") ? [...plan.cuePoints, ...generateAutoNavigationCuePoints(plan)].sort((a, b) => a.distanceM - b.distanceM) : getAllExportCuePoints(plan);
  for (const cp of cues) {
    features.push({
      type: "Feature",
      properties: {
        name: cp.name,
        cueType: cp.type,
        distanceM: cp.distanceM
      },
      geometry: {
        type: "Point",
        coordinates: [cp.lon, cp.lat]
      }
    });
  }
  return {
    type: "FeatureCollection",
    features
  };
}
function writeTransferCourses(plan, outputPath) {
  const issue = navigationExportIssue(plan.legs);
  if (issue) throw new Error(issue);
  const sections = transferSections(plan);
  const first = Date.now() - (sections.length - 1) * 1e3;
  const courses = sections.map((section, i) => buildRouteFitBytes(section, new Date(first + i * 1e3)));
  const { dir, name } = import_node_path.default.parse(outputPath);
  for (let copy = 1; copy <= 1e3; copy++) {
    const prefix = copy === 1 ? name : `${name} (${copy})`;
    const files = courses.map((_, i) => {
      const suffix = courses.length === 1 ? "" : `-${String(i + 1).padStart(2, "0")}`;
      return import_node_path.default.join(dir, `${prefix}${suffix}.fit`);
    });
    if (files.some((file) => import_fs.default.existsSync(file))) continue;
    const created = [];
    try {
      for (const [index, file] of files.entries()) {
        const fd = import_fs.default.openSync(file, "wx");
        created.push(file);
        try {
          import_fs.default.writeFileSync(fd, courses[index]);
        } finally {
          import_fs.default.closeSync(fd);
        }
      }
      return created;
    } catch (error) {
      for (const file of created) import_fs.default.rmSync(file, { force: true });
      if (error.code !== "EEXIST") throw error;
    }
  }
  throw new Error("\u540C\u540D FIT \u8DEF\u4E66\u8FC7\u591A\uFF0C\u8BF7\u66F4\u6362\u5BFC\u51FA\u540D\u79F0");
}
function exportRouteToFile(plan, format, outputPath) {
  if (format === "gpx") {
    import_fs.default.writeFileSync(outputPath, buildRouteGpxXml(plan), "utf8");
  } else if (format === "fit") {
    if (plan.legs.some((leg) => leg.mode === "transfer")) return writeTransferCourses(plan, outputPath);
    const bytes = buildRouteFitBytes(plan);
    import_fs.default.writeFileSync(outputPath, bytes);
  } else {
    import_fs.default.writeFileSync(outputPath, JSON.stringify(buildRouteGeoJson(plan), null, 2), "utf8");
  }
  return [outputPath];
}
// Annotate the CommonJS export names for ESM import in node:
0 && (module.exports = {
  buildRouteFitBytes,
  buildRouteGeoJson,
  buildRouteGpxXml,
  degToSemicircles,
  exportRouteToFile,
  generateAutoNavigationCuePoints,
  truncateUtf8Bytes
});
