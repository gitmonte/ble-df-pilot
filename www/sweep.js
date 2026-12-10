(function (root) {
  "use strict";

  var BIN_DEG = 30;
  var N_BINS = 360 / BIN_DEG;
  // Target pace: one full clockwise turn in PACE_PERIOD_S seconds.
  // At ~0.5 ads/s this gives about 2 ads per 30° bin. Change this one value to retune speed.
  var PACE_PERIOD_S = 48;
  var PACE_DEG_PER_S = 360 / PACE_PERIOD_S;
  var PACE_OK_DEG = 25;
  var PACE_RING_R = 55;
  var COVER_FINISH_DEG = 345;
  var COVER_WARN_DEG = 300;
  var BACK_TO_START_DEG = 25;
  var MIN_TURN_FOR_FINISH_DEG = 300;
  var MIN_READINGS_WARN = 10;
  var TIMEOUT_MS = 480000;
  var SPEED_MIN_OK = 6;
  var SPEED_MAX_OK = 9;
  var SPEED_SCALE = 18;
  var SPEED_TAU_S = 0.4;
  var COVER_ARC_R = 52.5;
  var FACE_HINT = "Press Start spin when you are facing the watch.";
  var sessionCalibrations = [];
  var lastAcceptWasSuccess = false;
  var FILL_TIMEOUT_MS = 120000;
  var SLICE_DWELL_MS = 1000;
  var DEFAULT_ADS_PER_SLICE = 5;

  function wrapDeg(deg) {
    var d = deg % 360;
    if (d < 0) d += 360;
    return d;
  }

  function wrapSigned(deg) {
    var d = ((deg + 180) % 360 + 360) % 360 - 180;
    return d;
  }

  function coverageDeg(headings) {
    if (!headings || headings.length < 2) return 0;
    var s = headings
      .map(function (h) { return wrapDeg(h); })
      .filter(function (h) { return isFinite(h); })
      .sort(function (a, b) { return a - b; });
    if (s.length < 2) return 0;
    var maxGap = s[0] + 360 - s[s.length - 1];
    for (var i = 1; i < s.length; i++) {
      var g = s[i] - s[i - 1];
      if (g > maxGap) maxGap = g;
    }
    var cov = 360 - maxGap;
    if (cov < 0) return 0;
    if (cov > 360) return 360;
    return Math.round(cov * 10) / 10;
  }

  function circularMean(degs, weights) {
    var x = 0;
    var y = 0;
    var n = 0;
    for (var i = 0; i < degs.length; i++) {
      var h = degs[i];
      if (h == null || !isFinite(h)) continue;
      var w = weights && weights[i] != null && isFinite(weights[i]) ? weights[i] : 1;
      var r = (wrapDeg(h) * Math.PI) / 180;
      x += w * Math.sin(r);
      y += w * Math.cos(r);
      n += 1;
    }
    if (!n || (x === 0 && y === 0)) return null;
    return Math.round(wrapDeg((Math.atan2(x, y) * 180) / Math.PI) * 10) / 10;
  }

  function median(values) {
    var v = values.filter(function (x) { return x != null && isFinite(x); }).slice().sort(function (a, b) { return a - b; });
    if (!v.length) return null;
    var mid = Math.floor(v.length / 2);
    if (v.length % 2) return v[mid];
    return (v[mid - 1] + v[mid]) / 2;
  }

  function headingBin(heading) {
    return Math.floor(wrapDeg(heading) / BIN_DEG) % N_BINS;
  }

  // Clock slices are relative to start heading: slice 0 is 12 o'clock (±15°).
  // Math is clockwise for increasing compass heading (a right turn).
  function clockSlice(heading, startH) {
    if (heading == null || startH == null || !isFinite(heading) || !isFinite(startH)) return 0;
    var rel = wrapDeg(heading - startH);
    return Math.floor((rel + 15) / BIN_DEG) % N_BINS;
  }

  function sliceHourLabel(i) {
    var h = ((i % N_BINS) + N_BINS) % N_BINS;
    return (h === 0 ? 12 : h) + " o'clock";
  }

  function adsNeeded() {
    var el = $("sliceAdsNeeded");
    var n = el ? Number(el.value) : DEFAULT_ADS_PER_SLICE;
    if (!isFinite(n) || n < 1) n = DEFAULT_ADS_PER_SLICE;
    return Math.min(20, Math.floor(n));
  }

  function paceMarkerOn() {
    var el = $("showPaceMarker");
    return !!(el && el.checked);
  }

  function initSliceState() {
    state.sliceAds = [];
    state.sliceDwellMs = [];
    state.sliceGreen = [];
    for (var i = 0; i < N_BINS; i++) {
      state.sliceAds.push(0);
      state.sliceDwellMs.push(0);
      state.sliceGreen.push(false);
    }
    state.sliceFacing = null;
    state.sliceFaceAt = performance.now();
    state.lastCueSlice = null;
    state.sliceCueCount = 0;
    state.adsNeeded = adsNeeded();
  }

  function ungreenSlices() {
    var miss = [];
    for (var i = 0; i < N_BINS; i++) {
      if (!state.sliceGreen[i]) miss.push(i);
    }
    return miss;
  }

  function allSlicesGreen() {
    return ungreenSlices().length === 0;
  }

  function nextUngreen(fromIdx) {
    if (allSlicesGreen()) return null;
    for (var k = 1; k <= N_BINS; k++) {
      var i = (fromIdx + k) % N_BINS;
      if (!state.sliceGreen[i]) return i;
    }
    return null;
  }

  function flushSliceDwell() {
    var now = performance.now();
    if (state.sliceFacing != null && state.sliceFaceAt != null && state.sliceDwellMs && state.sliceDwellMs.length) {
      state.sliceDwellMs[state.sliceFacing] += Math.max(0, now - state.sliceFaceAt);
      maybeMarkGreen(state.sliceFacing);
    }
    state.sliceFaceAt = now;
  }

  function maybeMarkGreen(idx) {
    if (idx == null || !state.sliceGreen || !state.sliceGreen.length) return;
    if (state.sliceGreen[idx]) return;
    var need = state.adsNeeded || adsNeeded();
    if ((state.sliceAds[idx] || 0) >= need && (state.sliceDwellMs[idx] || 0) >= SLICE_DWELL_MS) {
      state.sliceGreen[idx] = true;
      cueSliceComplete(idx);
    }
  }

  function cueSliceComplete(idx) {
    if (state.lastCueSlice === idx) return;
    state.lastCueSlice = idx;
    state.sliceCueCount = (state.sliceCueCount || 0) + 1;
    if (typeof window.BleDfPlayCueBeep === "function") {
      try { window.BleDfPlayCueBeep(); } catch (_) {}
    }
    var rec = { slice: idx, hour: sliceHourLabel(idx), t: performance.now() };
    if (!window.__sliceCues) window.__sliceCues = [];
    window.__sliceCues.push(rec);
  }

  function noteSlicePresence(heading) {
    if (state.mode !== "running" && state.mode !== "fill_in") return;
    if (state.startHeading == null || heading == null || !isFinite(heading)) return;
    var idx = clockSlice(heading, state.startHeading);
    var now = performance.now();
    if (state.sliceFacing != null && state.sliceFacing !== idx && state.sliceFaceAt != null) {
      state.sliceDwellMs[state.sliceFacing] += Math.max(0, now - state.sliceFaceAt);
      maybeMarkGreen(state.sliceFacing);
    } else if (state.sliceFacing === idx && state.sliceFaceAt != null) {
      state.sliceDwellMs[idx] += Math.max(0, now - state.sliceFaceAt);
    }
    state.sliceFacing = idx;
    state.sliceFaceAt = now;
    maybeMarkGreen(idx);
  }

  function noteSliceAd(heading) {
    if (state.startHeading == null || heading == null || !isFinite(heading)) return;
    var idx = clockSlice(heading, state.startHeading);
    noteSlicePresence(heading);
    state.sliceAds[idx] = (state.sliceAds[idx] || 0) + 1;
    maybeMarkGreen(idx);
  }

  function computePeak(readings) {
    var used = (readings || []).filter(function (r) {
      return r && r.rssi != null && isFinite(r.rssi) && r.heading != null && isFinite(r.heading);
    });
    var n = used.length;
    var headings = used.map(function (r) { return r.heading; });
    var rssis = used.map(function (r) { return r.rssi; });
    var cov = coverageDeg(headings);
    var med = median(rssis);
    var empty = {
      ok: n > 0,
      n_readings: n,
      coverage_deg: cov,
      peak_bearing_deg: null,
      peak_db: null,
      median_db: med == null ? null : Math.round(med * 10) / 10,
      confidence: null,
      peak_bin: null,
      warn: n < MIN_READINGS_WARN || cov < COVER_WARN_DEG,
      warn_reasons: [],
    };
    if (n < MIN_READINGS_WARN) empty.warn_reasons.push("few_readings");
    if (cov < COVER_WARN_DEG) empty.warn_reasons.push("low_coverage");
    if (!n) return empty;

    var binMax = [];
    var binReadings = [];
    var i;
    for (i = 0; i < N_BINS; i++) {
      binMax[i] = null;
      binReadings[i] = [];
    }
    for (i = 0; i < used.length; i++) {
      var b = headingBin(used[i].heading);
      binReadings[b].push(used[i]);
      if (binMax[b] == null || used[i].rssi > binMax[b]) binMax[b] = used[i].rssi;
    }

    var fill = (med == null ? -100 : med) - 8;
    var filled = binMax.map(function (v) { return v == null ? fill : v; });
    var smooth = [];
    for (i = 0; i < N_BINS; i++) {
      var prev = filled[(i + N_BINS - 1) % N_BINS];
      var next = filled[(i + 1) % N_BINS];
      smooth[i] = 0.25 * prev + 0.5 * filled[i] + 0.25 * next;
    }
    var peakBin = 0;
    for (i = 1; i < N_BINS; i++) {
      if (smooth[i] > smooth[peakBin]) peakBin = i;
    }

    var cluster = binReadings[peakBin].slice();
    cluster = cluster.concat(binReadings[(peakBin + N_BINS - 1) % N_BINS], binReadings[(peakBin + 1) % N_BINS]);
    if (!cluster.length) cluster = used.slice();
    var peakBearing = circularMean(
      cluster.map(function (r) { return r.heading; }),
      cluster.map(function (r) { return Math.max(0.1, r.rssi - (med == null ? r.rssi - 1 : med) + 4); })
    );
    if (peakBearing == null) {
      var best = used[0];
      for (i = 1; i < used.length; i++) if (used[i].rssi > best.rssi) best = used[i];
      peakBearing = wrapDeg(best.heading);
    }
    var peakDb = binMax[peakBin];
    if (peakDb == null) {
      peakDb = used[0].rssi;
      for (i = 1; i < used.length; i++) if (used[i].rssi > peakDb) peakDb = used[i].rssi;
    }
    var margin = med == null ? 0 : peakDb - med;
    var conf = Math.round(margin * (Math.min(360, cov) / 360) * 10) / 10;
    empty.peak_bearing_deg = Math.round(peakBearing * 10) / 10;
    empty.peak_db = Math.round(peakDb * 10) / 10;
    empty.confidence = conf;
    empty.peak_bin = peakBin;
    empty.bin_width_deg = BIN_DEG;
    empty.smoothed_bins = smooth.map(function (v) { return Math.round(v * 10) / 10; });
    return empty;
  }

  function relativeBearing(peakBearing, headingNow) {
    if (peakBearing == null || headingNow == null || !isFinite(peakBearing) || !isFinite(headingNow)) return null;
    return Math.round(wrapDeg(peakBearing - headingNow) * 10) / 10;
  }

  function hourFromBearing(deg) {
    if (deg == null || !isFinite(deg)) return null;
    var nearest = Math.round(wrapDeg(deg) / 30) % 12;
    if (nearest === 0) nearest = 12;
    return nearest;
  }

  function angleToClockLabel(deg) {
    if (deg == null || !isFinite(deg)) return "—";
    var d = wrapDeg(deg);
    var hourFloat = d / 30;
    var nearest = Math.round(hourFloat) % 12;
    if (nearest === 0) nearest = 12;
    var exact = Math.abs(hourFloat - Math.round(hourFloat)) < 0.12;
    return exact ? nearest + " o'clock" : "about " + nearest + " o'clock";
  }

  function circErr(a, b) {
    if (a == null || b == null || !isFinite(a) || !isFinite(b)) return null;
    return Math.round(Math.abs(wrapSigned(a - b)) * 10) / 10;
  }

  function binRssiProfile(readings, nBins) {
    nBins = nBins || N_BINS;
    var binW = 360 / nBins;
    var binMax = [];
    var i;
    for (i = 0; i < nBins; i++) binMax[i] = null;
    for (i = 0; i < (readings || []).length; i++) {
      var r = readings[i];
      if (!r || r.rssi == null || !isFinite(r.rssi) || r.heading == null || !isFinite(r.heading)) continue;
      var b = Math.floor(wrapDeg(r.heading) / binW) % nBins;
      if (binMax[b] == null || r.rssi > binMax[b]) binMax[b] = r.rssi;
    }
    return binMax;
  }

  function pearson(a, b) {
    var xs = [];
    var ys = [];
    var i;
    for (i = 0; i < a.length; i++) {
      if (a[i] == null || b[i] == null || !isFinite(a[i]) || !isFinite(b[i])) continue;
      xs.push(a[i]);
      ys.push(b[i]);
    }
    var n = xs.length;
    if (n < 3) return null;
    var mx = 0;
    var my = 0;
    for (i = 0; i < n; i++) { mx += xs[i]; my += ys[i]; }
    mx /= n;
    my /= n;
    var num = 0;
    var dx = 0;
    var dy = 0;
    for (i = 0; i < n; i++) {
      var vx = xs[i] - mx;
      var vy = ys[i] - my;
      num += vx * vy;
      dx += vx * vx;
      dy += vy * vy;
    }
    if (dx <= 0 || dy <= 0) return null;
    return Math.round((num / Math.sqrt(dx * dy)) * 1000) / 1000;
  }

  function shiftBins(arr, lag) {
    var n = arr.length;
    var out = [];
    for (var i = 0; i < n; i++) out[i] = arr[(i + lag + n) % n];
    return out;
  }

  function circularCorrelation(readingsA, readingsB) {
    var a = binRssiProfile(readingsA);
    var b = binRssiProfile(readingsB);
    var r0 = pearson(a, b);
    var best = r0;
    var bestLag = 0;
    var lag;
    for (lag = 1; lag < N_BINS; lag++) {
      var r = pearson(a, shiftBins(b, lag));
      if (r != null && (best == null || r > best)) {
        best = r;
        bestLag = lag;
      }
    }
    var used = 0;
    for (lag = 0; lag < N_BINS; lag++) if (a[lag] != null && b[lag] != null) used++;
    return {
      r0: r0,
      r_best: best,
      best_lag_deg: bestLag * BIN_DEG,
      r_opposite: pearson(a, shiftBins(b, N_BINS / 2)),
      n_bins_used: used,
      profile_a: a,
      profile_b: b,
    };
  }

  function polar(degFrom12, r) {
    var rad = (wrapDeg(degFrom12) * Math.PI) / 180;
    return { x: 60 + r * Math.sin(rad), y: 60 - r * Math.cos(rad) };
  }

  function arcPath(a0, a1, r) {
    var d = wrapDeg(a1 - a0);
    if (d < 1) return "";
    var p0 = polar(a0, r);
    var p1 = polar(a1, r);
    var large = d > 180 ? 1 : 0;
    return "M " + p0.x.toFixed(2) + " " + p0.y.toFixed(2) +
      " A " + r + " " + r + " 0 " + large + " 1 " + p1.x.toFixed(2) + " " + p1.y.toFixed(2);
  }

  // --- page UI (browser only) ---
  var state = {
    mode: "idle", // idle | running | result | await_pair
    startTs: null,
    startPerf: null,
    endTs: null,
    sweepId: null,
    readings: [],
    headingSamples: [],
    lastHeading: null,
    startHeading: null,
    endHeading: null,
    turnProgress: 0,
    result: null,
    reason: null,
    timer: null,
    tick: null,
    speedEma: 0,
    speedLastH: null,
    speedLastT: null,
    pairWaiting: false,
    pairFirst: null,
    purpose: "sweep",
    fillInUsed: false,
    fillMissed: [],
    sliceAds: [],
    sliceDwellMs: [],
    sliceGreen: [],
    sliceFacing: null,
    sliceFaceAt: null,
    lastCueSlice: null,
    sliceCueCount: 0,
    adsNeeded: 5,
  };

  function $(id) {
    return document.getElementById(id);
  }

  function recordingPhase() {
    return window.BleDfLog && typeof window.BleDfLog.sweep === "function" && window.BleDfLog._isRecording
      ? window.BleDfLog._isRecording()
      : false;
  }

  function nowTs() {
    if (window.BleDfLog && typeof window.BleDfLog.nowTs === "function") return window.BleDfLog.nowTs();
    return Math.round(performance.now());
  }

  function headingNow() {
    var p = window.BleDfPredictor;
    if (p && typeof p.headingForSweep === "function") return p.headingForSweep();
    if (p && typeof p.currentCompassHeading === "function") return p.currentCompassHeading();
    return state.lastHeading;
  }

  function isTargetAd(addr, name) {
    var p = window.BleDfPredictor;
    var tid = p && typeof p.getTargetId === "function" ? p.getTargetId() : null;
    if (tid) return addr === tid;
    if (name && String(name).indexOf("COROS VERTIX") !== -1) return true;
    return false;
  }

  function setHidden(el, hidden) {
    if (!el) return;
    if (hidden) {
      el.setAttribute("hidden", "");
      try { el.hidden = true; } catch (_) {}
    } else {
      el.removeAttribute("hidden");
      try { el.hidden = false; } catch (_) {}
    }
    el.classList.toggle("is-hidden", !!hidden);
  }

  function setSweepNeedle(deg, show) {
    var el = $("dfSweepNeedle");
    var badge = $("dfSweepBadge");
    if (el) {
      el.removeAttribute("transform");
      if (show && deg != null && isFinite(deg)) {
        el.classList.remove("is-hidden");
        el.removeAttribute("hidden");
        el.style.transform = "rotate(" + wrapDeg(deg) + "deg)";
      } else {
        el.classList.add("is-hidden");
        el.setAttribute("hidden", "");
      }
    }
    if (badge) {
      if (show) {
        badge.classList.remove("is-hidden");
        badge.removeAttribute("hidden");
      } else {
        badge.classList.add("is-hidden");
        badge.setAttribute("hidden", "");
      }
    }
  }

  function updateSweepArrow() {
    showFrozenSweepNeedle();
  }

  function clockFrameDeg(peak) {
    if (peak == null || !isFinite(peak)) return null;
    var origin = state.startHeading;
    if (origin == null || !isFinite(origin)) origin = 0;
    return relativeBearing(peak, origin);
  }

  function currentPeak() {
    if (state.adjustedPeak != null && isFinite(state.adjustedPeak)) return state.adjustedPeak;
    if (state.originalPeak != null && isFinite(state.originalPeak)) return state.originalPeak;
    if (state.result && state.result.peak_bearing_deg != null) return state.result.peak_bearing_deg;
    return null;
  }

  // The gold result needle exists only while the user is fine-tuning it.
  // Once the spin is accepted (calibration locked in) it is hidden.
  function showFrozenSweepNeedle() {
    if (state.mode !== "adjust") {
      setSweepNeedle(null, false);
      return;
    }
    var peak = currentPeak();
    var rel = clockFrameDeg(peak);
    if (rel == null) {
      setSweepNeedle(null, false);
      return;
    }
    setSweepNeedle(rel, true);
    var badge = $("dfSweepBadge");
    if (badge) badge.textContent = "Sweep result";
  }

  function adjustLabel(includeHint) {
    var peak = currentPeak();
    var rel = clockFrameDeg(peak);
    var clock = angleToClockLabel(rel);
    var line = "Sweep result: watch at " + clock;
    if (includeHint) line += ". Drag the line or tap +/−, then Accept.";
    return line;
  }

  function updateAdjustUi() {
    showFrozenSweepNeedle();
    if (state.mode === "adjust") setStatus(adjustLabel(true), true);
    setButtons();
  }

  function beginAdjust(result) {
    state.result = result;
    state.mode = "adjust";
    state.originalPeak = result && result.peak_bearing_deg != null ? result.peak_bearing_deg : null;
    state.adjustedPeak = state.originalPeak;
    if (state.timer) { clearTimeout(state.timer); state.timer = null; }
    if (state.tick) { clearInterval(state.tick); state.tick = null; }
    setSpeedVisible(false);
    setPaceVisible(false);
    setResultText("", false);
    setPairText("", false);
    setWarn("", false);
    setTruth(false);
    var clock = $("dfClock") || document.querySelector(".df-clock");
    if (clock) clock.classList.add("is-adjusting");
    updateAdjustUi();
  }

  function nudgeAdjust(delta) {
    if (state.mode !== "adjust") return;
    var peak = currentPeak();
    if (peak == null) return;
    state.adjustedPeak = wrapDeg(peak + delta);
    if (state.result) state.result.peak_bearing_deg = state.adjustedPeak;
    updateAdjustUi();
  }

  function setAdjustFromClockDeg(clockDeg) {
    if (state.mode !== "adjust") return;
    if (clockDeg == null || !isFinite(clockDeg)) return;
    var origin = (state.startHeading != null && isFinite(state.startHeading)) ? state.startHeading : 0;
    state.adjustedPeak = wrapDeg(origin + clockDeg);
    if (state.result) state.result.peak_bearing_deg = state.adjustedPeak;
    updateAdjustUi();
  }

  function clockDegFromPointer(ev, svg) {
    var pt = ev;
    if (ev.touches && ev.touches[0]) pt = ev.touches[0];
    else if (ev.changedTouches && ev.changedTouches[0]) pt = ev.changedTouches[0];
    var rect = svg.getBoundingClientRect();
    var cx = rect.left + rect.width / 2;
    var cy = rect.top + rect.height / 2;
    var x = pt.clientX - cx;
    var y = pt.clientY - cy;
    if (!isFinite(x) || !isFinite(y) || (x === 0 && y === 0)) return null;
    return wrapDeg(Math.atan2(x, -y) * 180 / Math.PI);
  }

  function bindAdjustDrag() {
    var svg = $("dfClock") || document.querySelector(".df-clock");
    if (!svg || svg._bledfAdjustBound) return;
    svg._bledfAdjustBound = true;
    var dragging = false;
    function onDown(ev) {
      if (state.mode !== "adjust") return;
      dragging = true;
      var deg = clockDegFromPointer(ev, svg);
      if (deg != null) setAdjustFromClockDeg(deg);
      ev.preventDefault();
    }
    function onMove(ev) {
      if (!dragging || state.mode !== "adjust") return;
      var deg = clockDegFromPointer(ev, svg);
      if (deg != null) setAdjustFromClockDeg(deg);
      ev.preventDefault();
    }
    function onUp(ev) {
      if (!dragging) return;
      dragging = false;
      if (ev) ev.preventDefault();
    }
    svg.addEventListener("pointerdown", onDown);
    window.addEventListener("pointermove", onMove);
    window.addEventListener("pointerup", onUp);
    svg.addEventListener("touchstart", onDown, { passive: false });
    window.addEventListener("touchmove", onMove, { passive: false });
    window.addEventListener("touchend", onUp);
  }


  function setStatus(text, show) {
    var el = $("dfSweepStatus");
    if (!el) return;
    setHidden(el, !show);
    if (show) el.textContent = text || "";
    else el.textContent = "";
  }

  function setResultText(text, show) {
    var el = $("dfSweepResult");
    if (!el) return;
    setHidden(el, !show);
    if (show) el.textContent = text || "";
    else el.textContent = "";
  }

  function setPairText(text, show) {
    var el = $("dfSweepPair");
    if (!el) return;
    setHidden(el, !show);
    if (show) el.textContent = text || "";
    else el.textContent = "";
  }

  function setWarn(text, show) {
    var el = $("dfSweepWarn");
    if (!el) return;
    setHidden(el, !show);
    if (show) el.textContent = text || "";
    else el.textContent = "";
  }

  function setTruth(show, text) {
    var el = $("dfSweepTruth");
    if (!el) return;
    setHidden(el, !show);
    if (text) el.textContent = text;
  }

  function formatSessionTime(ms) {
    var d = new Date(ms);
    try {
      return d.toLocaleTimeString("en-US", {
        timeZone: "America/Chicago",
        hour: "numeric",
        minute: "2-digit",
        second: "2-digit"
      }) + " CT";
    } catch (_) {
      return d.toLocaleTimeString();
    }
  }

  function slicesGreenCount(result) {
    var greens = (result && result.slice_green) || state.sliceGreen || [];
    var n = 0;
    for (var i = 0; i < greens.length; i++) if (greens[i]) n++;
    var total = greens.length || N_BINS;
    return { green: n, total: total };
  }

  function recordCompletedCalibration(result) {
    if (!result) return null;
    var slices = slicesGreenCount(result);
    var peak = result.peak_bearing_deg;
    var rel = clockFrameDeg(peak);
    var entry = {
      number: sessionCalibrations.length + 1,
      timeMs: result.end_ts || state.endTs || Date.now(),
      timeLabel: formatSessionTime(result.end_ts || state.endTs || Date.now()),
      slicesGreen: slices.green,
      slicesTotal: slices.total,
      bearingDeg: (function () {
        if (peak == null || !isFinite(peak)) return null;
        var b = Math.round(wrapDeg(peak) * 10) / 10;
        return b === 360 ? 0 : b;
      })(),
      clockLabel: rel != null ? angleToClockLabel(rel) : "unknown",
      sweepId: state.sweepId || result.sweep_id || null
    };
    sessionCalibrations.push(entry);
    renderCalibrationList();
    return entry;
  }

  function renderCalibrationList() {
    var wrap = $("dfCalListWrap");
    var list = $("dfCalList");
    var heading = $("dfCalListHeading");
    if (!wrap || !list) return;
    list.innerHTML = "";
    if (!sessionCalibrations.length) {
      setHidden(wrap, true);
      return;
    }
    setHidden(wrap, false);
    if (heading) {
      heading.textContent = sessionCalibrations.length === 1
        ? "1 calibration this session"
        : sessionCalibrations.length + " calibrations this session";
    }
    sessionCalibrations.forEach(function (entry) {
      var li = document.createElement("li");
      var bearing = entry.bearingDeg == null ? "no bearing" : (entry.bearingDeg + "\u00b0");
      li.textContent =
        entry.number + ". " +
        entry.timeLabel + "  \u00b7  " +
        entry.slicesGreen + "/" + entry.slicesTotal + " green  \u00b7  " +
        bearing + " (" + entry.clockLabel + ")";
      list.appendChild(li);
    });
  }

  function setSuccessVisible(show, sub) {
    var box = $("dfSpinSuccess");
    var subEl = $("dfSpinSuccessSub");
    if (subEl && sub != null) subEl.textContent = sub;
    setHidden(box, !show);
  }

  function resetWheelAfterSuccess(entry) {
    lastAcceptWasSuccess = true;
    if (state.timer) { clearTimeout(state.timer); state.timer = null; }
    if (state.tick) { clearInterval(state.tick); state.tick = null; }
    state.mode = "idle";
    state.result = null;
    state.readings = [];
    state.headingSamples = [];
    state.startHeading = null;
    state.endHeading = null;
    state.turnProgress = 0;
    state.pairWaiting = false;
    state.fillInUsed = false;
    state.fillMissed = [];
    state.originalPeak = null;
    state.adjustedPeak = null;
    state.sliceAds = [];
    state.sliceDwellMs = [];
    state.sliceGreen = [];
    state.sliceFacing = null;
    setSweepNeedle(null, false);
    setPaceVisible(false);
    setSpeedVisible(false);
    resetTurnSpeed();
    updateCoverUI(0, [], false);
    renderSliceCounts(false);
    renderTurnGuide(false);
    var clock = $("dfClock") || document.querySelector(".df-clock");
    if (clock) clock.classList.remove("is-adjusting");
    setResultText("", false);
    setPairText("", false);
    setWarn("", false);
    setTruth(false);
    var sub = "Calibration " + entry.number + " saved.";
    if (entry.clockLabel && entry.clockLabel !== "unknown") sub += " Watch at " + entry.clockLabel + ".";
    sub += " Press Calibrate again when ready.";
    setSuccessVisible(true, sub);
    setStatus("Success", true);
    setButtons();
  }

  function clearSessionCalibrations() {
    sessionCalibrations = [];
    lastAcceptWasSuccess = false;
    setSuccessVisible(false, "");
    renderCalibrationList();
    setButtons();
  }

  function setButtons() {
    var start = $("dfSweepStart");
    var stop = $("dfSweepStop");
    var reset = $("dfSweepReset");
    var accept = $("dfSweepAccept");
    var mode = state.mode;
    var running = mode === "running" || mode === "fill_in";
    var canStop = running || mode === "await_pair";
    var canRedo = !lastAcceptWasSuccess && (running || mode === "await_pair" || mode === "result" || mode === "fill_in" || mode === "adjust");
    var adjusting = mode === "adjust";
    var canAccept = mode === "fill_in" || adjusting;
    var nudgeL = $("dfSweepNudgeLeft");
    var nudgeR = $("dfSweepNudgeRight");
    if (start) {
      start.hidden = running || adjusting;
      start.disabled = running || adjusting;
      if (lastAcceptWasSuccess || sessionCalibrations.length) {
        start.textContent = sessionCalibrations.length === 1
          ? "Calibrate a second time"
          : "Calibrate again";
      } else {
        start.textContent = "Start spin";
      }
    }
    if (stop) {
      setHidden(stop, !canStop);
      stop.disabled = false;
    }
    if (reset) {
      setHidden(reset, !canRedo);
      reset.disabled = false;
    }
    if (accept) {
      setHidden(accept, !canAccept);
      accept.disabled = false;
    }
    if (nudgeL) {
      setHidden(nudgeL, !adjusting);
      nudgeL.disabled = !adjusting;
    }
    if (nudgeR) {
      setHidden(nudgeR, !adjusting);
      nudgeR.disabled = !adjusting;
    }
    var clock = $("dfClock") || document.querySelector(".df-clock");
    if (clock) clock.classList.toggle("is-adjusting", !!adjusting);
    var sweepingNow = mode === "running" || mode === "fill_in";
    renderSliceCounts(sweepingNow);
    renderTurnGuide(sweepingNow);
  }

  function missedClockLabels(missed, startH) {
    return (missed || []).map(function (b) {
      // Step-and-hold uses clock slices already relative to start heading.
      if (state.startHeading != null && state.sliceGreen && state.sliceGreen.length) {
        return sliceHourLabel(b);
      }
      var mid = b * BIN_DEG + BIN_DEG / 2;
      var rel = startH != null && isFinite(startH) ? wrapDeg(mid - startH) : mid;
      return angleToClockLabel(rel);
    });
  }

  function notifySweepEnded(info) {
    if (typeof window.BleDfOnSweepEnded === "function") {
      try { window.BleDfOnSweepEnded(info); } catch (_) {}
    }
  }

  function modelVersion() {
    var p = window.BleDfPredictor;
    if (p && typeof p.modelVersion === "function") return p.modelVersion();
    var shown = p && typeof p.lastShown === "function" ? p.lastShown() : null;
    return (shown && shown.model_version) || null;
  }

  function missedBins(readings) {
    var have = {};
    var i;
    for (i = 0; i < (readings || []).length; i++) {
      var h = readings[i] && readings[i].heading;
      if (h == null || !isFinite(h)) continue;
      have[headingBin(h)] = true;
    }
    var miss = [];
    for (i = 0; i < N_BINS; i++) if (!have[i]) miss.push(i);
    return miss;
  }

  function ensureCoverBins() {
    var g = $("dfSweepBins");
    if (!g || g.childElementCount) return;
    var ns = "http://www.w3.org/2000/svg";
    var cx = 60, cy = 60, r = 54.6;
    for (var i = 0; i < N_BINS; i++) {
      var a0 = ((i * BIN_DEG - 11) * Math.PI) / 180 - Math.PI / 2;
      var a1 = ((i * BIN_DEG + 11) * Math.PI) / 180 - Math.PI / 2;
      var d =
        "M " + (cx + r * Math.cos(a0)).toFixed(2) + " " + (cy + r * Math.sin(a0)).toFixed(2) +
        " A " + r + " " + r + " 0 0 1 " + (cx + r * Math.cos(a1)).toFixed(2) + " " + (cy + r * Math.sin(a1)).toFixed(2);
      var path = document.createElementNS(ns, "path");
      path.setAttribute("d", d);
      path.setAttribute("class", "df-sweep-bin");
      path.setAttribute("data-bin", String(i));
      path.setAttribute("fill", "none");
      g.appendChild(path);
    }
  }

  // ---- Turn guide and per-slice counts (0.2.4) --------------------------------
  // Pure decision for the big arrow. Slices are 12 clock hours relative to the start heading.
  // Turning right (clockwise) is the normal spin direction; ties go right.
  function turnGuide(facing, green, ads, need) {
    var n = green.length;
    var greenCount = 0;
    for (var g = 0; g < n; g++) if (green[g]) greenCount++;
    var f = facing == null ? 0 : facing;
    var count = ads[f] || 0;
    if (greenCount === n) {
      var back = f === 0;
      return { kind: back ? "done" : "turn", dir: back ? null : (f <= n / 2 ? "left" : "right"),
        target: 0, steps: back ? 0 : Math.min(f, n - f), count: count, need: need, facing: f };
    }
    if (!green[f]) {
      return { kind: "hold", dir: null, target: f, steps: 0, count: count, need: need, facing: f };
    }
    for (var k = 1; k <= n; k++) {
      var fwd = (f + k) % n;
      var back2 = (f - k + n) % n;
      if (!green[fwd]) return { kind: "turn", dir: "right", target: fwd, steps: k, count: count, need: need, facing: f };
      if (!green[back2]) return { kind: "turn", dir: "left", target: back2, steps: k, count: count, need: need, facing: f };
    }
    return { kind: "hold", dir: null, target: f, steps: 0, count: count, need: need, facing: f };
  }

  function ensureSliceCounts() {
    var svg = $("dfClock");
    if (!svg) return null;
    var g = $("dfSliceCounts");
    if (g) return g;
    var ns = "http://www.w3.org/2000/svg";
    g = document.createElementNS(ns, "g");
    g.setAttribute("id", "dfSliceCounts");
    g.setAttribute("class", "df-slice-counts is-hidden");
    g.setAttribute("aria-hidden", "true");
    for (var i = 0; i < N_BINS; i++) {
      var a = (i * BIN_DEG * Math.PI) / 180;
      var tx = document.createElementNS(ns, "text");
      tx.setAttribute("class", "df-slice-count");
      tx.setAttribute("data-slice", String(i));
      tx.setAttribute("x", (60 + 21 * Math.sin(a)).toFixed(2));
      tx.setAttribute("y", (60 - 21 * Math.cos(a)).toFixed(2));
      tx.setAttribute("text-anchor", "middle");
      tx.setAttribute("dominant-baseline", "middle");
      g.appendChild(tx);
    }
    svg.appendChild(g);
    return g;
  }

  function renderSliceCounts(show) {
    var g = ensureSliceCounts();
    if (!g) return;
    g.classList.toggle("is-hidden", !show);
    if (!show) return;
    var need = state.adsNeeded || adsNeeded();
    var facing = state.sliceFacing;
    var nodes = g.querySelectorAll(".df-slice-count");
    for (var i = 0; i < nodes.length; i++) {
      var b = Number(nodes[i].getAttribute("data-slice"));
      var done = !!(state.sliceGreen && state.sliceGreen[b]);
      var cnt = Math.min(need, (state.sliceAds && state.sliceAds[b]) || 0);
      nodes[i].textContent = done ? "\u2713" : cnt + "/" + need;
      nodes[i].classList.toggle("is-done", done);
      nodes[i].classList.toggle("is-current", facing === b);
    }
  }

  function renderTurnGuide(show) {
    var box = $("dfTurnGuide");
    if (!box) return;
    if (!state.sliceGreen || !state.sliceGreen.length) show = false;
    setHidden(box, !show);
    if (!show) return;
    var need = state.adsNeeded || adsNeeded();
    var facing = state.sliceFacing;
    if (facing == null && headingNow() != null && state.startHeading != null) {
      facing = clockSlice(headingNow(), state.startHeading);
    }
    var guide = turnGuide(facing, state.sliceGreen, state.sliceAds, need);
    var arrow = $("dfTurnArrow");
    var title = $("dfTurnTitle");
    var sub = $("dfTurnSub");
    box.setAttribute("data-kind", guide.kind);
    box.setAttribute("data-dir", guide.dir || "none");
    var here = sliceHourLabel(guide.facing);
    var progress = Math.min(guide.need, guide.count) + "/" + guide.need;
    if (guide.kind === "hold") {
      if (title) title.textContent = "HOLD";
      if (sub) sub.textContent = here + " \u00b7 " + progress + " readings";
    } else if (guide.kind === "done") {
      if (title) title.textContent = "FACE 12";
      if (sub) sub.textContent = "All 12 are green. Hold at 12 to finish.";
    } else {
      var label = guide.dir === "right" ? "TURN RIGHT" : "TURN LEFT";
      if (title) title.textContent = label;
      if (sub) sub.textContent = "to " + sliceHourLabel(guide.target) + (guide.steps > 1 ? " \u00b7 " + guide.steps + " hours" : "");
    }
    if (arrow) arrow.setAttribute("data-dir", guide.kind === "done" ? "up" : (guide.dir || "none"));
  }

  function updateCoverUI(coverage, readings, active) {
    ensureCoverBins();
    var cover = $("dfSweepCover");
    var arc = $("dfSweepCoverArc");
    if (cover) cover.classList.toggle("is-idle", !active);
    var greenN = 0;
    var i;
    if (state.sliceGreen && state.sliceGreen.length) {
      for (i = 0; i < state.sliceGreen.length; i++) if (state.sliceGreen[i]) greenN++;
    }
    if (arc) {
      var cov = state.sliceGreen && state.sliceGreen.length
        ? (greenN / N_BINS) * 360
        : (coverage == null ? 0 : Math.max(0, Math.min(360, coverage)));
      arc.setAttribute("stroke-dasharray", cov.toFixed(1) + " 360");
    }
    var g = $("dfSweepBins");
    if (!g) return;
    var facing = state.sliceFacing;
    if (facing == null && headingNow() != null && state.startHeading != null) {
      facing = clockSlice(headingNow(), state.startHeading);
    }
    var ticks = g.querySelectorAll(".df-sweep-bin");
    for (i = 0; i < ticks.length; i++) {
      var b = Number(ticks[i].getAttribute("data-bin"));
      var isGreen = !!(state.sliceGreen && state.sliceGreen[b]);
      ticks[i].classList.toggle("is-green", isGreen);
      ticks[i].classList.toggle("is-filled", isGreen);
      ticks[i].classList.toggle("is-current", active && facing === b);
    }
    var sweeping = state.mode === "running" || state.mode === "fill_in";
    renderSliceCounts(sweeping);
    renderTurnGuide(sweeping);
  }

  function setSpeedVisible(/* show */) {
    var box = $("dfSweepSpeed");
    if (box) setHidden(box, true);
  }

  function updateSpeedUI(/* degPerSec */) {
    var box = $("dfSweepSpeed");
    if (box) setHidden(box, true);
    return;
    var thumb = $("dfSweepSpeedThumb");
    var label = $("dfSweepSpeedLabel");
    if (!box) return;
    setHidden(box, true);
    var v = degPerSec == null || !isFinite(degPerSec) ? 0 : Math.max(0, degPerSec);
    var pct = Math.max(0, Math.min(100, (v / SPEED_SCALE) * 100));
    if (thumb) thumb.style.left = pct + "%";
    box.classList.remove("is-ok", "is-slow", "is-fast");
    var zone, text;
    if (v > SPEED_MAX_OK) {
      zone = "is-fast";
      text = "Slower  ·  " + Math.round(v) + "°/s  (target 6–9)";
    } else if (v < SPEED_MIN_OK) {
      zone = "is-slow";
      text = Math.round(v) + "°/s  ·  target 6–9°/s";
    } else {
      zone = "is-ok";
      text = Math.round(v) + "°/s  ·  good";
    }
    box.classList.add(zone);
    if (label) label.textContent = text;
  }

  function resetTurnSpeed() {
    state.speedEma = 0;
    state.speedLastH = null;
    state.speedLastT = null;
  }

  function noteTurnSpeed(deg) {
    var t = performance.now();
    if (state.speedLastH != null && state.speedLastT != null) {
      var dt = (t - state.speedLastT) / 1000;
      if (dt >= 0.03 && dt < 1.2) {
        var inst = Math.abs(wrapSigned(deg - state.speedLastH)) / dt;
        var a = 1 - Math.exp(-dt / SPEED_TAU_S);
        state.speedEma = state.speedEma + a * (inst - state.speedEma);
        updateSpeedUI(state.speedEma);
      }
    }
    state.speedLastH = deg;
    state.speedLastT = t;
  }

  function setPaceVisible(show) {
    var g = $("dfSweepPace");
    setHidden(g, !show);
  }

  function setPaceMarkers(paceDeg, userDeg, show) {
    var g = $("dfSweepPace");
    var paceEl = $("dfSweepPaceDot");
    var headEl = $("dfSweepHeadDot");
    var gapEl = $("dfSweepPaceGap");
    if (!g) return;
    if (!show || paceDeg == null || userDeg == null) {
      setHidden(g, true);
      return;
    }
    setHidden(g, false);
    var pp = polar(paceDeg, PACE_RING_R);
    var hp = polar(userDeg, PACE_RING_R);
    if (paceEl) {
      paceEl.setAttribute("cx", pp.x.toFixed(2));
      paceEl.setAttribute("cy", pp.y.toFixed(2));
    }
    if (headEl) {
      headEl.setAttribute("cx", hp.x.toFixed(2));
      headEl.setAttribute("cy", hp.y.toFixed(2));
    }
    var err = wrapSigned(userDeg - paceDeg);
    var zone = "is-pace-ok";
    if (err > PACE_OK_DEG) zone = "is-pace-ahead";
    else if (err < -PACE_OK_DEG) zone = "is-pace-behind";
    g.classList.remove("is-pace-ok", "is-pace-ahead", "is-pace-behind");
    g.classList.add(zone);
    if (gapEl) {
      var from = err >= 0 ? paceDeg : userDeg;
      var to = err >= 0 ? userDeg : paceDeg;
      gapEl.setAttribute("d", Math.abs(err) >= 1 ? arcPath(from, to, PACE_RING_R) : "");
    }
  }

  function updateFacingMarker() {
    if ((state.mode !== "running" && state.mode !== "fill_in") || state.startHeading == null) {
      if (!paceMarkerOn()) setPaceVisible(false);
      return;
    }
    var h = headingNow();
    if (h == null) return;
    var userDeg = wrapDeg(h - state.startHeading);
    if (paceMarkerOn() && state.mode === "running") {
      var elapsed = (performance.now() - state.startPerf) / 1000;
      var paceDeg = Math.min(360, PACE_DEG_PER_S * Math.max(0, elapsed));
      var g = $("dfSweepPace");
      if (g) g.classList.remove("is-face-only");
      setPaceMarkers(paceDeg, userDeg, true);
      setSpeedVisible(true);
      noteTurnSpeed(h);
      return;
    }
    showFacingOnly(userDeg);
    setSpeedVisible(false);
  }

  function showFacingOnly(userDeg) {
    var g = $("dfSweepPace");
    var paceEl = $("dfSweepPaceDot");
    var headEl = $("dfSweepHeadDot");
    var gapEl = $("dfSweepPaceGap");
    if (!g) return;
    setHidden(g, false);
    g.classList.add("is-face-only");
    g.classList.remove("is-pace-ok", "is-pace-ahead", "is-pace-behind");
    if (paceEl) setHidden(paceEl, true);
    if (gapEl) {
      gapEl.setAttribute("d", "");
      setHidden(gapEl, true);
    }
    if (headEl) {
      setHidden(headEl, false);
      var hp = polar(userDeg, PACE_RING_R);
      headEl.setAttribute("cx", hp.x.toFixed(2));
      headEl.setAttribute("cy", hp.y.toFixed(2));
    }
  }

  function facingMarkerGeom() {
    var el = $("dfSweepHeadDot");
    if (!el) return null;
    var h = headingNow();
    var userDeg = (h != null && state.startHeading != null) ? wrapDeg(h - state.startHeading) : null;
    return {
      cx: Number(el.getAttribute("cx")),
      cy: Number(el.getAttribute("cy")),
      userDeg: userDeg,
      hidden: !!(el.hidden || el.classList.contains("is-hidden") || el.hasAttribute("hidden")),
    };
  }

  function updatePaceUI() {
    updateFacingMarker();
  }

  function stepHoldStatusLine(prefix) {
    flushSliceDwell();
    var h = headingNow();
    if (h != null) noteSlicePresence(h);
    var idx = state.sliceFacing;
    if (idx == null && h != null && state.startHeading != null) idx = clockSlice(h, state.startHeading);
    var need = state.adsNeeded || adsNeeded();
    var ads = (idx != null && state.sliceAds[idx]) || 0;
    var dwell = (idx != null && state.sliceDwellMs[idx]) ? state.sliceDwellMs[idx] / 1000 : 0;
    var greenN = N_BINS - ungreenSlices().length;
    var line;
    if (allSlicesGreen()) {
      line = "All 12 hours are green. Face 12 (the watch) to finish.";
    } else if (idx != null && state.sliceGreen[idx]) {
      var nxt = nextUngreen(idx);
      line = sliceHourLabel(idx) + " is green. Step to " + (nxt == null ? "12 o'clock" : sliceHourLabel(nxt)) + " and hold.";
    } else if (idx != null) {
      line = "Hold at " + sliceHourLabel(idx) + " until it turns green.";
    } else {
      line = "Face the watch (12 o'clock) and hold until it turns green.";
    }
    return line;
  }

  function refreshRunningStatus() {
    var cov = coverageDeg(state.headingSamples);
    var h = headingNow();
    if (h != null) noteSlicePresence(h);
    setStatus(stepHoldStatusLine(""), true);
    setWarn("", false);
    setResultText("", false);
    setTruth(false);
    updateCoverUI(cov, state.readings, true);
    updateFacingMarker();
    var back = h != null && state.startHeading != null && Math.abs(wrapSigned(h - state.startHeading)) <= BACK_TO_START_DEG;
    if (allSlicesGreen() && back) finish("slices");
  }

  function startSweep(opts) {
    opts = opts || {};
    if (state.mode === "running" || state.mode === "fill_in") return;
    var purpose = opts.purpose || state.purpose || "sweep";
    if (purpose !== "cal" && window.BleDfSweepCalActive && window.BleDfSweepCalActive()) {
      setStatus("Finish calibration first, then press Start spin.", true);
      return;
    }
    var h = headingNow();
    if (h == null) {
      setStatus("Need a compass heading first — wait for the N/S ring, then press Start spin.", true);
      return;
    }
    var p = window.BleDfPredictor;
    var tid = p && typeof p.getTargetId === "function" ? p.getTargetId() : null;
    if (!tid) {
      setStatus("Pick the watch first, then press Start spin.", true);
      return;
    }
    var keepPair = !!(state.pairWaiting && state.pairFirst && purpose !== "cal" && !opts.fresh);
    if (!keepPair) {
      state.pairWaiting = false;
      state.pairFirst = null;
    }
    state.purpose = purpose;
    state.fillInUsed = false;
    state.fillMissed = [];
    state.originalPeak = null;
    state.adjustedPeak = null;
    state.mode = "running";
    state.startTs = nowTs();
    state.startPerf = performance.now();
    state.endTs = null;
    state.sweepId = "sw-" + state.startTs + "-" + Math.random().toString(36).slice(2, 8);
    state.readings = [];
    state.headingSamples = [h];
    state.lastHeading = h;
    state.startHeading = h;
    state.endHeading = null;
    state.turnProgress = 0;
    state.result = null;
    state.reason = null;
    initSliceState();
    resetTurnSpeed();
    lastAcceptWasSuccess = false;
    setSuccessVisible(false, "");
    setButtons();
    setSweepNeedle(null, false);
    setResultText("", false);
    setPairText("", false);
    setWarn("", false);
    setTruth(false);
    setSpeedVisible(false);
    updateCoverUI(0, [], true);
    updateFacingMarker();
    refreshRunningStatus();
    if (state.timer) clearTimeout(state.timer);
    if (state.tick) clearInterval(state.tick);
    state.timer = setTimeout(function () { finish("timeout"); }, TIMEOUT_MS);
    state.tick = setInterval(refreshRunningStatus, 250);
  }

  function logAutoTruth(payload, startH, endH) {
    var diff = (startH != null && endH != null) ? Math.round(wrapSigned(endH - startH) * 10) / 10 : null;
    var rec = {
      clock_hour: 12,
      source: "sweep_start_end_12",
      direction: "ahead",
      sweep_id: payload.sweep_id,
      peak_bearing_deg: payload.peak_bearing_deg,
      heading_at_start: startH,
      heading_at_end: endH,
      start_heading_deg: startH,
      end_heading_deg: endH,
      heading_diff_deg: diff,
      heading_diff_abs_deg: diff == null ? null : Math.abs(diff),
      error_vs_start_deg: circErr(payload.peak_bearing_deg, startH),
      error_vs_end_deg: circErr(payload.peak_bearing_deg, endH),
    };
    var logged = false;
    if (window.BleDfLog && typeof window.BleDfLog.sweepTruth === "function") {
      logged = !!window.BleDfLog.sweepTruth(rec);
    } else if (window.BleDfLog && typeof window.BleDfLog.label === "function") {
      window.BleDfLog.label(rec);
      logged = recordingPhase();
    }
    return { logged: logged, rec: rec };
  }

  function describeSweepLine(result, endH) {
    var abs = result.peak_bearing_deg;
    var rel = relativeBearing(abs, endH != null ? endH : headingNow());
    var errS = circErr(abs, state.startHeading);
    var line =
      "SWEEP  " +
      (abs == null ? "no peak" : Math.round(abs) + "° absolute") +
      (rel == null ? "" : "  ·  now " + angleToClockLabel(rel)) +
      (errS == null ? "" : "  ·  " + errS + "° from start heading") +
      (result.peak_db == null ? "" : "  ·  peak " + result.peak_db + " dBm") +
      (result.median_db == null || result.peak_db == null ? "" : "  ·  " + Math.round((result.peak_db - result.median_db) * 10) / 10 + " dB over median") +
      "  ·  coverage " + Math.round(result.coverage_deg) + "°  ·  " + result.n_readings + " readings";
    return line;
  }

  function finishPair(second) {
    var first = state.pairFirst;
    state.pairWaiting = false;
    state.pairFirst = null;
    if (!first) return;
    var corr = circularCorrelation(first.readings, second.readings);
    var peak1 = first.peak_bearing_deg;
    var peak2 = second.peak_bearing_deg;
    var peakDiff = (peak1 != null && peak2 != null) ? circErr(peak1, peak2) : null;
    var e1s = circErr(peak1, first.start_heading_deg);
    var e2s = circErr(peak2, second.start_heading_deg);
    var pairPayload = {
      pair_id: "sp-" + (second.end_ts || nowTs()) + "-" + Math.random().toString(36).slice(2, 8),
      sweep_id_1: first.sweep_id,
      sweep_id_2: second.sweep_id,
      peak_1_deg: peak1,
      peak_2_deg: peak2,
      peak_diff_deg: peakDiff,
      start_heading_1: first.start_heading_deg,
      start_heading_2: second.start_heading_deg,
      end_heading_1: first.end_heading_deg,
      end_heading_2: second.end_heading_deg,
      error_1_vs_start_deg: e1s,
      error_2_vs_start_deg: e2s,
      error_1_vs_end_deg: circErr(peak1, first.end_heading_deg),
      error_2_vs_end_deg: circErr(peak2, second.end_heading_deg),
      circular_correlation: {
        r0: corr.r0,
        r_best: corr.r_best,
        best_lag_deg: corr.best_lag_deg,
        r_opposite: corr.r_opposite,
        n_bins_used: corr.n_bins_used,
      },
    };
    var logged = false;
    if (window.BleDfLog && typeof window.BleDfLog.sweepPair === "function") {
      logged = !!window.BleDfLog.sweepPair(pairPayload);
    }
    var r0txt = corr.r0 == null ? "—" : corr.r0.toFixed(2);
    var line =
      "Pair  peak 1 " + (peak1 == null ? "—" : Math.round(peak1) + "°") +
      "  ·  peak 2 " + (peak2 == null ? "—" : Math.round(peak2) + "°") +
      "  ·  difference " + (peakDiff == null ? "—" : peakDiff + "°") + "\n" +
      "Error vs start heading  ·  sweep 1: " + (e1s == null ? "—" : e1s + "°") +
      "  ·  sweep 2: " + (e2s == null ? "—" : e2s + "°") + "\n" +
      "Circular correlation of RSSI-vs-heading: " + r0txt +
      (corr.r_best != null && corr.best_lag_deg ? "  ·  best lag " + corr.best_lag_deg + "° (r=" + corr.r_best.toFixed(2) + ")" : "") +
      (logged ? "" : "  ·  pair not logged (press Start to save)");
    setPairText(line, true);
  }

  function collectFinishResult() {
    var endH = headingNow();
    if (endH != null) state.endHeading = endH;
    var result = computePeak(state.readings);
    result.coverage_deg = coverageDeg(state.headingSamples.length ? state.headingSamples : state.readings.map(function (r) { return r.heading; }));
    result.warn_reasons = (result.warn_reasons || []).filter(function (r) { return r !== "low_coverage"; });
    if (result.n_readings < MIN_READINGS_WARN) {
      if (result.warn_reasons.indexOf("few_readings") < 0) result.warn_reasons.push("few_readings");
      result.warn = true;
    }
    if (result.coverage_deg < COVER_WARN_DEG) {
      if (result.warn_reasons.indexOf("low_coverage") < 0) result.warn_reasons.push("low_coverage");
      result.warn = true;
    }
    var missed = ungreenSlices();
    result.missed_bins = missed;
    result.slice_counts = (state.sliceAds || []).slice();
    result.slice_dwell_ms = (state.sliceDwellMs || []).map(function (v) { return Math.round(v); });
    result.slice_green = (state.sliceGreen || []).slice();
    result.ads_per_slice_needed = state.adsNeeded || adsNeeded();
    result.slice_dwell_needed_ms = SLICE_DWELL_MS;
    if (missed.length) {
      if (result.warn_reasons.indexOf("missed_bins") < 0) result.warn_reasons.push("missed_bins");
      result.warn = true;
    }
    var endOff = circErr(state.endHeading, state.startHeading);
    if (endOff != null && endOff > BACK_TO_START_DEG) {
      if (result.warn_reasons.indexOf("not_back_at_12") < 0) result.warn_reasons.push("not_back_at_12");
      result.warn = true;
    }
    return result;
  }

  function buildSweepPayload(result) {
    return {
      sweep_id: state.sweepId,
      start_ts: state.startTs,
      end_ts: state.endTs,
      readings: state.readings.map(function (r) {
        return { ts: r.ts, rssi: r.rssi, heading: r.heading };
      }),
      coverage_deg: result.coverage_deg,
      peak_bearing_deg: result.peak_bearing_deg,
      original_peak_bearing_deg: result.original_peak_bearing_deg != null ? result.original_peak_bearing_deg : result.peak_bearing_deg,
      adjusted_peak_bearing_deg: result.adjusted_peak_bearing_deg != null ? result.adjusted_peak_bearing_deg : result.peak_bearing_deg,
      peak_adjusted: !!result.peak_adjusted,
      adjustment_deg: result.adjustment_deg != null ? result.adjustment_deg : 0,
      peak_db: result.peak_db,
      median_db: result.median_db,
      confidence: result.confidence,
      n_readings: result.n_readings,
      model_version: modelVersion(),
      reason: state.reason,
      warn: result.warn,
      warn_reasons: result.warn_reasons,
      start_heading_deg: state.startHeading,
      end_heading_deg: state.endHeading,
      heading_diff_deg: (state.startHeading != null && state.endHeading != null)
        ? Math.round(wrapSigned(state.endHeading - state.startHeading) * 10) / 10
        : null,
      slice_counts: result.slice_counts || (state.sliceAds || []).slice(),
      slice_dwell_ms: result.slice_dwell_ms || (state.sliceDwellMs || []).map(function (v) { return Math.round(v); }),
      slice_green: result.slice_green || (state.sliceGreen || []).slice(),
      ads_per_slice_needed: result.ads_per_slice_needed || state.adsNeeded || adsNeeded(),
      slice_dwell_needed_ms: result.slice_dwell_needed_ms || SLICE_DWELL_MS,
    };
  }

  function beginFillIn(missed) {
    state.mode = "fill_in";
    state.fillInUsed = true;
    state.fillMissed = missed.slice();
    if (state.timer) { clearTimeout(state.timer); state.timer = null; }
    if (state.tick) { clearInterval(state.tick); state.tick = null; }
    state.fillStartPerf = performance.now();
    state.timer = setTimeout(function () { finish("fill_timeout"); }, FILL_TIMEOUT_MS);
    state.tick = setInterval(refreshFillInStatus, 250);
    var labels = missedClockLabels(missed, state.startHeading).join(", ");
    setStatus(
      "Still need " + missed.length + " slice" + (missed.length === 1 ? "" : "s") +
        (labels ? " (" + labels + ")" : "") +
        ". Hold at each until green, or Accept this spin with a warning. Stop ends. Redo starts over.",
      true
    );
    setWarn("Some hours are not green. Hold at the next open one, or Accept / Stop.", true);
    setResultText("", false);
    setSpeedVisible(false);
    setButtons();
    updateCoverUI(coverageDeg(state.headingSamples), state.readings, true);
    updateFacingMarker();
  }

  function refreshFillInStatus() {
    if (state.mode !== "fill_in") return;
    var h = headingNow();
    if (h != null) noteSlicePresence(h);
    var missed = ungreenSlices();
    var cov = coverageDeg(state.headingSamples);
    setStatus(stepHoldStatusLine(""), true);
    updateCoverUI(cov, state.readings, true);
    updateFacingMarker();
    setButtons();
    var back = h != null && state.startHeading != null && Math.abs(wrapSigned(h - state.startHeading)) <= BACK_TO_START_DEG;
    if (!missed.length && back) finish("fill_complete");
    else if (!missed.length) setStatus("All 12 hours are green. Face 12 (the watch) to finish.", true);
  }

  function commitSweep(result, opts) {
    opts = opts || {};
    state.result = result;
    state.mode = "result";
    var payload = buildSweepPayload(result);
    var logged = false;
    if (window.BleDfLog && typeof window.BleDfLog.sweep === "function") {
      logged = !!window.BleDfLog.sweep(payload);
    }
    var truth = logAutoTruth(payload, state.startHeading, state.endHeading);
    var line = describeSweepLine(result, state.endHeading);
    if (!logged) line += "  ·  not logged (press Start next time to save the sweep)";
    else if (truth.logged) line += "  ·  12 o'clock truth logged from start/end heading";
    setStatus("", false);
    setResultText(line, true);
    var missed = result.missed_bins || [];
    var warnParts = [];
    if (result.warn_reasons.indexOf("few_readings") >= 0 || result.warn_reasons.indexOf("low_coverage") >= 0) {
      warnParts.push("Coverage or readings were thin — you can Redo the spin.");
    }
    if (missed.length) {
      var labels = missedClockLabels(missed, state.startHeading).join(", ");
      warnParts.push("Accepted with missed spots" + (labels ? " (about " + labels + ")" : "") + ".");
    }
    if (result.warn_reasons.indexOf("not_back_at_12") >= 0) {
      warnParts.push("Stopped off 12 o'clock (not facing the watch).");
    }
    if (warnParts.length) setWarn(warnParts.join(" "), true);
    else setWarn("", false);
    setPaceVisible(false);
    updateCoverUI(result.coverage_deg, state.readings, true);
    setSpeedVisible(false);
    showFrozenSweepNeedle();
    if (opts.fromAdjust) setStatus("Sweep saved: watch at " + angleToClockLabel(clockFrameDeg(result.peak_bearing_deg)) + ".", true);

    var summary = {
      sweep_id: state.sweepId,
      start_ts: state.startTs,
      end_ts: state.endTs,
      readings: payload.readings,
      peak_bearing_deg: result.peak_bearing_deg,
      start_heading_deg: state.startHeading,
      end_heading_deg: state.endHeading,
    };

    if (opts.endedByStop) {
      state.pairWaiting = false;
      setTruth(false);
      setStatus("Spin stopped. Press Start spin when ready.", true);
      state.mode = "idle";
      setButtons();
      notifySweepEnded({ done: true, reason: state.reason || "stop", purpose: state.purpose, aborted: true, idle: true });
      return;
    }

    if (opts.offerPair && !state.pairFirst && state.purpose !== "cal") {
      state.pairWaiting = true;
      state.pairFirst = summary;
      state.mode = "await_pair";
      setButtons();
      setTruth(false);
      setStatus("First spin saved. Press Start spin when you are ready for an optional second spin.", true);
      notifySweepEnded({ done: true, reason: state.reason, purpose: state.purpose, offerPair: true });
      return;
    }

    if (state.pairWaiting && state.pairFirst) {
      finishPair(summary);
      state.pairWaiting = false;
      state.pairFirst = null;
      state.mode = "result";
      setTruth(false);
      setButtons();
      notifySweepEnded({ done: true, reason: state.reason, purpose: state.purpose, pair: true });
      return;
    }

    setTruth(false);
    if (opts.fromAdjust) {
      var entry = recordCompletedCalibration(result);
      if (entry) {
        resetWheelAfterSuccess(entry);
        notifySweepEnded({ done: true, reason: state.reason, purpose: state.purpose, aborted: false, saved: true });
        return;
      }
    }
    setButtons();
    notifySweepEnded({ done: true, reason: state.reason, purpose: state.purpose, aborted: false });
  }

  function finish(reason) {
    if (state.mode !== "running" && state.mode !== "fill_in") {
      if (reason === "stop") stopSpin("stop");
      return;
    }
    var fromFill = state.mode === "fill_in";
    if (state.timer) { clearTimeout(state.timer); state.timer = null; }
    if (state.tick) { clearInterval(state.tick); state.tick = null; }
    state.reason = reason || "stop";
    state.endTs = nowTs();
    var result = collectFinishResult();
    var missed = result.missed_bins || [];

    if (reason === "stop") {
      commitSweep(result, { offerPair: false, endedByStop: true });
      return;
    }

    // One fill-in pass for missed slices. Never loop. Stop always ends.
    if (missed.length && !fromFill && !state.fillInUsed && reason !== "accept" && reason !== "fill_timeout") {
      beginFillIn(missed);
      return;
    }

    beginAdjust(result);
  }

  function acceptSpin() {
    if (state.mode === "adjust") {
      commitAdjust();
      return;
    }
    if (state.mode === "fill_in" || state.mode === "running") finish("accept");
  }

  function commitAdjust() {
    var result = state.result || collectFinishResult();
    var original = state.originalPeak != null ? state.originalPeak : result.peak_bearing_deg;
    var adjusted = state.adjustedPeak != null ? state.adjustedPeak : original;
    result.original_peak_bearing_deg = original;
    result.adjusted_peak_bearing_deg = adjusted;
    result.peak_bearing_deg = adjusted;
    result.peak_adjusted = original != null && adjusted != null && Math.round(wrapSigned(adjusted - original) * 10) / 10 !== 0;
    result.adjustment_deg = (original != null && adjusted != null)
      ? Math.round(wrapSigned(adjusted - original) * 10) / 10
      : 0;
    commitSweep(result, { offerPair: false, endedByStop: false, fromAdjust: true });
  }

  function redoSpin() {
    var purpose = state.purpose || "sweep";
    reset({ keepPurpose: true });
    startSweep({ purpose: purpose, fresh: true });
  }

  function stopSpin(reason) {
    reason = reason || "stop";
    if (state.mode === "running" || state.mode === "fill_in") {
      finish("stop");
      return;
    }
    if (state.mode === "await_pair" || state.mode === "result") {
      endSpinToIdle(reason);
    }
  }

  function endSpinToIdle(reason) {
    if (state.timer) { clearTimeout(state.timer); state.timer = null; }
    if (state.tick) { clearInterval(state.tick); state.tick = null; }
    var purpose = state.purpose;
    state.mode = "idle";
    state.pairWaiting = false;
    state.pairFirst = null;
    setPaceVisible(false);
    setSpeedVisible(false);
    setStatus(reason ? "Spin stopped. Press Start spin when ready." : FACE_HINT, true);
    setWarn("", false);
    setTruth(false);
    setButtons();
    notifySweepEnded({ done: true, reason: reason || "stop", purpose: purpose, aborted: true, idle: true });
  }

  function onRssi(addr, name, rssi) {
    if (state.mode !== "running" && state.mode !== "fill_in") return;
    if (!isTargetAd(addr, name)) return;
    if (rssi == null || !isFinite(rssi)) return;
    var h = headingNow();
    if (h == null) return;
    if (state.lastHeading != null) {
      var step = wrapSigned(h - state.lastHeading);
      if (step > 0) state.turnProgress += step;
      else state.turnProgress += Math.abs(step) * 0.15;
    }
    state.lastHeading = h;
    state.readings.push({ ts: nowTs(), rssi: Number(rssi), heading: h });
    state.headingSamples.push(h);
    noteSliceAd(h);
    if (state.mode === "fill_in") refreshFillInStatus();
    else refreshRunningStatus();
  }

  function onHeading(deg) {
    if (deg == null || !isFinite(deg)) return;
    if ((state.mode === "running" || state.mode === "fill_in") && state.lastHeading != null) {
      var step = wrapSigned(deg - state.lastHeading);
      if (step > 0) state.turnProgress += step;
      else state.turnProgress += Math.abs(step) * 0.15;
    }
    state.lastHeading = deg;
    if (state.mode === "running") {
      state.headingSamples.push(deg);
      noteSlicePresence(deg);
      updateFacingMarker();
    } else if (state.mode === "fill_in") {
      state.headingSamples.push(deg);
      noteSlicePresence(deg);
      updateFacingMarker();
    } else if (state.mode === "adjust" || state.mode === "result" || state.mode === "await_pair") {
      // Needle is frozen in the start-heading clock frame. Do not follow live heading.
    }
  }

  function onHourTap(/* hour */) {
    // Auto-truth from start/end heading; Watch-at taps go to the normal label+feedback path.
    return false;
  }

  function reset(opts) {
    opts = opts || {};
    if (state.timer) { clearTimeout(state.timer); state.timer = null; }
    if (state.tick) { clearInterval(state.tick); state.tick = null; }
    var keepPurpose = opts.keepPurpose ? state.purpose : "sweep";
    state.mode = "idle";
    state.result = null;
    state.readings = [];
    state.headingSamples = [];
    state.startHeading = null;
    state.endHeading = null;
    state.turnProgress = 0;
    state.pairWaiting = false;
    state.pairFirst = null;
    state.purpose = keepPurpose;
    state.fillInUsed = false;
    state.fillMissed = [];
    state.originalPeak = null;
    state.adjustedPeak = null;
    state.sliceAds = [];
    state.sliceDwellMs = [];
    state.sliceGreen = [];
    state.sliceFacing = null;
    state.sliceFaceAt = null;
    state.lastCueSlice = null;
    state.sliceCueCount = 0;
    setButtons();
    setStatus("", false);
    setResultText("", false);
    setPairText("", false);
    setWarn("", false);
    setTruth(false);
    setStatus(FACE_HINT, true);
    setResultText("", false);
    setPairText("", false);
    setWarn("", false);
    setSweepNeedle(null, false);
    resetTurnSpeed();
    setSpeedVisible(false);
    setPaceVisible(false);
    updateCoverUI(0, [], false);
    var clock = $("dfClock") || document.querySelector(".df-clock");
    if (clock) clock.classList.remove("is-adjusting");
  }

  function isSweeping() { return state.mode === "running" || state.mode === "fill_in"; }
  function isActive() { return state.mode === "running" || state.mode === "fill_in" || state.mode === "result" || state.mode === "await_pair" || state.mode === "adjust"; }

  function verifyShow(opts) {
    opts = opts || {};
    var peak = opts.peak_bearing_deg != null ? opts.peak_bearing_deg : 120;
    var heading = opts.heading_now != null ? opts.heading_now : 30;
    var startH = opts.start_heading_deg != null ? opts.start_heading_deg : heading;
    state.mode = "result";
    state.sweepId = "sw-verify";
    state.startHeading = startH;
    state.lastHeading = heading;
    state.result = {
      peak_bearing_deg: peak,
      peak_db: opts.peak_db != null ? opts.peak_db : -52,
      median_db: opts.median_db != null ? opts.median_db : -70,
      coverage_deg: opts.coverage_deg != null ? opts.coverage_deg : 348,
      n_readings: opts.n_readings != null ? opts.n_readings : 16,
      confidence: opts.confidence != null ? opts.confidence : 17.4,
      warn: !!opts.warn,
    };
    state.originalPeak = peak;
    state.adjustedPeak = peak;
    var rel = clockFrameDeg(peak);
    setButtons();
    setStatus(adjustLabel(true), true);
    setResultText("", false);
    setPairText(
      "Pair  peak 1 118°  ·  peak 2 121°  ·  difference 3°\n" +
        "Error vs start heading  ·  sweep 1: 8°  ·  sweep 2: 11°\n" +
        "Circular correlation of RSSI-vs-heading: 0.91",
      true
    );
    setWarn(opts.warn ? "Some hours are not green. Hold at the next open one, or Accept / Stop." : "", !!opts.warn);
    setTruth(false);
    state.mode = "adjust";
    setSweepNeedle(rel, true);
    setSpeedVisible(false);
    var vSpeed = opts.speed_deg_s != null ? opts.speed_deg_s : PACE_DEG_PER_S;
    updateSpeedUI(vSpeed);
    var vReadings = opts.readings;
    if (!vReadings) {
      vReadings = [];
      var skipped = opts.missed_bins || [5, 8];
      for (var bi = 0; bi < 12; bi++) {
        if (skipped.indexOf(bi) >= 0) continue;
        vReadings.push({ ts: 0, rssi: -70, heading: bi * 30 + 15 });
      }
    }
    var vCov = opts.coverage_deg != null ? opts.coverage_deg : 348;
    updateCoverUI(vCov, vReadings, true);
    if (opts.missed_bins ? opts.missed_bins.length : true) {
      setWarn("Some hours are not green. Hold at the next open one, or Accept / Stop.", true);
    }
    var paceDeg = opts.pace_deg != null ? opts.pace_deg : 90;
    var userDeg = opts.user_deg != null ? opts.user_deg : 88;
    setPaceMarkers(paceDeg, userDeg, false);
    setPaceVisible(false);
    updateAdjustUi();
    var startBtn = $("dfSweepStart");
    if (startBtn) startBtn.textContent = "Start spin";
    var ring = $("dfCompassRing");
    if (ring) {
      ring.classList.remove("is-missing");
      ring.removeAttribute("transform");
      ring.style.transform = "rotate(" + -heading + "deg)";
    }
    var note = $("dfCompassNote");
    if (note) note.hidden = true;
    function writeGeom() {
      var svg = document.querySelector(".df-clock");
      var face = svg && svg.querySelector(".df-clock-face circle");
      var needle = $("dfSweepNeedle");
      var out = $("sweepVerifyGeom");
      if (!out) {
        out = document.createElement("pre");
        out.id = "sweepVerifyGeom";
        out.style.cssText = "position:absolute;left:-9999px;height:1px;overflow:hidden;";
        var box = $("dfSweep") || document.body;
        box.appendChild(out);
      }
      if (!face || !needle) {
        out.textContent = JSON.stringify({ ok: false, error: "missing elements" });
        return;
      }
      var fr = face.getBoundingClientRect();
      var nr = needle.getBoundingClientRect();
      var cx = fr.left + fr.width / 2;
      var cy = fr.top + fr.height / 2;
      var r = Math.min(fr.width, fr.height) / 2;
      var corners = [[nr.left, nr.top], [nr.right, nr.top], [nr.left, nr.bottom], [nr.right, nr.bottom]];
      var maxd = 0;
      for (var i = 0; i < corners.length; i++) {
        var d = Math.hypot(corners[i][0] - cx, corners[i][1] - cy);
        if (d > maxd) maxd = d;
      }
      var paceEl = $("dfSweepPaceDot");
      var headEl = $("dfSweepHeadDot");
      var pr = paceEl ? paceEl.getBoundingClientRect() : null;
      var hr = headEl ? headEl.getBoundingClientRect() : null;
      var payload = {
        ok: maxd <= r + 1.5,
        relative_bearing_deg: rel,
        peak_bearing_deg: peak,
        heading_now: heading,
        pace_deg: paceDeg,
        user_deg: userDeg,
        face_r_px: Math.round(r * 10) / 10,
        needle_aabb_max_r_px: Math.round(maxd * 10) / 10,
        pace_visible: !!(pr && pr.width > 0),
        head_visible: !!(hr && hr.width > 0),
        viewport: { w: window.innerWidth, h: window.innerHeight },
      };
      out.textContent = JSON.stringify(payload);
      document.documentElement.setAttribute("data-sweep-verify", JSON.stringify(payload));
    }
    requestAnimationFrame(function () { requestAnimationFrame(writeGeom); });
    return { relative_bearing_deg: rel, peak_bearing_deg: peak, heading_now: heading, pace_deg: paceDeg, user_deg: userDeg };
  }

  function bind() {
    ensureCoverBins();
    var start = $("dfSweepStart");
    var stop = $("dfSweepStop");
    var resetBtn = $("dfSweepReset");
    var acceptBtn = $("dfSweepAccept");
    if (start) start.addEventListener("click", function () { startSweep(); });
    if (stop) stop.addEventListener("click", function () { stopSpin("stop"); });
    if (resetBtn) resetBtn.addEventListener("click", function () { redoSpin(); });
    if (acceptBtn) acceptBtn.addEventListener("click", function () { acceptSpin(); });
    var nudgeL = $("dfSweepNudgeLeft");
    var nudgeR = $("dfSweepNudgeRight");
    if (nudgeL) nudgeL.addEventListener("click", function () { nudgeAdjust(-5); });
    if (nudgeR) nudgeR.addEventListener("click", function () { nudgeAdjust(5); });
    bindAdjustDrag();
    setButtons();
    setTruth(false);
    setStatus(FACE_HINT, true);
    setResultText("", false);
    setPairText("", false);
    setWarn("", false);
    var params = new URLSearchParams(location.search);
    if (params.get("verifySweep") === "1") {
      var keep = $("dfPredictor");
      var panel = keep ? keep.closest(".panel") : null;
      if (panel && panel.parentElement) {
        var kids = Array.prototype.slice.call(panel.parentElement.children);
        kids.forEach(function (n) {
          if (n !== panel && n.id !== "dfWalkPanel") n.style.display = "none";
        });
      }
      var fb = $("dfFeedback");
      if (fb) fb.style.display = "none";
      var right = $("dfFeedbackRight");
      if (right) right.style.display = "none";
      if (keep && keep.parentElement) {
        Array.prototype.slice.call(keep.parentElement.children).forEach(function (n) {
          if (n !== keep && n.id !== "dfWalkPanel") n.style.display = "none";
        });
      }
      verifyShow({
        peak_bearing_deg: 120,
        heading_now: 30,
        start_heading_deg: 30,
        speed_deg_s: PACE_DEG_PER_S,
        coverage_deg: 335,
        missed_bins: [5, 8],
        pace_deg: 90,
        user_deg: 88,
      });
      if (keep) {
        keep.scrollIntoView({ block: "start" });
        window.scrollTo(0, 0);
      }
      setTimeout(function () {
        verifyShow({
          peak_bearing_deg: 120,
          heading_now: 30,
          start_heading_deg: 30,
          speed_deg_s: PACE_DEG_PER_S,
          coverage_deg: 335,
          missed_bins: [5, 8],
          pace_deg: 90,
          user_deg: 88,
        });
        var walk = $("dfWalkPanel");
        if (walk) walk.scrollIntoView({ block: "start" });
        window.scrollTo(0, 0);
      }, 600);
    }
  }

  var api = {
    BIN_DEG: BIN_DEG,
    PACE_PERIOD_S: PACE_PERIOD_S,
    PACE_DEG_PER_S: PACE_DEG_PER_S,
    COVER_FINISH_DEG: COVER_FINISH_DEG,
    COVER_WARN_DEG: COVER_WARN_DEG,
    BACK_TO_START_DEG: BACK_TO_START_DEG,
    MIN_READINGS_WARN: MIN_READINGS_WARN,
    TIMEOUT_MS: TIMEOUT_MS,
    SPEED_MIN_OK: SPEED_MIN_OK,
    SPEED_MAX_OK: SPEED_MAX_OK,
    wrapDeg: wrapDeg,
    wrapSigned: wrapSigned,
    coverageDeg: coverageDeg,
    circularMean: circularMean,
    computePeak: computePeak,
    relativeBearing: relativeBearing,
    hourFromBearing: hourFromBearing,
    angleToClockLabel: angleToClockLabel,
    circErr: circErr,
    binRssiProfile: binRssiProfile,
    circularCorrelation: circularCorrelation,
    bind: bind,
    onRssi: onRssi,
    onHeading: onHeading,
    onHourTap: onHourTap,
    startSweep: startSweep,
    finish: finish,
    reset: reset,
    stopSpin: stopSpin,
    redoSpin: redoSpin,
    acceptSpin: acceptSpin,
    beginAdjust: beginAdjust,
    nudgeAdjust: nudgeAdjust,
    setAdjustFromClockDeg: setAdjustFromClockDeg,
    isSweeping: isSweeping,
    isActive: isActive,
    clockSlice: clockSlice,
    sliceHourLabel: sliceHourLabel,
    adsNeeded: adsNeeded,
    allSlicesGreen: allSlicesGreen,
    ungreenSlices: ungreenSlices,
    turnGuide: turnGuide,
    getSessionCalibrations: function () { return sessionCalibrations.slice(); },
    clearSessionCalibrations: clearSessionCalibrations,
    hideResultNeedle: function () { setSweepNeedle(null, false); },
    facingMarkerGeom: facingMarkerGeom,
    polar: polar,
    verifyShow: verifyShow,
    getState: function () { return state; },
  };

  if (typeof module !== "undefined" && module.exports) module.exports = api;
  root.BleDfSweep = api;
})(typeof globalThis !== "undefined" ? globalThis : this);
