var __defProp = Object.defineProperty;
var __getOwnPropDesc = Object.getOwnPropertyDescriptor;
var __getOwnPropNames = Object.getOwnPropertyNames;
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
var __toCommonJS = (mod) => __copyProps(__defProp({}, "__esModule", { value: true }), mod);

// ../../src/shared/geo.ts
var geo_exports = {};
__export(geo_exports, {
  ROUTE_LEG_LIMIT_M: () => ROUTE_LEG_LIMIT_M,
  ROUTE_LEG_LIMIT_MESSAGE: () => ROUTE_LEG_LIMIT_MESSAGE,
  analyzeTrackAnomalies: () => analyzeTrackAnomalies,
  bearingRadians: () => bearingRadians,
  canResolvePlace: () => canResolvePlace,
  completedRouteParts: () => completedRouteParts,
  computeDistanceAlongRouteMeters: () => computeDistanceAlongRouteMeters,
  computeElevationGain: () => computeElevationGain,
  computeElevationStats: () => computeElevationStats,
  computeGeodesicLengthMeters: () => computeGeodesicLengthMeters,
  computeGeometryHash: () => computeGeometryHash,
  computeRiskKey: () => computeRiskKey,
  createCirclePolygonFeature: () => createCirclePolygonFeature,
  destinationPointMeters: () => destinationPointMeters,
  detectSteepGradeRisks: () => detectSteepGradeRisks,
  exceedsSegmentLimit: () => exceedsSegmentLimit,
  fastHaversineMeters: () => fastHaversineMeters,
  hasProhibitedCrossing: () => hasProhibitedCrossing,
  interpolateRouteCoordinate: () => interpolateRouteCoordinate,
  isPointInPolygonRing: () => isPointInPolygonRing,
  isPointInsidePrivacyZone: () => isPointInsidePrivacyZone,
  navigationExportIssue: () => navigationExportIssue,
  pointToSegmentMeters: () => pointToSegmentMeters,
  resolveRiskDistanceSpan: () => resolveRiskDistanceSpan,
  sampleElevationProfile: () => sampleElevationProfile,
  unknownGradeEdges: () => unknownGradeEdges
});
module.exports = __toCommonJS(geo_exports);

// ../../src/shared/route-ferry.ts
function ferryStatus(path) {
  if (path.mode === "ferry") return "manual";
  let status;
  for (const part of path.parts ?? []) {
    if (!part.ferry) continue;
    const { startIndex, endIndex } = part;
    if (part.source === "direct" || !Number.isInteger(startIndex) || !Number.isInteger(endIndex) || startIndex < 0 || endIndex <= startIndex || endIndex >= path.coordinates.length) return "unknown";
    if (part.ferry.bicycle !== "allowed" && part.ferry.bicycle !== "dismount") return "unknown";
    if (!status || part.ferry.bicycle === "dismount") status = part.ferry.bicycle;
  }
  if (!status && path.warning?.includes("\u8DEF\u7EBF\u542B\u8F6E\u6E21")) return "unknown";
  return status;
}

// ../../src/shared/route-choices.ts
var ROUTE_LEG_LIMIT_M = 25e4;
function isCyclingMode(mode) {
  return mode === "cycle-main" || mode === "cycle-low-climb" || mode === "cycle-shortest" || mode === "cycle-frontage";
}
function lacksRoutingCoverage(issue) {
  return issue?.code === "missing-map" || issue?.code === "outside-coverage";
}

// ../../src/shared/geo.ts
var EARTH_RADIUS_M = 63710088e-1;
var DEG_TO_RAD = Math.PI / 180;
var RAD_TO_DEG = 180 / Math.PI;
var ROUTE_LEG_LIMIT_MESSAGE = "\u5355\u6BB5\u8D85\u8FC7 250 km\uFF0C\u5EFA\u8BAE\u8BBE\u7F6E\u66F4\u5BC6\u96C6\u7684\u9014\u7ECF\u70B9";
function bearingRadians(lon1, lat1, lon2, lat2) {
  const phi1 = lat1 * DEG_TO_RAD;
  const phi2 = lat2 * DEG_TO_RAD;
  const dLambda = (lon2 - lon1) * DEG_TO_RAD;
  const y = Math.sin(dLambda) * Math.cos(phi2);
  const x = Math.cos(phi1) * Math.sin(phi2) - Math.sin(phi1) * Math.cos(phi2) * Math.cos(dLambda);
  return Math.atan2(y, x);
}
function destinationPointMeters(lon, lat, bearingRad, distanceM) {
  const angDist = distanceM / EARTH_RADIUS_M;
  const phi1 = lat * DEG_TO_RAD;
  const lambda1 = lon * DEG_TO_RAD;
  const sinPhi1 = Math.sin(phi1);
  const cosPhi1 = Math.cos(phi1);
  const sinAng = Math.sin(angDist);
  const cosAng = Math.cos(angDist);
  const sinPhi2 = sinPhi1 * cosAng + cosPhi1 * sinAng * Math.cos(bearingRad);
  const phi2 = Math.asin(Math.max(-1, Math.min(1, sinPhi2)));
  const y = Math.sin(bearingRad) * sinAng * cosPhi1;
  const x = cosAng - sinPhi1 * sinPhi2;
  const lambda2 = lambda1 + Math.atan2(y, x);
  const outLon = (lambda2 * RAD_TO_DEG + 540) % 360 - 180;
  return [outLon, phi2 * RAD_TO_DEG];
}
function isPointInPolygonRing(pt, ring) {
  if (ring.length < 3) return false;
  const px = pt[0];
  const py = pt[1];
  let inside = false;
  for (let i = 0, j = ring.length - 1; i < ring.length; j = i++) {
    const xi = ring[i][0];
    const yi = ring[i][1];
    const xj = ring[j][0];
    const yj = ring[j][1];
    if (yi === yj) continue;
    const intersect = yi > py !== yj > py && px < (xj - xi) * (py - yi) / (yj - yi) + xi;
    if (intersect) inside = !inside;
  }
  return inside;
}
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
function pointToSegmentMeters(px, py, ax, ay, bx, by) {
  const metersPerDegreeLon = 111320 * Math.cos(py * DEG_TO_RAD);
  const dx = (bx - ax) * metersPerDegreeLon;
  const dy = (by - ay) * 111132;
  const x = (px - ax) * metersPerDegreeLon;
  const y = (py - ay) * 111132;
  const lengthSquared = dx * dx + dy * dy;
  const fraction = lengthSquared > 1e-6 ? Math.max(0, Math.min(1, (x * dx + y * dy) / lengthSquared)) : 0;
  return Math.hypot(x - fraction * dx, y - fraction * dy);
}
function computeGeodesicLengthMeters(coords) {
  if (coords.length < 2) return 0;
  let total = 0;
  for (let i = 1; i < coords.length; i++) {
    total += fastHaversineMeters(coords[i - 1][0], coords[i - 1][1], coords[i][0], coords[i][1]);
  }
  return total;
}
function unknownGradeEdges(parts) {
  let edges;
  for (const part of parts ?? []) {
    if (!part.gradeUnknown || !Number.isInteger(part.startIndex) || !Number.isInteger(part.endIndex) || part.startIndex < 0 || part.endIndex <= part.startIndex) continue;
    edges ??= /* @__PURE__ */ new Set();
    for (let i = part.startIndex + 1; i <= part.endIndex; i++) edges.add(i);
  }
  return edges;
}
function computeElevationGain(coords, start = 0, end = coords.length - 1, unknown) {
  let ascentM = 0, descentM = 0, rise = 0;
  const finishRun = () => {
    if (rise > 1.5) ascentM += rise;
    if (rise < -1.5) descentM -= rise;
    rise = 0;
  };
  for (let i = start + 1; i <= end; i++) {
    const from = coords[i - 1][2], to = coords[i][2];
    if (unknown?.has(i) || from === void 0 || to === void 0 || !Number.isFinite(from) || !Number.isFinite(to)) {
      finishRun();
      continue;
    }
    const delta = to - from;
    if (rise * delta < 0) finishRun();
    rise += delta;
  }
  finishRun();
  return { ascentM, descentM };
}
function sampleElevationProfile(coords, unknown) {
  const samples = new Array(coords.length);
  let cumDist = 0;
  for (let i = 0; i < coords.length; i++) {
    const curr = coords[i];
    const ele = curr[2];
    let gradePct = 0;
    if (i > 0) {
      const prev = coords[i - 1];
      const segDist = fastHaversineMeters(prev[0], prev[1], curr[0], curr[1]);
      cumDist += segDist;
      const prevEle = prev[2];
      if (unknown?.has(i)) {
        gradePct = null;
      } else if (segDist > 1 && ele !== void 0 && prevEle !== void 0 && Number.isFinite(ele) && Number.isFinite(prevEle)) {
        gradePct = Math.max(-45, Math.min(45, (ele - prevEle) / segDist * 100));
      }
    }
    samples[i] = {
      distanceM: cumDist,
      ele: ele ?? 0,
      gradePct,
      lon: curr[0],
      lat: curr[1]
    };
  }
  return samples;
}
function computeElevationStats(coords, unknown) {
  const { ascentM, descentM } = computeElevationGain(coords, 0, coords.length - 1, unknown);
  return {
    ascentM: Math.round(ascentM),
    descentM: Math.round(descentM),
    samples: sampleElevationProfile(coords, unknown)
  };
}
function createCirclePolygonFeature(center, radiusM, steps = 48, properties = {}) {
  const safeRadius = Math.max(20, radiusM);
  const ring = [];
  for (let i = 0; i < steps; i++) {
    const angle = i / steps * 2 * Math.PI;
    ring.push(destinationPointMeters(center[0], center[1], angle, safeRadius));
  }
  ring.push([ring[0][0], ring[0][1]]);
  return {
    type: "Feature",
    properties,
    geometry: {
      type: "Polygon",
      coordinates: [ring]
    }
  };
}
function analyzeTrackAnomalies(points, timerPauseIndices = []) {
  if (points.length === 0) return { subTracks: [], anomalies: [] };
  const pauseSet = new Set(timerPauseIndices);
  const anomalies = [];
  const subTracks = [];
  let currentSub = [];
  for (let i = 0; i < points.length; i++) {
    const pt = points[i];
    if (i === 0) {
      currentSub.push(pt);
      continue;
    }
    const prev = points[i - 1];
    const distM = fastHaversineMeters(prev.lon, prev.lat, pt.lon, pt.lat);
    const dtSec = pt.timeMs && prev.timeMs ? (pt.timeMs - prev.timeMs) / 1e3 : 0;
    const isExplicitPause = pauseSet.has(i);
    const isLongTimeGap = dtSec > 180 && distM > 80;
    const isLargeJump = distM > 600 && (dtSec === 0 || dtSec > 20);
    if (isExplicitPause || isLongTimeGap || isLargeJump) {
      if (currentSub.length >= 2) {
        subTracks.push(currentSub);
      }
      anomalies.push({
        type: isExplicitPause ? "timer_pause" : distM > 150 && dtSec > 10 ? "tunnel_candidate" : "timer_pause",
        startIndex: i - 1,
        endIndex: i,
        startCoord: [prev.lon, prev.lat],
        endCoord: [pt.lon, pt.lat],
        durationSec: Math.max(0, Math.round(dtSec)),
        gapDistanceM: Math.round(distM),
        message: isExplicitPause ? `\u68C0\u6D4B\u5230\u8BBE\u5907\u505C\u8868/\u91CD\u542F\u65AD\u53E3 (${Math.round(distM)} m)\uFF0C\u5DF2\u4FDD\u7559\u7559\u767D` : `\u68C0\u6D4B\u5230\u8F68\u8FF9\u65AD\u53E3 (${Math.round(distM)} m / ${Math.round(dtSec)} s)\uFF0C\u5DF2\u72EC\u7ACB\u5206\u6BB5`
      });
      currentSub = [pt];
      continue;
    }
    const lastKept = currentSub[currentSub.length - 1];
    const distFromKept = fastHaversineMeters(lastKept.lon, lastKept.lat, pt.lon, pt.lat);
    const dtFromKept = pt.timeMs && lastKept.timeMs ? (pt.timeMs - lastKept.timeMs) / 1e3 : 0;
    if (distFromKept < 6 && dtFromKept > 15) {
      continue;
    }
    currentSub.push(pt);
  }
  if (currentSub.length >= 2) {
    subTracks.push(currentSub);
  }
  if (points.length >= 2) {
    let minLon = Infinity;
    let minLat = Infinity;
    let maxLon = -Infinity;
    let maxLat = -Infinity;
    for (const p of points) {
      if (p.lon < minLon) minLon = p.lon;
      if (p.lon > maxLon) maxLon = p.lon;
      if (p.lat < minLat) minLat = p.lat;
      if (p.lat > maxLat) maxLat = p.lat;
    }
    const diagM = fastHaversineMeters(minLon, minLat, maxLon, maxLat);
    if (diagM < 120) {
      anomalies.push({
        type: "indoor_or_virtual",
        startIndex: 0,
        endIndex: points.length - 1,
        startCoord: [points[0].lon, points[0].lat],
        endCoord: [points[points.length - 1].lon, points[points.length - 1].lat],
        durationSec: 0,
        gapDistanceM: Math.round(diagM),
        message: `\u7A7A\u95F4\u8DE8\u5EA6\u4EC5 ${Math.round(diagM)} m\uFF0C\u7591\u4F3C\u5BA4\u5185\u8BAD\u7EC3\u6216\u9759\u6B62\u6F02\u79FB\uFF0C\u8BF7\u4EBA\u5DE5\u6838\u5B9E`
      });
    }
  }
  return { subTracks, anomalies };
}
function computeGeometryHash(coords, kind) {
  if (coords.length === 0) return `${kind}:empty`;
  const round5 = (n) => n.toFixed(5);
  const first = coords[0];
  const mid = coords[Math.floor(coords.length / 2)];
  const last = coords[coords.length - 1];
  const p1 = `${round5(first[0])},${round5(first[1])}`;
  const p2 = `${round5(last[0])},${round5(last[1])}`;
  const endpoints = p1 <= p2 ? `${p1}|${p2}` : `${p2}|${p1}`;
  return `${kind}:${endpoints}:${round5(mid[0])},${round5(mid[1])}:${coords.length}`;
}
function computeDistanceAlongRouteMeters(legs, lon, lat) {
  let hasPrev = false;
  let prevLon = 0;
  let prevLat = 0;
  let cumDist = 0;
  let bestDistSq = Infinity;
  let bestCumDistM = 0;
  let bestSnappedLon = lon;
  let bestSnappedLat = lat;
  let segmentEndIndex = 0;
  let fraction = 0;
  const cosLat = Math.max(0.1, Math.cos(lat * DEG_TO_RAD));
  for (const leg of legs) {
    const coords = leg.coordinates;
    for (let i = 0; i < coords.length; i++) {
      const cLon = coords[i][0];
      const cLat = coords[i][1];
      if (!hasPrev) {
        prevLon = cLon;
        prevLat = cLat;
        hasPrev = true;
        continue;
      }
      if (prevLon === cLon && prevLat === cLat) continue;
      const segLenM = fastHaversineMeters(prevLon, prevLat, cLon, cLat);
      const abx = (cLon - prevLon) * cosLat;
      const aby = cLat - prevLat;
      const apx = (lon - prevLon) * cosLat;
      const apy = lat - prevLat;
      const abLenSq = abx * abx + aby * aby;
      const t = abLenSq > 0 ? Math.max(0, Math.min(1, (apx * abx + apy * aby) / abLenSq)) : 0;
      const projLon = prevLon + t * (cLon - prevLon);
      const projLat = prevLat + t * (cLat - prevLat);
      const dx = (lon - projLon) * cosLat;
      const dy = lat - projLat;
      const dSq = dx * dx + dy * dy;
      if (dSq < bestDistSq) {
        bestDistSq = dSq;
        bestCumDistM = cumDist + segLenM * t;
        bestSnappedLon = projLon;
        bestSnappedLat = projLat;
        segmentEndIndex = i;
        fraction = t;
      }
      cumDist += segLenM;
      prevLon = cLon;
      prevLat = cLat;
    }
  }
  if (!hasPrev) {
    return { distanceM: 0, snappedLon: lon, snappedLat: lat, segmentEndIndex: 0, fraction: 0 };
  }
  return {
    distanceM: Math.max(0, Math.round(bestCumDistM)),
    snappedLon: bestSnappedLon,
    snappedLat: bestSnappedLat,
    segmentEndIndex,
    fraction
  };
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
  if (leg.isPending || leg.coordinates.length < 2) return [];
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
  if (legs.some((leg) => leg.coordinates.length < 2)) {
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
    if (distance > 2) return `\u7B2C ${i + 1} \u4E2A\u9014\u7ECF\u70B9\u4E24\u4FA7\u9053\u8DEF\u672A\u63A5\u901A\uFF08${Math.round(distance)} \u7C73\uFF09\uFF0C\u8BF7\u8C03\u6574\u70B9\u4F4D\u540E\u91CD\u7B97`;
  }
  return void 0;
}
function interpolateRouteCoordinate(start, end, fraction) {
  const lon = start[0] + fraction * (end[0] - start[0]);
  const lat = start[1] + fraction * (end[1] - start[1]);
  const startEle = start[2];
  const endEle = end[2];
  if (startEle === void 0 || endEle === void 0 || !Number.isFinite(startEle) || !Number.isFinite(endEle)) return [lon, lat];
  return [lon, lat, startEle + fraction * (endEle - startEle)];
}
function detectSteepGradeRisks(coords, unknown) {
  const risks = [];
  if (coords.length < 2) return risks;
  const windows = [];
  let winStart = 0;
  let accDist = 0;
  const closeWindow = (end) => {
    if (accDist > 0) {
      const gradePct = (coords[end][2] - coords[winStart][2]) / accDist * 100;
      windows.push(Math.abs(gradePct) <= 35 ? { distM: accDist, gradePct, slice: coords.slice(winStart, end + 1) } : null);
    }
    winStart = end;
    accDist = 0;
  };
  for (let i = 1; i < coords.length; i++) {
    const start = coords[i - 1];
    const end = coords[i];
    if (unknown?.has(i) || !Number.isFinite(start[2]) || !Number.isFinite(end[2])) {
      closeWindow(i - 1);
      windows.push(null);
      winStart = i;
      continue;
    }
    accDist += fastHaversineMeters(start[0], start[1], end[0], end[1]);
    if (accDist >= 100) closeWindow(i);
  }
  closeWindow(coords.length - 1);
  let steepSign = 0;
  let steepDist = 0;
  let maxAbsGrade = 0;
  let steepCoords = [];
  let gapDist = 0;
  let gapSlices = [];
  const appendDedup = (target, slice) => {
    for (const c of slice) {
      if (target.length > 0) {
        const last = target[target.length - 1];
        if (last[0] === c[0] && last[1] === c[1]) continue;
      }
      target.push(c);
    }
  };
  const flushSteep = () => {
    if (Math.round(steepDist) >= 200 && steepCoords.length >= 2) {
      const roundedDist = Math.round(steepDist);
      const roundedGrade = Number(maxAbsGrade.toFixed(1));
      risks.push({
        kind: "steep",
        label: `${steepSign > 0 ? "\u9661\u4E0A\u5761" : "\u9661\u4E0B\u5761"} ${roundedGrade}% (${roundedDist}m)`,
        distanceM: roundedDist,
        maxGradePct: roundedGrade,
        coordinates: steepCoords
      });
    }
    steepSign = 0;
    steepDist = 0;
    maxAbsGrade = 0;
    steepCoords = [];
    gapDist = 0;
    gapSlices = [];
  };
  for (const w of windows) {
    if (!w) {
      flushSteep();
      continue;
    }
    if (Math.abs(w.gradePct) >= 8) {
      const sign = w.gradePct > 0 ? 1 : -1;
      if (steepSign !== 0 && steepSign !== sign) {
        flushSteep();
      }
      if (steepSign === sign && gapDist > 0) {
        steepDist += gapDist;
        for (const gs of gapSlices) appendDedup(steepCoords, gs);
        gapDist = 0;
        gapSlices = [];
      }
      steepSign = sign;
      steepDist += w.distM;
      if (Math.abs(w.gradePct) > maxAbsGrade) maxAbsGrade = Math.abs(w.gradePct);
      appendDedup(steepCoords, w.slice);
    } else if (steepDist > 0) {
      if (gapDist + w.distM <= 150) {
        gapDist += w.distM;
        gapSlices.push(w.slice);
      } else {
        flushSteep();
      }
    }
  }
  if (steepDist > 0) flushSteep();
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
function resolveRiskDistanceSpan(legs, legIndex, risk) {
  const coords = risk.coordinates;
  const first = coords[0] ?? [0, 0];
  const last = coords[coords.length - 1] ?? first;
  const mid = coords[Math.floor(coords.length / 2)] ?? first;
  let legOffsetM = 0;
  for (let i = 0; i < legIndex && i < legs.length; i++) {
    legOffsetM += computeGeodesicLengthMeters(legs[i].coordinates);
  }
  const targetLeg = legs[legIndex];
  if (targetLeg && targetLeg.coordinates.length >= 2 && coords.length >= 2) {
    const legCoords = targetLeg.coordinates;
    let cumInLeg = 0;
    for (let i = 0; i < legCoords.length; i++) {
      if (i > 0) {
        cumInLeg += fastHaversineMeters(
          legCoords[i - 1][0],
          legCoords[i - 1][1],
          legCoords[i][0],
          legCoords[i][1]
        );
      }
      if (Math.abs(legCoords[i][0] - first[0]) <= 1e-6 && Math.abs(legCoords[i][1] - first[1]) <= 1e-6) {
        const spanLen = computeGeodesicLengthMeters(coords);
        const startDistM2 = Math.round(legOffsetM + cumInLeg);
        const endDistM2 = Math.round(startDistM2 + Math.max(spanLen, risk.distanceM));
        return { startDistM: startDistM2, endDistM: endDistM2, midLon: mid[0], midLat: mid[1] };
      }
    }
    const snappedStart = computeDistanceAlongRouteMeters([targetLeg], first[0], first[1]).distanceM;
    const snappedEnd = computeDistanceAlongRouteMeters([targetLeg], last[0], last[1]).distanceM;
    const startDistM = Math.round(legOffsetM + Math.min(snappedStart, snappedEnd));
    const endDistM = Math.round(
      Math.max(startDistM + risk.distanceM, legOffsetM + Math.max(snappedStart, snappedEnd))
    );
    return { startDistM, endDistM, midLon: mid[0], midLat: mid[1] };
  }
  return {
    startDistM: Math.round(legOffsetM),
    endDistM: Math.round(legOffsetM + risk.distanceM),
    midLon: mid[0],
    midLat: mid[1]
  };
}
function isPointInsidePrivacyZone(pt, zone) {
  if (!zone.enabled) return false;
  if (zone.shapeType === "circle" && zone.coordinates.length >= 1) {
    const center = zone.coordinates[0];
    return fastHaversineMeters(center[0], center[1], pt[0], pt[1]) <= zone.radiusM;
  }
  if (zone.shapeType === "polygon" && zone.coordinates.length >= 3) {
    return isPointInPolygonRing(pt, zone.coordinates);
  }
  return false;
}
var validPlaceCoordinate = (p) => Array.isArray(p) && p.length === 2 && p.every(Number.isFinite) && Math.abs(p[0]) <= 180 && Math.abs(p[1]) <= 90;
function canResolvePlace(p, zones) {
  if (!validPlaceCoordinate(p) || !Array.isArray(zones)) return false;
  const rounded = [Number(p[0].toFixed(6)), Number(p[1].toFixed(6))];
  return zones.every((z) => z?.enabled === false || z?.enabled === true && Array.isArray(z.coordinates) && z.coordinates.every(validPlaceCoordinate) && (z.shapeType === "circle" ? z.coordinates.length > 0 && Number.isFinite(z.radiusM) && z.radiusM >= 0 : z.shapeType === "polygon" && z.coordinates.length >= 3) && !isPointInsidePrivacyZone(p, z) && !isPointInsidePrivacyZone(rounded, z));
}
// Annotate the CommonJS export names for ESM import in node:
0 && (module.exports = {
  ROUTE_LEG_LIMIT_M,
  ROUTE_LEG_LIMIT_MESSAGE,
  analyzeTrackAnomalies,
  bearingRadians,
  canResolvePlace,
  completedRouteParts,
  computeDistanceAlongRouteMeters,
  computeElevationGain,
  computeElevationStats,
  computeGeodesicLengthMeters,
  computeGeometryHash,
  computeRiskKey,
  createCirclePolygonFeature,
  destinationPointMeters,
  detectSteepGradeRisks,
  exceedsSegmentLimit,
  fastHaversineMeters,
  hasProhibitedCrossing,
  interpolateRouteCoordinate,
  isPointInPolygonRing,
  isPointInsidePrivacyZone,
  navigationExportIssue,
  pointToSegmentMeters,
  resolveRiskDistanceSpan,
  sampleElevationProfile,
  unknownGradeEdges
});
