(function () {
  const META_URL = "model_meta.json?v=20261130-2054";
  const MODEL_URL = "model.onnx?v=20261130-2054";
  const WASM_PATH = "vendor/onnxruntime-web/";
  const WINDOW_SEC = 4;
  const STEP_MS = 1000 / 30;
  const TIME_STEPS = 120;
  const TICK_MS = 1000;
  const SMOOTH = 0.35;
  const SIGNAL_BAR_COUNT = 6;
  const RSSI_BAR_MIN_DBM = -100;
  const RSSI_BAR_MAX_DBM = -40;

  let meta = null;
  let session = null;
  let loadError = null;
  let targetId = null;
  let rssiBuf = [];
  let headingBuf = [];
  let accelBuf = [];
  let gyroBuf = [];
  let displayAngle = 0;
  let lastBand = null;
  let started = false;
  let compassBearing = null;
  let compassUpdatedAtMs = 0;
  let compassRenderQueued = false;

  function nowMs() {
    return performance.now();
  }

  function prune(buf, t) {
    const cut = t - WINDOW_SEC * 1000;
    while (buf.length && buf[0].t < cut) buf.shift();
  }

  function lastAtOrBefore(buf, q, fallback) {
    if (!buf.length) return fallback;
    let v = buf[0].v;
    for (let i = 0; i < buf.length; i++) {
      if (buf[i].t <= q) v = buf[i].v;
      else break;
    }
    return v;
  }

  function wrapDegrees360(deg) {
    if (!Number.isFinite(deg)) return 0;
    return ((deg % 360) + 360) % 360;
  }

  function signedAngleDelta(fromDeg, toDeg) {
    if (!Number.isFinite(fromDeg) || !Number.isFinite(toDeg)) return 0;
    return wrapDegrees360(toDeg - fromDeg + 180) - 180;
  }

  function unwrapHeadings(arr) {
    if (!arr.length) return arr;
    const out = [arr[0]];
    for (let i = 1; i < arr.length; i++) {
      out.push(out[i - 1] + signedAngleDelta(arr[i - 1], arr[i]));
    }
    return out;
  }

  function softmax(logits) {
    const m = Math.max.apply(null, logits);
    const ex = logits.map((z) => Math.exp(z - m));
    const s = ex.reduce((a, b) => a + b, 0);
    return ex.map((v) => v / s);
  }

  function argmax(arr) {
    let i = 0;
    for (let k = 1; k < arr.length; k++) if (arr[k] > arr[i]) i = k;
    return i;
  }

  function lerpAngle(from, to, w) {
    return wrapDegrees360(from + w * signedAngleDelta(from, to) + 180) - 180;
  }

  function weightedAngle(probs, degs) {
    let x = 0;
    let y = 0;
    for (let i = 0; i < probs.length; i++) {
      const r = (degs[i] * Math.PI) / 180;
      x += probs[i] * Math.sin(r);
      y += probs[i] * Math.cos(r);
    }
    return (Math.atan2(x, y) * 180) / Math.PI;
  }

  function setText(id, text) {
    const el = document.getElementById(id);
    if (el) el.textContent = text;
  }

  let lastShown = null;

  function predictedHourFromAngle(deg) {
    const d = ((deg % 360) + 360) % 360;
    let nearest = Math.round(d / 30) % 12;
    if (nearest === 0) nearest = 12;
    return nearest;
  }

  function setArrow(deg) {
    const el = document.getElementById("dfNeedle") || document.getElementById("dfArrow");
    if (!el) return;
    // Rotate in CSS around the viewBox center (50% 50% = 60,60).
    // Do not use the SVG transform attribute here: a CSS transform-origin in px
    // was rotating the needle around the wrong point on the 228px Pixel clock.
    el.removeAttribute("transform");
    el.style.transform = "rotate(" + deg + "deg)";
  }

  const COMPASS_SMOOTHING_TIME_CONSTANT_MS = 60;

  // Quaternion yaw is counter-clockwise from east; a compass bearing is clockwise from north.
  function bearingFromQuaternion(q) {
    const yaw = quaternionYawDeg(q);
    if (yaw == null || !Number.isFinite(yaw)) return null;
    return wrapDegrees360(-yaw);
  }

  function smoothingWeight(elapsedMs) {
    if (!(elapsedMs > 0)) return 1;
    return 1 - Math.exp(-elapsedMs / COMPASS_SMOOTHING_TIME_CONSTANT_MS);
  }

  function noteCompass(q) {
    const bearing = bearingFromQuaternion(q);
    if (bearing == null) return;
    const now = nowMs();
    if (compassBearing == null) {
      compassBearing = bearing;
    } else {
      const weight = smoothingWeight(now - compassUpdatedAtMs);
      compassBearing = wrapDegrees360(compassBearing + signedAngleDelta(compassBearing, bearing) * weight);
    }
    compassUpdatedAtMs = now;
    scheduleCompassRender();
  }

  function scheduleCompassRender() {
    if (compassRenderQueued) return;
    compassRenderQueued = true;
    if (typeof requestAnimationFrame === "function") requestAnimationFrame(renderCompass);
    else renderCompass();
  }

  function renderCompass() {
    compassRenderQueued = false;
    updateCompassRing();
  }

  function currentCompassHeading() {
    if (compassBearing == null) return null;
    return Math.round(compassBearing * 10) / 10;
  }

  function updateCompassRing() {
    const ring = document.getElementById("dfCompassRing");
    const note = document.getElementById("dfCompassNote");
    if (!ring) return;
    if (compassBearing == null) {
      ring.classList.add("is-missing");
      if (note) {
        note.hidden = false;
        note.textContent = "no compass";
      }
      return;
    }
    ring.classList.remove("is-missing");
    if (note) note.hidden = true;
    // Rotate in CSS around the viewBox center (50% 50% = 60,60).
    // Do not use the SVG transform attribute plus a CSS origin in px:
    // 60px on a 228px clock is not the face center.
    ring.removeAttribute("transform");
    ring.style.transform = "rotate(" + -currentCompassHeading() + "deg)";
    if (window.BleDfSweep && typeof window.BleDfSweep.onHeading === "function") {
      window.BleDfSweep.onHeading(currentCompassHeading());
    }
  }

  function angleToClockLabel(deg) {
    const d = ((deg % 360) + 360) % 360;
    const hourFloat = d / 30;
    let nearest = Math.round(hourFloat) % 12;
    if (nearest === 0) nearest = 12;
    const exact = Math.abs(hourFloat - Math.round(hourFloat)) < 0.12;
    return exact ? nearest + " o'clock" : "about " + nearest + " o'clock";
  }

  function modelVersion() {
    const m = /[?&]v=([0-9-]+)/.exec(MODEL_URL);
    if (m) return m[1];
    return (meta && meta.train) || "unknown";
  }

  function roundProb(v) {
    return Math.round(v * 10000) / 10000;
  }

  function logPrediction(dir, dirP, band, distP, rawRssi, bars) {
    const dirNames = (meta && meta.direction_classes) || ["ahead", "right", "behind", "left"];
    const distNames = (meta && meta.distance_classes) || ["near", "medium", "far"];
    const direction_probs = {};
    for (let i = 0; i < dirNames.length; i++) direction_probs[dirNames[i]] = roundProb(dirP[i] || 0);
    const distance_probs = {};
    for (let i = 0; i < distNames.length; i++) distance_probs[distNames[i]] = roundProb(distP[i] || 0);
    const payload = {
      model_version: modelVersion(),
      direction: dir,
      direction_probs: direction_probs,
      distance: band,
      distance_probs: distance_probs,
      signal_bars: bars,
      rssi_dbm: rawRssi == null ? null : Math.round(rawRssi * 10) / 10,
      compass_heading_deg: currentCompassHeading(),
    };
    let rec = null;
    if (window.BleDfLog && typeof window.BleDfLog.prediction === "function") {
      rec = window.BleDfLog.prediction(payload);
    }
    lastShown = {
      prediction_ts: rec && rec.timestamp != null ? rec.timestamp : null,
      predicted_hour: predictedHourFromAngle(displayAngle),
      display_angle_deg: Math.round(displayAngle * 10) / 10,
      model_version: payload.model_version,
      direction: payload.direction,
      direction_probs: payload.direction_probs,
      signal_bars: payload.signal_bars,
      rssi_dbm: payload.rssi_dbm,
      compass_heading_deg: payload.compass_heading_deg,
    };
  }

  function meanRssiDbm() {
    const tEnd = nowMs();
    prune(rssiBuf, tEnd);
    if (!rssiBuf.length) return null;
    let sum = 0;
    for (let i = 0; i < rssiBuf.length; i++) sum += rssiBuf[i].v;
    return sum / rssiBuf.length;
  }

  function demoSignalDbm() {
    try {
      const q = new URLSearchParams(window.location.search).get("demoSignal");
      if (q == null || q === "") return null;
      const n = parseFloat(q);
      return Number.isFinite(n) ? n : null;
    } catch (_) {
      return null;
    }
  }

  function rssiToStrength01(dbm) {
    const span = RSSI_BAR_MAX_DBM - RSSI_BAR_MIN_DBM;
    const t = (dbm - RSSI_BAR_MIN_DBM) / span;
    return Math.max(0, Math.min(1, t));
  }

  function rssiToFilledBars(dbm) {
    return Math.round(rssiToStrength01(dbm) * SIGNAL_BAR_COUNT);
  }

  function updateSignalMeter() {
    const meter = document.getElementById("dfSignalMeter");
    const fill = document.getElementById("dfSignalStripFill");
    if (!meter || !fill) return;
    const demo = demoSignalDbm();
    const dbm = demo != null ? demo : meanRssiDbm();
    if (dbm == null) {
      fill.style.width = "0%";
      meter.setAttribute("aria-label", "signal unknown");
      return;
    }
    const strength = rssiToStrength01(dbm);
    fill.style.width = (strength * 100).toFixed(1) + "%";
    meter.setAttribute("aria-label", "signal " + Math.round(strength * 100) + " percent");
  }

  function status(dir, note) {
    if (dir != null) setText("dfDir", dir);
    if (note != null) setText("dfNote", note);
  }

  function quaternionYawDeg(q) {
    if (!q || q.length < 4) return null;
    const x = q[0],
      y = q[1],
      z = q[2],
      w = q[3];
    const siny = 2 * (w * z + x * y);
    const cosy = 1 - 2 * (y * y + z * z);
    return (Math.atan2(siny, cosy) * 180) / Math.PI;
  }

  async function load() {
    try {
      const res = await fetch(META_URL, { cache: "no-cache" });
      if (!res.ok) throw new Error("model_meta.json HTTP " + res.status);
      meta = await res.json();
      if (typeof ort === "undefined") throw new Error("onnxruntime-web not loaded");
      ort.env.wasm.wasmPaths = new URL(WASM_PATH, document.baseURI).href;
      ort.env.wasm.numThreads = 1;
      session = await ort.InferenceSession.create(MODEL_URL, {
        executionProviders: ["wasm"],
      });
      loadError = null;
      updateSignalMeter();
      status("ready", "Pick the watch; guesses update about once a second.");
    } catch (e) {
      loadError = (e && e.message) || String(e);
      updateSignalMeter();
      status("unavailable", "Predictor failed to load: " + loadError);
    }
  }

  function noteRssi(id, name, rssi) {
    if (rssi == null || !isFinite(rssi) || rssi === 127) return;
    if (targetId && id !== targetId) return;
    if (!targetId && name && String(name).indexOf("COROS VERTIX") !== -1) {
      targetId = id;
    }
    if (targetId && id !== targetId) return;
    rssiBuf.push({ t: nowMs(), v: rssi, id: id });
    prune(rssiBuf, nowMs());
  }

  function setTargetId(id) {
    if (id && id !== targetId) {
      targetId = id;
      rssiBuf = [];
    } else if (id) {
      targetId = id;
    }
  }

  function noteHeading(deg) {
    if (deg == null || !isFinite(deg)) return;
    headingBuf.push({ t: nowMs(), v: deg });
    prune(headingBuf, nowMs());
  }

  function lastHeadingDeg() {
    if (!headingBuf.length) return null;
    var d = headingBuf[headingBuf.length - 1].v;
    if (d == null || !isFinite(d)) return null;
    return Math.round((((d % 360) + 360) % 360) * 10) / 10;
  }

  function headingForSweep() {
    var c = currentCompassHeading();
    if (c != null) return c;
    return lastHeadingDeg();
  }

  function noteAccel(x, y, z) {
    if (![x, y, z].every(isFinite)) return;
    accelBuf.push({ t: nowMs(), v: [x, y, z] });
    prune(accelBuf, nowMs());
  }

  function noteGyro(x, y, z) {
    if (![x, y, z].every(isFinite)) return;
    gyroBuf.push({ t: nowMs(), v: [x, y, z] });
    prune(gyroBuf, nowMs());
  }

  function buildWindow() {
    const tEnd = nowMs();
    const t0 = tEnd - WINDOW_SEC * 1000;
    prune(rssiBuf, tEnd);
    prune(headingBuf, tEnd);
    prune(accelBuf, tEnd);
    prune(gyroBuf, tEnd);
    if (rssiBuf.length < 1) return null;
    const mean = meta.rssi_mean;
    const std = meta.rssi_std > 1e-6 ? meta.rssi_std : 1;
    const rssi = [];
    const mask = [];
    const rawH = [];
    const acc = [];
    const gyr = [];
    for (let i = 0; i < TIME_STEPS; i++) {
      const gs = t0 + i * STEP_MS;
      const ge = gs + STEP_MS;
      const had = rssiBuf.some((p) => p.t >= gs && p.t < ge);
      mask.push(had ? 1 : 0);
      rssi.push((lastAtOrBefore(rssiBuf, ge, rssiBuf[0].v) - mean) / std);
      const h = lastAtOrBefore(headingBuf, ge, null);
      rawH.push(h);
      acc.push(lastAtOrBefore(accelBuf, ge, [0, 0, 0]));
      gyr.push(lastAtOrBefore(gyroBuf, ge, [0, 0, 0]));
    }
    const knownH = rawH.map((h, i) => ({ h: h, i: i })).filter((o) => o.h != null);
    let headingRel = Array(TIME_STEPS).fill(0);
    if (knownH.length) {
      const filled = rawH.map((h) => (h == null ? knownH[0].h : h));
      const un = unwrapHeadings(filled);
      headingRel = un.map((h) => (h - un[0]) / 180);
    }
    const x = new Float32Array(9 * TIME_STEPS);
    for (let t = 0; t < TIME_STEPS; t++) {
      x[0 * TIME_STEPS + t] = rssi[t];
      x[1 * TIME_STEPS + t] = mask[t];
      x[2 * TIME_STEPS + t] = headingRel[t];
      x[3 * TIME_STEPS + t] = acc[t][0] / 10;
      x[4 * TIME_STEPS + t] = acc[t][1] / 10;
      x[5 * TIME_STEPS + t] = acc[t][2] / 10;
      x[6 * TIME_STEPS + t] = gyr[t][0];
      x[7 * TIME_STEPS + t] = gyr[t][1];
      x[8 * TIME_STEPS + t] = gyr[t][2];
    }
    return x;
  }

  async function infer() {
    if (!session || !meta) return;
    const x = buildWindow();
    if (!x) {
      updateSignalMeter();
      setText("dfInterp", "interpolated · —");
      status("waiting", targetId ? "Waiting for RSSI on the picked watch." : "Pick the watch to start live guesses.");
      return;
    }
    const tensor = new ort.Tensor("float32", x, [1, 9, TIME_STEPS]);
    const out = await session.run({ sensor_window: tensor });
    const distLogits = Array.from(out.logits_distance.data);
    const dirLogits = Array.from(out.logits_direction.data);
    const distP = softmax(distLogits);
    const dirP = softmax(dirLogits);
    const di = argmax(distP);
    const ri = argmax(dirP);
    const band = meta.distance_classes[di];
    const dir = meta.direction_classes[ri];
    const ang = weightedAngle(dirP, meta.direction_deg);
    displayAngle = lerpAngle(displayAngle, ang, SMOOTH);
    setArrow(displayAngle);
    lastBand = band;
    const distPct = Math.round(distP[di] * 100);
    const dirPct = Math.round(dirP[ri] * 100);
    updateSignalMeter();
    const dbm = meanRssiDbm();
    const bars = dbm != null ? rssiToFilledBars(dbm) : 0;
    const raw = rssiBuf.length ? rssiBuf[rssiBuf.length - 1].v : dbm;
    setText("dfInterp", "interpolated · " + angleToClockLabel(displayAngle));
    status(dir, "last 4 s · " + distPct + "% " + band + " · " + dirPct + "% " + dir);
    logPrediction(dir, dirP, band, distP, raw, bars);
  }

  function tick() {
    infer().catch((e) => {
      updateSignalMeter();
      status("error", (e && e.message) || String(e));
    });
  }

  function start() {
    if (started) return;
    started = true;
    updateCompassRing();
    load().then(() => {
      setInterval(tick, TICK_MS);
    });
  }

  window.BleDfPredictor = {
    start: start,
    lastShown: function () { return lastShown; },
    predictedHourFromAngle: predictedHourFromAngle,
    currentCompassHeading: currentCompassHeading,
    lastHeadingDeg: lastHeadingDeg,
    headingForSweep: headingForSweep,
    getTargetId: function () { return targetId; },
    modelVersion: modelVersion,
    noteRssi: noteRssi,
    setTargetId: setTargetId,
    noteHeading: noteHeading,
    noteAccel: noteAccel,
    noteGyro: noteGyro,
    noteCompass: noteCompass,
    noteModelHeadingFromQuaternion: function (q) {
      const yaw = quaternionYawDeg(q);
      if (yaw != null) noteHeading(yaw);
    },
    bearingFromQuaternion: bearingFromQuaternion,
    ready: function () {
      return !!(session && !loadError);
    },
    rssiToStrength01: rssiToStrength01,
    updateSignalMeter: updateSignalMeter,
  };

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", start);
  } else {
    start();
  }
})();
