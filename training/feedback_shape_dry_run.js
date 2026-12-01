#!/usr/bin/env node
"use strict";
// Dry-run of the page feedback record shape. Mirrors clockHourToDirection
// and buildFeedbackPayload in www/app.js. No deploy, no network.

function clockHourToDirection(hour) {
  if (hour == null) return null;
  const h = ((Number(hour) - 1) % 12) + 1;
  if (h === 11 || h === 12 || h === 1) return "ahead";
  if (h === 2 || h === 3 || h === 4) return "right";
  if (h === 5 || h === 6 || h === 7) return "behind";
  return "left";
}

function buildFeedbackPayload(verdict, trueHour, snap) {
  return {
    verdict: verdict,
    clock_hour: trueHour,
    direction: clockHourToDirection(trueHour),
    predicted_direction: snap.predicted_direction,
    direction_probs: snap.direction_probs,
    model_version: snap.model_version,
    prediction_ts: snap.prediction_ts,
    signal_bars: snap.signal_bars,
    rssi_dbm: snap.rssi_dbm,
    compass_heading_deg: snap.compass_heading_deg,
  };
}

const REQUIRED = [
  "verdict",
  "clock_hour",
  "direction",
  "predicted_direction",
  "direction_probs",
  "model_version",
  "prediction_ts",
  "signal_bars",
  "rssi_dbm",
  "compass_heading_deg",
];

const snap = {
  predicted_hour: 12,
  predicted_direction: "ahead",
  direction_probs: { ahead: 0.5, right: 0.2, behind: 0.2, left: 0.1 },
  model_version: "20261130-2013",
  prediction_ts: 123456,
  signal_bars: 4,
  rssi_dbm: -62.5,
  compass_heading_deg: 331.9,
};

const right = buildFeedbackPayload("right", snap.predicted_hour, snap);
const wrong = buildFeedbackPayload("wrong", 3, snap);
const map = { 12: "ahead", 3: "right", 6: "behind", 9: "left", 1: "ahead", 2: "right", 11: "ahead" };

function check(name, rec, expectedHour, expectedDir, expectedVerdict) {
  const missing = REQUIRED.filter((k) => !Object.prototype.hasOwnProperty.call(rec, k));
  if (missing.length) throw new Error(name + " missing keys: " + missing.join(","));
  if (rec.verdict !== expectedVerdict) throw new Error(name + " verdict");
  if (rec.clock_hour !== expectedHour) throw new Error(name + " clock_hour " + rec.clock_hour);
  if (rec.direction !== expectedDir) throw new Error(name + " direction " + rec.direction);
  if (rec.predicted_direction !== "ahead") throw new Error(name + " predicted_direction");
  if (rec.prediction_ts !== 123456) throw new Error(name + " prediction_ts");
  if (typeof rec.signal_bars !== "number" || typeof rec.rssi_dbm !== "number") throw new Error(name + " rssi/bars");
  if (typeof rec.compass_heading_deg !== "number") throw new Error(name + " compass");
  if (typeof rec.model_version !== "string") throw new Error(name + " model_version");
}

check("right", right, 12, "ahead", "right");
check("wrong", wrong, 3, "right", "wrong");
for (const [h, d] of Object.entries(map)) {
  if (clockHourToDirection(Number(h)) !== d) throw new Error("map " + h);
}

const record = { timestamp: 130000, type: "feedback", payload: wrong };
if (record.type !== "feedback") throw new Error("type");

console.log(JSON.stringify({
  ok: true,
  record_example: record,
  right_payload: right,
  mapping: { 11: clockHourToDirection(11), 12: clockHourToDirection(12), 1: clockHourToDirection(1), 3: clockHourToDirection(3), 6: clockHourToDirection(6), 9: clockHourToDirection(9) },
}, null, 2));
