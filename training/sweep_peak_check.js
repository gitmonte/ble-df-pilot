#!/usr/bin/env node
"use strict";
const path = require("path");
const sweep = require(path.resolve(__dirname, "../www/sweep.js"));

function circDiff(a, b) {
  let d = Math.abs(sweep.wrapDeg(a) - sweep.wrapDeg(b));
  return Math.min(d, 360 - d);
}

function synth(peak, n, noiseDb, jitterDeg, seed) {
  let s = seed || 1;
  function rnd() {
    s = (s * 1664525 + 1013904223) >>> 0;
    return s / 0xffffffff;
  }
  const readings = [];
  for (let i = 0; i < n; i++) {
    const heading = sweep.wrapDeg((360 * i) / n + (rnd() - 0.5) * 2 * jitterDeg);
    const delta = circDiff(heading, peak);
    // Cardioid-like body shadowing: strongest when facing the watch.
    const rssi = -72 + 18 * Math.cos((delta * Math.PI) / 180) + (rnd() - 0.5) * 2 * noiseDb;
    readings.push({ ts: i * 2000, rssi: Math.round(rssi * 10) / 10, heading: Math.round(heading * 10) / 10 });
  }
  return readings;
}

const cases = [
  { name: "peak_120", peak: 120, n: 16, noise: 1.5, jitter: 4, seed: 7 },
  { name: "peak_0_wrap", peak: 0, n: 18, noise: 1.2, jitter: 3, seed: 11 },
  { name: "peak_247", peak: 247, n: 15, noise: 1.8, jitter: 5, seed: 19 },
  { name: "sparse_12", peak: 120, n: 12, noise: 2.0, jitter: 6, seed: 3 },
];

const results = cases.map((c) => {
  const readings = synth(c.peak, c.n, c.noise, c.jitter, c.seed);
  const out = sweep.computePeak(readings);
  const err = out.peak_bearing_deg == null ? 999 : circDiff(out.peak_bearing_deg, c.peak);
  return {
    name: c.name,
    true_peak: c.peak,
    recovered: out.peak_bearing_deg,
    error_deg: Math.round(err * 10) / 10,
    within_30: err <= 30,
    coverage_deg: out.coverage_deg,
    n_readings: out.n_readings,
    peak_db: out.peak_db,
    median_db: out.median_db,
    confidence: out.confidence,
    warn: out.warn,
  };
});

const allOk = results.every((r) => r.within_30);
const report = {
  ok: allOk,
  algorithm: "30 deg bins, circular 0.25/0.5/0.25 smooth, peak-bin circular-mean heading",
  confidence: "(peak_db - median_db) * (coverage_deg / 360)",
  cases: results,
};
console.log(JSON.stringify(report, null, 2));
if (!allOk) process.exit(1);
