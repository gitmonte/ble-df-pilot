(function () {
  "use strict";

  const UPLOAD_URL = "/ble-df-collector/upload";
  const MIC_RATE = 48000;

  const el = (id) => document.getElementById(id);
  const stateLabel = el("stateLabel");
  const sessionLabel = el("sessionLabel");
  const actionStatus = el("actionStatus");
  const bleStatus = el("bleStatus");
  const blePageAdsRate = el("blePageAdsRate");
  const bleStrongest = el("bleStrongest");
  const bleRssiSkipped = el("bleRssiSkipped");
  const blePreview = el("blePreview");
  const bleGattStatus = el("bleGattStatus");
  const sensorStatus = el("sensorStatus");
  const sensorPreview = el("sensorPreview");
  const geoStatus = el("geoStatus");
  const geoPreview = el("geoPreview");
  const micStatus = el("micStatus");
  const micMeter = el("micMeter");
  const micLevelReadout = el("micLevelReadout");

  const BLE_STRONGEST_WINDOW_MS = 4000;
  let pageBleIngestCount = 0;
  let pageBleTargetIngestCount = 0;
  let pageBleIngestWindowStart = performance.now();
  let lastNativeAdsPerSec = null;

  function setBleStatus(text, kind) {
    if (!bleStatus) return;
    bleStatus.textContent = text;
    bleStatus.className = "status-line" + (kind === "err" ? " err" : kind === "ok" ? " ok" : "");
  }

  function notePageBleIngest() {
    pageBleIngestCount++;
  }

  function refreshPageBleAdsRate(now) {
    if (!blePageAdsRate) return;
    now = now || performance.now();
    const elapsed = (now - pageBleIngestWindowStart) / 1000;
    const pageRate = elapsed > 0 ? pageBleIngestCount / elapsed : 0;
    const targetRate = elapsed > 0 ? pageBleTargetIngestCount / elapsed : 0;
    let splitPart = "";
    try {
      if (window.AndroidBleDf && typeof window.AndroidBleDf.getBleAdsPerSec === "function") {
        const n = parseFloat(window.AndroidBleDf.getBleAdsPerSec());
        if (isFinite(n)) lastNativeAdsPerSec = n;
      }
      if (window.AndroidBleDf && typeof window.AndroidBleDf.getLeAdsSplitPerSec === "function") {
        const raw = window.AndroidBleDf.getLeAdsSplitPerSec();
        const parts = String(raw).split(",");
        if (parts.length >= 2) {
          const disc = parseFloat(parts[0]);
          const noDisc = parseFloat(parts[1]);
          if (isFinite(disc) && isFinite(noDisc)) {
            splitPart = "LE ads/s: " + disc.toFixed(1) + " (disc) / " + noDisc.toFixed(1) + " (no disc) · ";
          }
        }
      }
    } catch (_) {}
    const nativePart = lastNativeAdsPerSec != null ? "Native ads/s: " + lastNativeAdsPerSec.toFixed(1) + " · " : "";
    blePageAdsRate.textContent = splitPart + nativePart + "Page ads/s: " + pageRate.toFixed(1) + " · Target ads/s: " + targetRate.toFixed(1);
    pageBleIngestCount = 0;
    pageBleTargetIngestCount = 0;
    pageBleIngestWindowStart = now;
  }

  let phase = "idle";
  let sessionId = null;
  let perfOrigin = null;
  let phoneClockStartMs = null;
  let gpsStartMs = null;
  let records = [];
  let pcmChunks = [];
  let wakeLockSentinel = null;

  let bleScan = null;
  let bleAdListenerAttached = false;
  let watchedBleDevices = [];
  let blePreviewLines = [];
  let bleRecentAds = [];
  let strongestTick = null;
  let signalCheckTick = null;
  let rewatchTick = null;
  let bleRssiSkippedCount = 0;
  let lastPassiveRssiLine = "Passive: —";
  let lastGattRssiLine = "GATT: —";
  let nativeRssiMode = "passive";
  const bgBleThrottleMs = new Map();
  const REWATCH_INTERVAL_MS = 20000;
  const QUIET_REWATCH_MS = 8000;
  const MIN_REWATCH_GAP_MS = 8000;
  let lastNativeRecoverMs = 0;
  let alertAudioCtx = null;
  let magnetometerFailReason = null;
  let geoWatchId = null;
  let lastGeo = null;
  let geoFixes = [];
  let sensors = [];
  let lastSensor = {};
  let audioCtx = null;
  let micStream = null;
  let micSource = null;
  let analyser = null;
  let recorderNode = null;
  let meterRaf = null;
  let cameraStream = null;
  let previewStarted = false;

  function ts() {
    return Math.round(performance.now() - (perfOrigin || 0));
  }

  function setAction(msg, isErr) {
    actionStatus.textContent = msg || "";
    actionStatus.className = "status-line" + (isErr ? " err" : msg ? " ok" : "");
  }

  function setState(text) {
    stateLabel.textContent = "State: " + text;
  }

  function setStepCue(text) {
    const node = document.getElementById("dfSweepStatus");
    if (!node) return;
    const msg = text || "";
    node.hidden = !msg;
    node.textContent = msg;
  }

  function setStepWarn(text) {
    const node = document.getElementById("dfSweepWarn");
    if (!node) return;
    const msg = text || "";
    node.hidden = !msg;
    node.textContent = msg;
  }

  function requestNativeScanRecover() {
    if (!inNativeApp()) return;
    const now = performance.now();
    if (lastNativeRecoverMs && now - lastNativeRecoverMs < 8000) return;
    lastNativeRecoverMs = now;
    notifyNative("restartScan");
  }

  function syncSaveButtons() {
    const hasSession = !!sessionId;
    const native = inNativeApp();
    const canSave = native || (hasSession && (phase === "stopped" || phase === "recording" || (records && records.length)));
    if (el("btnUpload")) el("btnUpload").disabled = !canSave;
    if (el("btnClear")) el("btnClear").disabled = !(hasSession && phase === "stopped");
    if (el("btnStop")) el("btnStop").disabled = !(phase === "recording" || (native && !nativeStopSent));
    if (el("btnStart")) el("btnStart").disabled = phase === "recording";
  }

  let nativeStopSent = false;

  function requestNativeStopAndUpload() {
    if (nativeStopSent) return;
    nativeStopSent = true;
    if (window.AndroidBleDf && typeof window.AndroidBleDf.stopAndUpload === "function") {
      notifyNative("stopAndUpload");
      return;
    }
    notifyNative("sessionStopped", sessionId || "page-stop");
  }

  function syncStartSpinForCal() {
    const start = document.getElementById("dfSweepStart");
    if (!start) return;
    const sweeping = window.BleDfSweep && typeof window.BleDfSweep.isSweeping === "function" && window.BleDfSweep.isSweeping();
    if (sweeping) return;
    const calibrating = !!(calState && calState.phase && calState.phase !== "spin");
    start.hidden = false;
    start.disabled = calibrating;
    start.textContent = "Start spin";
  }

  function recordSourceDefault(type, payload) {
    if (!payload || typeof payload !== "object") return payload;
    if (type === "scan" || type === "sensor" || type === "geo") {
      if (payload.source == null) payload.source = "browser";
    }
    return payload;
  }

  function pushRecord(type, payload) {
    if (phase !== "recording") return;
    records.push({ timestamp: ts(), type: type, payload: recordSourceDefault(type, payload) });
  }

  function notifyNative(method, arg) {
    try {
      if (window.AndroidBleDf && typeof window.AndroidBleDf[method] === "function") {
        window.AndroidBleDf[method](arg == null ? "" : String(arg));
      }
    } catch (_) {}
  }

  function notifyNativeTarget() {
    const names = watchedBleDevices
      .filter((w) => w.watching)
      .map((w) => (w.name || w.id || ""))
      .filter(Boolean);
    notifyNative("setTarget", names.join("\n"));
  }

  function nativeMatchesPicked(name, isTarget) {
    if (isTarget) return true;
    if (!name) return false;
    const n = String(name);
    if (n.indexOf("COROS VERTIX") !== -1) return true;
    return watchedBleDevices.some((w) => w.watching && w.name && w.name === n);
  }

  function predIdForNative(addr, name, isTarget) {
    const p = window.BleDfPredictor;
    const tid = p && typeof p.getTargetId === "function" ? p.getTargetId() : null;
    if (tid && nativeMatchesPicked(name, isTarget)) return tid;
    return addr;
  }

  function refreshBleDualPreview() {
    if (!blePreview) return;
  blePreview.textContent = lastPassiveRssiLine + "\n" + lastGattRssiLine;
  }

  function syncNativeRssiModeUi() {
    const row = el("nativeRssiModeRow");
    const probeRow = el("probeWritesRow");
    if (!inNativeApp()) {
      if (row) row.hidden = true;
      if (probeRow) probeRow.hidden = true;
      return;
    }
    if (row) row.hidden = false;
    if (probeRow) probeRow.hidden = false;
    const passive = el("rssiModePassive");
    const gatt = el("rssiModeGatt");
    if (passive) passive.checked = nativeRssiMode === "passive";
    if (gatt) gatt.checked = nativeRssiMode === "gatt";
  }

  function bindNativeRssiModeControls() {
    const passive = el("rssiModePassive");
    const gatt = el("rssiModeGatt");
    const probe = el("probeWrites");
    if (passive) {
      passive.addEventListener("change", () => {
        if (!passive.checked) return;
        nativeRssiMode = "passive";
        notifyNative("setRssiMode", "passive");
        if (bleGattStatus) bleGattStatus.textContent = "GATT RSSI: idle (passive mode)";
      });
    }
    if (gatt) {
      gatt.addEventListener("change", () => {
        if (!gatt.checked) return;
        nativeRssiMode = "gatt";
        notifyNative("setRssiMode", "gatt");
        if (bleGattStatus) bleGattStatus.textContent = "GATT RSSI: connecting…";
      });
    }
    if (probe) {
      probe.addEventListener("change", () => {
        notifyNative("setProbeWrites", probe.checked ? "true" : "false");
      });
    }
    syncNativeRssiModeUi();
  }

  function bindClassicDiscoveryControls() {
    const row = el("classicDiscoveryRow");
    const toggle = el("classicDiscoveryToggle");
    if (!row || !toggle) return;
    if (!inNativeApp()) return;
    row.hidden = false;
    try {
      if (window.AndroidBleDf && typeof window.AndroidBleDf.getClassicDiscovery === "function") {
        const cur = window.AndroidBleDf.getClassicDiscovery();
        toggle.checked = cur !== "false" && cur !== "0";
      }
    } catch (_) {}
    toggle.addEventListener("change", () => {
      notifyNative("setClassicDiscovery", toggle.checked ? "true" : "false");
    });
  }

  function ingestNativeClassicPayload(p, rec) {
    const addr = p.address || p.id || "unknown";
    const name = p.name != null && p.name !== "" ? p.name : null;
    let rssi = null;
    if (p.rssi != null && isValidBleRssi(p.rssi)) rssi = p.rssi;
    else if (p.rssi != null && Number.isFinite(p.rssi)) rssi = p.rssi;
    rememberNativeDevice(addr, name, rssi, {
      hasClassic: true,
      classLabel: p.device_class_label != null ? p.device_class_label : null,
    });
    const isTargetRow = !!p.is_target || (nativePickedAddr && addr === nativePickedAddr);
    if (isTargetRow && nativePickedAddr && addr === nativePickedAddr && rssi != null) {
      touchWatchedAd(addr, rssi);
    }
    scheduleNativeDevicePickerRender(false);
  }

  function ingestNativeBle(rec) {
    const p = rec && rec.payload ? rec.payload : rec || {};
    if (p.source === "classic" || p.bt_classic) {
      ingestNativeClassicPayload(p, rec);
      return;
    }
    if (p.text === "gatt_connect_failed") {
      ingestNativeEvent(rec);
      return;
    }
    const recordType = (rec && rec.record_type) || p.record_type || "";
    const rssi = p.rssi;
    if (recordType === "gatt_rssi") {
      if (isValidBleRssi(rssi)) {
        const addr = p.address || "unknown";
        const rssiTxt = String(rssi).padStart(4, " ");
        lastGattRssiLine = "[GATT] " + addr + " · " + rssiTxt + " dBm";
        if (bleGattStatus) {
          bleGattStatus.textContent = "GATT RSSI: " + rssi + " dBm (" + addr + ")";
          bleGattStatus.className = "status-line ok";
        }
        refreshBleDualPreview();
        if (phase === "recording") {
          pushRecord("gatt_rssi", Object.assign({ source: "native" }, p));
        }
        if (window.BleDfPredictor && nativeRssiMode === "gatt") {
          window.BleDfPredictor.noteRssi(addr, p.name || null, rssi);
        }
      }
      return;
    }
    if (!isValidBleRssi(rssi)) {
      bleRssiSkippedCount++;
      refreshBleRssiSkippedUI();
      return;
    }
    const addr = p.address || p.id || "unknown";
    const isTargetRow = !!p.is_target || (nativePickedAddr && addr === nativePickedAddr);
    if (!isTargetRow) {
      const now = performance.now();
      const last = bgBleThrottleMs.get(addr) || 0;
      if (now - last < 400) return;
      bgBleThrottleMs.set(addr, now);
    }
    const name = p.name != null ? p.name : null;
    const payload = {
      address: addr,
      id: addr,
      name: name,
      rssi: rssi,
      txPower: p.txPower != null ? p.txPower : null,
      uuids: p.uuids || [],
      manufacturerData: p.manufacturerData || [],
      scanRecordHex: p.scanRecordHex || null,
      primaryPhy: p.primaryPhy != null ? p.primaryPhy : null,
      secondaryPhy: p.secondaryPhy != null ? p.secondaryPhy : null,
      connectable: p.connectable != null ? p.connectable : null,
      is_target: !!p.is_target,
      source: "native",
      ts_wall_ms: rec && rec.ts_wall_ms != null ? rec.ts_wall_ms : null,
      elapsed_realtime_ns: rec && rec.elapsed_realtime_ns != null ? rec.elapsed_realtime_ns : null,
    };
    rememberNativeDevice(addr, name, rssi, { hasLe: true });
    notePageBleIngest();
    if (isTargetRow) pageBleTargetIngestCount++;
    if (nativePickedAddr && addr === nativePickedAddr) payload.is_target = true;
    if (phase === "recording") pushRecord("scan", payload);
    let predId = predIdForNative(addr, name, payload.is_target);
    if (nativePickedAddr && (addr === nativePickedAddr || payload.is_target || nativeMatchesPicked(name, payload.is_target))) {
      predId = nativePickedAddr;
    }
    touchWatchedAd(predId, rssi);
    touchWatchedAd(addr, rssi);
    if (isTargetRow && window.BleDfPredictor) window.BleDfPredictor.noteRssi(predId, name, rssi);
    if (isTargetRow && window.BleDfSweep && typeof window.BleDfSweep.onRssi === "function") {
      window.BleDfSweep.onRssi(predId, name, rssi);
    }
    const rssiTxt = String(rssi).padStart(4, " ");
    const line = "[passive] " + (name || "(no name)") + " · " + addr + " · " + rssiTxt + " dBm";
    lastPassiveRssiLine = line;
    refreshBleDualPreview();
    blePreview.textContent = trimPreview(blePreviewLines, line);
    bleRecentAds.push({ address: addr, name: name, rssi: rssi, t: performance.now() });
    ensureStrongestTicker();
    refreshBleStrongest();
  }

  function ingestNativeSensor(rec) {
    const p = rec && rec.payload ? rec.payload : rec || {};
    const payload = {
      type: p.type || p.sensor || "sensor",
      values: p.values != null ? p.values : p,
      source: "native",
      accuracy: p.accuracy != null ? p.accuracy : null,
      sensor_name: p.sensor_name || null,
    };
    if (phase === "recording") pushRecord("sensor", payload);
    lastSensor["native:" + payload.type] = payload.values;
    const useNativeFallback = inNativeApp() && typeof Accelerometer === "undefined";
    const typ = payload.type;
    const xyz = valuesAsXyz(payload.values);
    if (useNativeFallback && xyz && (
      typ === "accelerometer" || typ === "gyroscope" || typ === "magnetometer" ||
      typ === "magnetometer_uncalibrated" || typ === "gravity" || typ === "linear_acceleration"
    )) {
      const key = typ === "magnetometer_uncalibrated" ? "magnetometer" : typ;
      lastSensor[key] = { x: xyz.x, y: xyz.y, z: xyz.z };
      if (typ.indexOf("magnetometer") === 0) magnetometerFailReason = null;
    }
    const quat = (typ === "rotation_vector" || typ === "geomagnetic_rotation_vector" || typ === "game_rotation_vector")
      ? quaternionOf(payload.values)
      : null;
    if (useNativeFallback && quat) {
      lastSensor.absolute_orientation = { quaternion: quat };
    }
    if (useNativeFallback && window.BleDfPredictor && xyz) {
      if (typ === "accelerometer") window.BleDfPredictor.noteAccel(xyz.x, xyz.y, xyz.z);
      if (typ === "gyroscope") window.BleDfPredictor.noteGyro(xyz.x, xyz.y, xyz.z);
    }
    if (typ === NATIVE_HEADING_SENSOR && quat) feedHeadingFromQuaternion(quat);
    refreshSensorPreview();
  }


  const NATIVE_HEADING_SENSOR = "rotation_vector";

  function feedHeadingFromQuaternion(quaternion) {
    const predictor = window.BleDfPredictor;
    if (!predictor) return;
    predictor.noteCompass(quaternion);
    const gpsHeading = lastGeo && lastGeo.heading;
    const hasGpsHeading = gpsHeading != null && isFinite(gpsHeading);
    if (!hasGpsHeading) predictor.noteModelHeadingFromQuaternion(quaternion);
  }

  function inNativeApp() {
    try {
      return !!(window.AndroidBleDf);
    } catch (_) {
      return false;
    }
  }

  const nativeDevices = new Map();
  let nativePickedAddr = null;
  const NATIVE_DEVICE_STALE_MS = 30000;
  const NATIVE_LIST_RENDER_MS = 1000;
  let nativeListRenderTimer = null;
  let nativeListRenderPending = false;
  let nativeListTick = null;

  function isCorosName(name) {
    return !!(name && String(name).indexOf("COROS VERTIX") !== -1);
  }

  function rememberNativeDevice(addr, name, rssi, flags) {
    flags = flags || {};
    const isNew = !nativeDevices.has(addr);
    const prev = nativeDevices.get(addr) || {};
    let mergedName = prev.name || null;
    if (name != null && String(name).trim()) mergedName = name;
    if (flags.hasClassic && name != null && String(name).trim()) mergedName = name;
    nativeDevices.set(addr, {
      address: addr,
      name: mergedName,
      rssi: rssi != null ? rssi : prev.rssi,
      hasLe: !!(flags.hasLe || prev.hasLe),
      hasClassic: !!(flags.hasClassic || prev.hasClassic),
      classLabel: flags.classLabel || prev.classLabel || null,
      lastSeen: performance.now(),
    });
    ensureNativeDeviceTicker();
    scheduleNativeDevicePickerRender(isNew);
  }

  function pruneStaleNativeDevices() {
    const now = performance.now();
    nativeDevices.forEach((d, addr) => {
      if (now - d.lastSeen >= NATIVE_DEVICE_STALE_MS) nativeDevices.delete(addr);
    });
  }

  function ensureNativeDeviceTicker() {
    if (nativeListTick != null) return;
    nativeListTick = setInterval(function () {
      const before = nativeDevices.size;
      pruneStaleNativeDevices();
      scheduleNativeDevicePickerRender(nativeDevices.size !== before);
    }, NATIVE_LIST_RENDER_MS);
  }

  function scheduleNativeDevicePickerRender(immediate) {
    if (immediate) {
      if (nativeListRenderTimer != null) {
        clearTimeout(nativeListRenderTimer);
        nativeListRenderTimer = null;
      }
      nativeListRenderPending = false;
      renderNativeDevicePicker();
      nativeListRenderTimer = setTimeout(flushNativeDevicePickerRender, NATIVE_LIST_RENDER_MS);
      return;
    }
    if (nativeListRenderTimer != null) {
      nativeListRenderPending = true;
      return;
    }
    renderNativeDevicePicker();
    nativeListRenderTimer = setTimeout(flushNativeDevicePickerRender, NATIVE_LIST_RENDER_MS);
  }

  function flushNativeDevicePickerRender() {
    nativeListRenderTimer = null;
    if (nativeListRenderPending) {
      nativeListRenderPending = false;
      renderNativeDevicePicker();
      nativeListRenderTimer = setTimeout(flushNativeDevicePickerRender, NATIVE_LIST_RENDER_MS);
    }
  }

  function isPinnedNativeDevice(d) {
    if (!d) return false;
    if (nativePickedAddr && d.address === nativePickedAddr) return true;
    return isCorosName(d.name);
  }

  function compareNativeDevices(a, b) {
    const ap = isPinnedNativeDevice(a) ? 1 : 0;
    const bp = isPinnedNativeDevice(b) ? 1 : 0;
    if (bp !== ap) return bp - ap;
    const ar = a.rssi != null && Number.isFinite(a.rssi) ? a.rssi : -999;
    const br = b.rssi != null && Number.isFinite(b.rssi) ? b.rssi : -999;
    return br - ar;
  }

  function nativeDeviceRowText(d) {
    const badges = [];
    if (d.hasLe) badges.push("LE");
    if (d.hasClassic) badges.push("Classic");
    const badge = badges.length ? " [" + badges.join("+") + "]" : "";
    const classBit = d.classLabel ? " " + d.classLabel : "";
    const label = (d.name || "(no name)") + badge + classBit;
    const rssi = d.rssi != null ? String(d.rssi).padStart(4, " ") : "   ?";
    return label + "  \u00b7  " + d.address + "  \u00b7  " + rssi + " dBm";
  }

  function selectedDeviceType() {
    const sel = el("nativeDeviceType");
    return sel && sel.value ? sel.value : "other";
  }

  function deviceTypeLabel() {
    const t = selectedDeviceType();
    if (t === "headphones") return "Headphones";
    if (t === "watch") return "Watch";
    return "Other";
  }

  function notifyTargetDevice(addr, name, type) {
    const json = JSON.stringify({ name: name || "", address: addr || "", type: type || "other" });
    try {
      if (window.AndroidBleDf && typeof window.AndroidBleDf.setTargetDevice === "function") {
        window.AndroidBleDf.setTargetDevice(json);
        return;
      }
    } catch (_) {}
    notifyNative("setTarget", [name, addr].filter(Boolean).join("\n"));
  }

  function refreshTaggedDeviceUi() {
    const node = el("nativeTaggedDevice");
    if (!node) return;
    if (!nativePickedAddr) {
      node.textContent =
        "Tagged target: (none — " + deviceTypeLabel() + " filter; tap a device to tag)";
      return;
    }
    const dev = nativeDevices.get(nativePickedAddr);
    const name = (dev && dev.name) || nativePickedAddr;
    const tail = nativePickedAddr.slice(-8);
    node.textContent = "Tagged target: " + name + " · " + selectedDeviceType() + " · …" + tail;
  }

  function onNativeDeviceTypeChanged() {
    const t = selectedDeviceType();
    notifyNative("setTargetDeviceType", t);
    refreshTaggedDeviceUi();
  }

  function pickNativeDevice(addr) {
    const dev = nativeDevices.get(addr);
    if (!dev) return;
    notifyNative("breadcrumb", "picker_device_selected");
    nativePickedAddr = addr;
    const name = dev.name || addr;
    let entry = watchedBleDevices.find((w) => w.id === addr);
    if (!entry) {
      entry = {
        id: addr,
        name: dev.name,
        device: null,
        watching: true,
        err: null,
        listenerAttached: true,
        gattDiscListenerAttached: false,
        lastAdMs: performance.now(),
        lastRssi: dev.rssi,
        watchStartMs: performance.now(),
        signalLost: false,
        needsUserRewatch: false,
        rewatchErr: null,
        watchAbortController: null,
        watchGen: 0,
        rewatchInFlight: false,
        lastRewatchMs: null,
        native: true,
      };
      watchedBleDevices.push(entry);
    } else {
      entry.name = dev.name;
      entry.watching = true;
      entry.err = null;
      entry.native = true;
      entry.lastAdMs = performance.now();
      if (dev.rssi != null) entry.lastRssi = dev.rssi;
      if (entry.watchStartMs == null) entry.watchStartMs = performance.now();
    }
    if (window.BleDfPredictor) window.BleDfPredictor.setTargetId(addr);
    notifyTargetDevice(addr, name, selectedDeviceType());
    refreshTaggedDeviceUi();
    refreshWatchedList();
    renderNativeDevicePicker();
    ensureStrongestTicker();
    ensureSignalCheckTicker();
    setBleStatus("BLE: native target " + name + " · " + addr, "ok");
  }

  function renderNativeDevicePicker() {
    const wrap = el("nativeDevicePicker");
    const list = el("nativeDeviceList");
    if (!wrap || !list) return;
    if (!inNativeApp()) {
      wrap.hidden = true;
      return;
    }
    wrap.hidden = false;
    pruneStaleNativeDevices();
    const rows = Array.from(nativeDevices.values()).sort(compareNativeDevices);
    const scrollTop = list.scrollTop;

    if (!rows.length) {
      Array.from(list.querySelectorAll(".native-device")).forEach((btn) => btn.remove());
      let empty = list.querySelector(".native-device-empty");
      if (!empty) {
        empty = document.createElement("p");
        empty.className = "native-device-empty";
        empty.textContent = "Waiting for nearby Bluetooth devices\u2026";
        list.appendChild(empty);
      }
      list.scrollTop = scrollTop;
      return;
    }

    const empty = list.querySelector(".native-device-empty");
    if (empty) empty.remove();

    const byAddr = new Map();
    Array.from(list.querySelectorAll(".native-device")).forEach((btn) => {
      const addr = btn.getAttribute("data-address");
      if (addr) byAddr.set(addr, btn);
    });

    const seen = new Set();
    let cursor = list.firstChild;
    rows.forEach((d) => {
      seen.add(d.address);
      let btn = byAddr.get(d.address);
      if (!btn) {
        btn = document.createElement("button");
        btn.type = "button";
        btn.className = "native-device";
        btn.setAttribute("data-address", d.address);
        btn.addEventListener("click", function () {
          pickNativeDevice(btn.getAttribute("data-address"));
        });
        byAddr.set(d.address, btn);
      }
      const text = nativeDeviceRowText(d);
      if (btn.textContent !== text) btn.textContent = text;
      btn.classList.toggle("is-coros", isCorosName(d.name));
      btn.classList.toggle("is-picked", d.address === nativePickedAddr);
      if (btn !== cursor) list.insertBefore(btn, cursor);
      cursor = btn.nextSibling;
    });

    byAddr.forEach((btn, addr) => {
      if (!seen.has(addr)) btn.remove();
    });

    list.scrollTop = scrollTop;
  }

  function applyNativeAppUi() {
    const bottomBar = el("dfBottomBar");
    if (bottomBar) bottomBar.hidden = inNativeApp();
    if (!inNativeApp()) return;
    const pre = document.querySelector(".preflight");
    if (pre) pre.hidden = true;
    const scanBtn = el("btnBleScan");
    if (scanBtn) scanBtn.hidden = true;
    const rewatchBtn = el("btnBleRewatch");
    if (rewatchBtn) rewatchBtn.hidden = true;
    const watchedList = el("bleWatchedList");
    if (watchedList) watchedList.hidden = true;
    const rewatchStatus = el("bleRewatchStatus");
    if (rewatchStatus) rewatchStatus.hidden = true;
    ensureNativeDeviceTicker();
    renderNativeDevicePicker();
    bindNativeRssiModeControls();
    bindClassicDiscoveryControls();
    const devType = el("nativeDeviceType");
    if (devType) devType.addEventListener("change", onNativeDeviceTypeChanged);
    refreshTaggedDeviceUi();
    const photoBtn = el("btnTakePhoto");
    if (photoBtn) photoBtn.hidden = true;
  }

  function valuesAsXyz(values) {
    if (!values) return null;
    if (Array.isArray(values) && values.length >= 3) {
      return { x: values[0], y: values[1], z: values[2] };
    }
    if (values.x != null && values.y != null && values.z != null) {
      return { x: values.x, y: values.y, z: values.z };
    }
    return null;
  }

  function quaternionOf(values) {
    if (!values) return null;
    if (Array.isArray(values) && values.length >= 4) return values.slice(0, 4);
    if (values.quaternion && values.quaternion.length >= 4) return values.quaternion.slice(0, 4);
    return null;
  }

  function ingestNativeEvent(rec) {
    const p = rec && rec.payload ? rec.payload : rec || {};
    const text = p.text || "";
    if (text === "ble_scan_failed") {
      const code = p.error_code != null ? p.error_code : "";
      bleStatus.textContent = "BLE: scan failed " + code + " — retrying";
      bleStatus.className = "status-line err";
      setStepWarn("Bluetooth scan failed — retrying. You can still Stop and save.");
      syncSaveButtons();
      return;
    }
    if (text === "ble_scan_start") {
      bleStatus.textContent = "BLE: native scan running";
      bleStatus.className = "status-line ok";
      setStepWarn("");
      return;
    }
    if (text === "ble_adapter_off") {
      bleStatus.textContent = "BLE: Bluetooth is off";
      bleStatus.className = "status-line err";
      setStepWarn("Bluetooth is off. You can still Stop and save.");
      syncSaveButtons();
      return;
    }
    if (text === "photo_saved") {
      const bits = ["Photo saved: " + (p.filename || "image")];
      if (p.target_rssi != null) bits.push("RSSI " + p.target_rssi);
      if (p.heading_deg != null && isFinite(p.heading_deg)) bits.push("heading " + Math.round(p.heading_deg) + "°");
      setAction(bits.join(" · "));
      if (phase === "recording") pushRecord("photo", p);
      return;
    }
    if (text === "photo_failed" || text === "photo_canceled") {
      setAction(p.message || "Photo canceled", true);
    }
    if (text === "gatt_connect_failed" || text === "gatt_connect_gave_up") {
      const msg = p.reason_text || p.reason || (p.status != null ? "status " + p.status : "connect failed");
      if (bleGattStatus) {
        bleGattStatus.textContent = "GATT RSSI: " + msg;
        bleGattStatus.className = "status-line err";
      }
      setStepWarn("GATT: " + msg);
      return;
    }
    if (text === "native_recording_started") {
      const sid = p.session_id;
      if (!sid) return;
      if (phase === "recording" && sessionId === sid) return;
      beginPageRecording(sid, { skipNativeNotify: true, skipPreview: true }).catch(function () {});
      return;
    }
    if (text === "native_recording_stopped") {
      if (phase === "recording") {
        phase = "stopped";
        setState("stopped — session saved on device");
        syncSaveButtons();
      }
      return;
    }
  }

  window.nativeBle = ingestNativeBle;
  window.nativeSensors = ingestNativeSensor;
  window.nativeEvent = ingestNativeEvent;
  window.BleDfNative = {
    setTarget: function (filter) {
      notifyNative("setTarget", filter);
    },
  };

  function clockHourToDirection(hour) {
    if (hour == null) return null;
    const h = ((Number(hour) - 1) % 12) + 1;
    if (h === 11 || h === 12 || h === 1) return "ahead";
    if (h === 2 || h === 3 || h === 4) return "right";
    if (h === 5 || h === 6 || h === 7) return "behind";
    return "left";
  }

  let lastPredictionRecord = null;
  let feedbackRightCount = 0;
  let feedbackWrongCount = 0;

  window.BleDfLog = {
    prediction: function (payload) {
      const rec = { timestamp: ts(), type: "prediction", payload: payload };
      lastPredictionRecord = rec;
      if (phase === "recording") records.push(rec);
      return rec;
    },
    label: function (payload) {
      pushRecord("label", payload);
    },
    event: function (payload) {
      pushRecord("event", payload);
    },
    feedback: function (payload) {
      pushRecord("feedback", payload);
    },
    sweep: function (payload) {
      if (phase !== "recording") return false;
      pushRecord("sweep", payload);
      return true;
    },
    sweepTruth: function (payload) {
      if (phase !== "recording") return false;
      if (payload && payload.direction == null && payload.clock_hour != null) {
        payload.direction = clockHourToDirection(payload.clock_hour);
      }
      pushRecord("label", payload);
      return true;
    },
    sweepPair: function (payload) {
      if (phase !== "recording") return false;
      pushRecord("sweep_pair", payload);
      return true;
    },
    nowTs: ts,
    _isRecording: function () { return phase === "recording"; },
  };

  let selectedHour = null;
  let calTimer = null;
  let calState = null;

  const CAL_HOURS = [12];
  const CAL_RECORD_SEC = 10;

  function hourButtons() {
    return document.querySelectorAll(".df-hour-btn");
  }

  function highlightHour(hour) {
    selectedHour = hour;
    hourButtons().forEach((btn) => {
      const on = hour != null && Number(btn.getAttribute("data-hour")) === Number(hour);
      btn.classList.toggle("is-selected", on);
      btn.setAttribute("aria-pressed", on ? "true" : "false");
    });
  }

  function setCalStatus(text, show) {
    const box = document.getElementById("dfCalStatus");
    if (box) {
      box.hidden = true;
      box.textContent = "";
    }
    if (show && text) setStepCue(text);
    else if (!show) setStepCue("");
  }

  function setCalAction(label, show) {
    const el = document.getElementById("dfCalAction");
    if (!el) return;
    if (show) {
      el.hidden = false;
      el.disabled = false;
      el.textContent = label;
    } else {
      el.hidden = true;
      el.disabled = false;
    }
  }

  function setCalDistance(text, show) {
    const el = document.getElementById("dfCalDistance");
    if (!el) return;
    if (show) {
      el.hidden = false;
      el.textContent = text;
    } else {
      el.hidden = true;
      el.textContent = "";
    }
  }

  function haversineM(lat1, lon1, lat2, lon2) {
    const R = 6371000;
    const toR = Math.PI / 180;
    const dLat = (lat2 - lat1) * toR;
    const dLon = (lon2 - lon1) * toR;
    const a =
      Math.sin(dLat / 2) * Math.sin(dLat / 2) +
      Math.cos(lat1 * toR) * Math.cos(lat2 * toR) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
    return 2 * R * Math.asin(Math.min(1, Math.sqrt(a)));
  }

  function rememberGeo(fix) {
    if (!fix || fix.lat == null || fix.lon == null || !isFinite(fix.lat) || !isFinite(fix.lon)) return;
    geoFixes.push({
      t: ts(),
      lat: fix.lat,
      lon: fix.lon,
      accuracy: fix.accuracy,
    });
    const cut = ts() - 15000;
    geoFixes = geoFixes.filter((g) => g.t >= cut).slice(-12);
  }

  function averageAnchor() {
    const fixes = geoFixes.slice();
    if (!fixes.length && lastGeo && lastGeo.lat != null) {
      fixes.push({ lat: lastGeo.lat, lon: lastGeo.lon, accuracy: lastGeo.accuracy });
    }
    if (!fixes.length) return null;
    let lat = 0,
      lon = 0,
      acc = 0,
      nacc = 0;
    fixes.forEach((g) => {
      lat += g.lat;
      lon += g.lon;
      if (g.accuracy != null && isFinite(g.accuracy)) {
        acc += g.accuracy;
        nacc += 1;
      }
    });
    return {
      lat: lat / fixes.length,
      lon: lon / fixes.length,
      accuracy: nacc ? acc / nacc : null,
      n_fixes: fixes.length,
    };
  }

  function currentAnchorDistance() {
    if (!calState || !calState.anchor || !lastGeo || lastGeo.lat == null) return null;
    const a = calState.anchor;
    if (a.lat == null || a.lon == null) return null;
    const m = haversineM(a.lat, a.lon, lastGeo.lat, lastGeo.lon);
    if (!isFinite(m)) return null;
    return Math.round(m * 10) / 10;
  }

  function refreshCalDistance() {
    if (!calState) {
      setCalDistance("", false);
      return;
    }
    setCalDistance("Stay touching the watch, at 12 o'clock.", true);
  }

  function logAnchorDistance(reason) {
    const m = currentAnchorDistance();
    pushRecord("event", {
      text: "anchor_distance",
      distance_m_approx: m,
      gps_accuracy_m:
        lastGeo && lastGeo.accuracy != null && isFinite(lastGeo.accuracy)
          ? Math.round(lastGeo.accuracy * 10) / 10
          : null,
      reason: reason || "update",
    });
  }

  function trySetAnchor(force) {
    if (!calState) return null;
    if (calState.anchor && !force) return calState.anchor;
    const a = averageAnchor();
    if (!a) return null;
    calState.anchor = a;
    pushRecord("event", {
      text: "watch_anchor",
      lat: a.lat,
      lon: a.lon,
      accuracy: a.accuracy,
      n_fixes: a.n_fixes,
    });
    return a;
  }

  function logLabel(hour, source, extra) {
    const payload = {
      clock_hour: hour,
      source: source,
      direction: clockHourToDirection(hour),
    };
    if (extra) {
      Object.keys(extra).forEach((k) => {
        payload[k] = extra[k];
      });
    }
    pushRecord("label", payload);
  }

  function calSource() {
    return "calibration_touch";
  }

  function hourPrompt(_stage, hour, phase) {
    if (phase === "wait_start") {
      return "Hold the phone touching the watch at 12. Then tap Start " + hour + ".";
    }
    if (phase === "wait_confirm") {
      return "Confirm the watch is at 12, still touching. Then tap Confirm " + hour + ".";
    }
    return "Hold still, touching the watch at 12.";
  }

  function showCalStep() {
    if (!calState) return;
    const hour = CAL_HOURS[calState.hourIndex];
    highlightHour(hour);
    if (calState.phase === "wait_start") {
      setCalStatus(hourPrompt(calState.stage, hour, "wait_start"), true);
      setCalAction("Start " + hour, true);
    } else if (calState.phase === "wait_confirm") {
      setCalStatus(hourPrompt(calState.stage, hour, "wait_confirm"), true);
      setCalAction("Confirm " + hour, true);
    } else if (calState.phase === "recording") {
      setCalStatus(
        hourPrompt(calState.stage, hour, "recording") + "  " + Math.ceil(calState.remaining) + " s",
        true
      );
      setCalAction("Recording " + Math.ceil(calState.remaining) + " s", true);
      const btn = document.getElementById("dfCalAction");
      if (btn) btn.disabled = true;
    }
    refreshCalDistance();
  }

  function beginHour(stage, hourIndex) {
    calState.stage = stage;
    calState.hourIndex = hourIndex;
    calState.phase = "wait_start";
    calState.remaining = CAL_RECORD_SEC;
    calState.lastLabelAt = -1;
    const hour = CAL_HOURS[hourIndex];
    pushRecord("event", {
      text: "calibration_step",
      stage: stage,
      clock_hour: hour,
      phase: "wait_start",
      step_index: hourIndex,
    });
    showCalStep();
  }

  // Once calibration is locked in, the gold sweep-result needle is no longer needed.
  function hideSweepResultNeedle() {
    if (window.BleDfSweep && typeof window.BleDfSweep.hideResultNeedle === "function") {
      window.BleDfSweep.hideResultNeedle();
    }
  }

  function stopCalibration(reason) {
    if (calTimer) {
      clearInterval(calTimer);
      calTimer = null;
    }
    const wasRunning = !!calState;
    calState = null;
    const btn = document.getElementById("dfCalibrate");
    if (btn) {
      btn.textContent = "Calibrate";
      btn.disabled = false;
    }
    setCalAction("", false);
    setCalDistance("", false);
    syncStartSpinForCal();
    if (wasRunning) {
      pushRecord("event", { text: "calibration_stop", reason: reason || "done" });
    }
    if (reason === "done") {
      hideSweepResultNeedle();
      setCalStatus("Calibration saved. Press Start spin when ready.", true);
    } else if (reason === "cancel") {
      setCalStatus("Calibration cancelled.", true);
    } else if (wasRunning) {
      setCalStatus("Calibration stopped.", true);
    }
  }

  function startCalibration() {
    if (calState) {
      if (window.BleDfSweep && typeof window.BleDfSweep.reset === "function") {
        const st = window.BleDfSweep.getState && window.BleDfSweep.getState();
        if (st && (st.mode === "running" || st.mode === "fill_in" || st.purpose === "cal")) {
          window.BleDfSweep.reset();
        }
      }
      stopCalibration("cancel");
      return;
    }
    if (window.BleDfSweep && typeof window.BleDfSweep.isSweeping === "function" && window.BleDfSweep.isSweeping()) {
      setCalStatus("Finish or Stop the sweep first.", true);
      setCalAction("", false);
      const el = document.getElementById("dfCalStatus");
      if (el) { el.hidden = false; el.textContent = "Finish or Stop the sweep first."; }
      return;
    }
    calState = {
      stage: "intro1",
      phase: "intro",
      hourIndex: 0,
      remaining: CAL_RECORD_SEC,
      lastLabelAt: -1,
      anchor: null,
    };
    pushRecord("event", { text: "calibration_start", mode: "close_12", stages: 1 });
    const btn = document.getElementById("dfCalibrate");
    if (btn) btn.textContent = "Cancel calibration";
    trySetAnchor(false);
    if (!calTimer) calTimer = setInterval(tickCalibration, 250);
    pushRecord("event", { text: "calibration_stage", stage: 1, name: "touching" });
    beginHour(1, 0);
    syncStartSpinForCal();
  }

  function onCalAction() {
    if (!calState) return;
    const hour = CAL_HOURS[calState.hourIndex] || 12;
    if (calState.phase === "wait_start") {
      if (calState.stage === 1 && !calState.anchor) trySetAnchor(false);
      calState.phase = "wait_confirm";
      pushRecord("event", {
        text: "calibration_step_start",
        stage: calState.stage,
        clock_hour: hour,
        step_index: calState.hourIndex,
      });
      showCalStep();
      return;
    }
    if (calState.phase === "wait_confirm") {
      calState.phase = "recording";
      calState.remaining = CAL_RECORD_SEC;
      calState.lastLabelAt = -1;
      pushRecord("event", {
        text: "calibration_step_confirm",
        stage: calState.stage,
        clock_hour: hour,
        step_index: calState.hourIndex,
      });
      // log the first label immediately
      const extra = { step_index: calState.hourIndex, step_seconds_left: CAL_RECORD_SEC, distance: "touching" };
      logLabel(hour, calSource(), extra);
      calState.lastLabelAt = CAL_RECORD_SEC;
      showCalStep();
      return;
    }
  }

  function beginCalSpin() {
    if (!calState) return;
    calState.phase = "spin";
    hideSweepResultNeedle();
    setCalAction("", false);
    setCalDistance("", false);
    setCalStatus("Calibration saved. Press Start spin when ready.", true);
    const btn = document.getElementById("dfCalibrate");
    if (btn) {
      btn.textContent = "Cancel calibration";
      btn.disabled = false;
    }
    pushRecord("event", { text: "calibration_spin_start" });
    /* Spin starts only when the user taps Start spin. */
  }

  function finishHour() {
    if (!calState) return;
    if (calTimer) {
      clearInterval(calTimer);
      calTimer = null;
    }
    stopCalibration("done");
  }

  function tickCalibration() {
    if (!calState) return;
    if (calState.phase === "spin") return;
    if (calState.stage === 1 && !calState.anchor) trySetAnchor(false);
    if (calState.phase !== "recording") {
      refreshCalDistance();
      return;
    }
    const hour = CAL_HOURS[calState.hourIndex] || 12;
    const secLeft = Math.ceil(calState.remaining);
    if (secLeft !== calState.lastLabelAt && secLeft >= 1) {
      calState.lastLabelAt = secLeft;
      const extra = { step_index: calState.hourIndex, step_seconds_left: secLeft, distance: "touching" };
      logLabel(hour, calSource(), extra);
    }
    showCalStep();
    calState.remaining -= 0.25;
    if (calState.remaining <= 0) {
      finishHour();
    }
  }

  function flashTap(el) {
    if (!el) return;
    el.classList.remove("is-just-tapped");
    void el.offsetWidth;
    el.classList.add("is-just-tapped");
    if (el._flashTimer) clearTimeout(el._flashTimer);
    el._flashTimer = setTimeout(function () {
      el.classList.remove("is-just-tapped");
      el._flashTimer = null;
    }, 1000);
  }

  function onHourTap(hour) {
    const hourBtn = document.querySelector('.df-hour-btn[data-hour="' + hour + '"]');
    flashTap(hourBtn);
    if (window.BleDfSweep && typeof window.BleDfSweep.onHourTap === "function") {
      if (window.BleDfSweep.onHourTap(hour)) {
        highlightHour(hour);
        return;
      }
    }
    if (calState) return;
    highlightHour(hour);
    logLabel(hour, "tap");
    logWatchAtFeedback(hour);
  }

  function logWatchAtFeedback(hour) {
    const snap = currentFeedbackSnapshot();
    if (snap.prediction_ts == null && !snap.predicted_direction) {
      setFeedbackHint("Watch-at " + hour + " logged. Wait for a live guess to also tag the prediction.", true);
      return;
    }
    if (phase !== "recording") {
      setFeedbackHint("Watch-at " + hour + " noted. Press Start to log it as a correction.", true);
      return;
    }
    const trueDir = clockHourToDirection(hour);
    const agree = !!(trueDir && snap.predicted_direction && trueDir === snap.predicted_direction);
    const verdict = agree ? "right" : "wrong";
    const payload = buildFeedbackPayload(verdict, hour, snap);
    payload.source = "watch_at";
    if (!payload.direction) {
      setFeedbackHint("Could not map that clock hour.", true);
      return;
    }
    window.BleDfLog.feedback(payload);
    if (verdict === "right") feedbackRightCount += 1;
    else feedbackWrongCount += 1;
    refreshFeedbackStats();
    setFeedbackHint((agree ? "Right" : "Wrong, " + hour) + " · logged as a correction.", true);
  }

  function onLabelClear() {
    if (calState) return;
    highlightHour(null);
    pushRecord("event", { text: "label_clear" });
  }

  function setFeedbackHint(text, show) {
    const hint = document.getElementById("dfFeedbackHint");
    if (!hint) return;
    if (show && text) {
      hint.hidden = false;
      hint.textContent = text;
    } else {
      hint.hidden = true;
      hint.textContent = "";
    }
  }

  function refreshFeedbackStats() {
    const elStats = document.getElementById("dfFeedbackStats");
    if (!elStats) return;
    const n = feedbackRightCount + feedbackWrongCount;
    const acc = n ? Math.round((100 * feedbackRightCount) / n) + "%" : "—";
    elStats.textContent = "Right " + feedbackRightCount + " · Wrong " + feedbackWrongCount + " · " + acc;
  }

  function resetFeedbackStats() {
    feedbackRightCount = 0;
    feedbackWrongCount = 0;
    refreshFeedbackStats();
    setFeedbackHint("", false);
    document.querySelectorAll(".df-feedback-hour, .df-feedback-right, .df-hour-btn").forEach((btn) => btn.classList.remove("is-just-tapped"));
  }

  function currentFeedbackSnapshot() {
    const shown = window.BleDfPredictor && typeof window.BleDfPredictor.lastShown === "function"
      ? window.BleDfPredictor.lastShown()
      : null;
    const rec = lastPredictionRecord;
    const payload = rec && rec.payload ? rec.payload : {};
    const predictedHour = shown && shown.predicted_hour
      ? shown.predicted_hour
      : (window.BleDfPredictor && shown && shown.display_angle_deg != null
        ? window.BleDfPredictor.predictedHourFromAngle(shown.display_angle_deg)
        : null);
    return {
      prediction_ts: (shown && shown.prediction_ts != null) ? shown.prediction_ts : (rec ? rec.timestamp : null),
      predicted_hour: predictedHour,
      predicted_direction: (shown && shown.direction) || payload.direction || null,
      direction_probs: (shown && shown.direction_probs) || payload.direction_probs || null,
      model_version: (shown && shown.model_version) || payload.model_version || null,
      signal_bars: (shown && shown.signal_bars != null) ? shown.signal_bars : (payload.signal_bars != null ? payload.signal_bars : null),
      rssi_dbm: (shown && shown.rssi_dbm != null) ? shown.rssi_dbm : (payload.rssi_dbm != null ? payload.rssi_dbm : null),
      compass_heading_deg: (shown && shown.compass_heading_deg != null) ? shown.compass_heading_deg : (payload.compass_heading_deg != null ? payload.compass_heading_deg : null),
    };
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

  function flashFeedbackHour(hour) {
    document.querySelectorAll(".df-feedback-hour").forEach((btn) => {
      if (Number(btn.getAttribute("data-hour")) === Number(hour)) flashTap(btn);
    });
  }

  function onFeedback(verdict, trueHour) {
    const snap = currentFeedbackSnapshot();
    if (snap.prediction_ts == null && !snap.predicted_direction) {
      setFeedbackHint("Wait for a live guess first.", true);
      return;
    }
    let hour = trueHour;
    if (verdict === "right") {
      hour = snap.predicted_hour;
      if (hour == null) {
        setFeedbackHint("Wait for a live guess first.", true);
        return;
      }
    }
    const payload = buildFeedbackPayload(verdict, hour, snap);
    if (!payload.direction) {
      setFeedbackHint("Could not map that clock hour.", true);
      return;
    }
    if (phase !== "recording") {
      setFeedbackHint("Press Start to log Right/Wrong taps.", true);
      return;
    }
    window.BleDfLog.feedback(payload);
    if (verdict === "right") {
      feedbackRightCount += 1;
    } else {
      feedbackWrongCount += 1;
    }
    refreshFeedbackStats();
    setFeedbackHint((verdict === "right" ? "Right" : "Wrong, " + hour) + " · logged.", true);
  }

  function bindFeedbackUi() {
    const rightBtn = document.getElementById("dfFeedbackRight");
    if (rightBtn) {
      rightBtn.addEventListener("click", () => {
        flashTap(rightBtn);
        onFeedback("right", null);
      });
    }
    document.querySelectorAll(".df-feedback-hour").forEach((btn) => {
      btn.addEventListener("click", () => {
        const hour = Number(btn.getAttribute("data-hour"));
        if (!hour) return;
        flashTap(btn);
        onFeedback("wrong", hour);
      });
    });
    refreshFeedbackStats();
  }

  function bindPredictorLabelUi() {
    hourButtons().forEach((btn) => {
      btn.addEventListener("click", () => {
        const hour = Number(btn.getAttribute("data-hour"));
        if (!hour) return;
        onHourTap(hour);
      });
    });
    const clearBtn = document.getElementById("dfLabelClear");
    if (clearBtn) clearBtn.addEventListener("click", onLabelClear);
    const calBtn = document.getElementById("dfCalibrate");
    if (calBtn) calBtn.addEventListener("click", startCalibration);
    const actionBtn = document.getElementById("dfCalAction");
    if (actionBtn) actionBtn.addEventListener("click", onCalAction);
    bindFeedbackUi();
    window.BleDfSweepCalActive = function () { return !!calState && calState.phase !== "spin"; };
    window.BleDfOnSweepEnded = function (info) {
      if (!calState || calState.phase !== "spin") return;
      if (info && info.purpose && info.purpose !== "cal") return;
      if (info && info.aborted) {
        setCalStatus("Calibration saved. Press Start spin when ready.", true);
        return;
      }
      if (info && info.done) {
        stopCalibration("done");
      }
    };
    if (window.BleDfSweep && typeof window.BleDfSweep.bind === "function") {
      window.BleDfSweep.bind();
    }
    showVerifyCal();
  }

  function showVerifyCal() {
    const params = new URLSearchParams(location.search);
    if (params.get("verifyCal") !== "1") return;
    const keep = document.getElementById("dfPredictor");
    const panel = keep ? keep.closest(".panel") : null;
    if (panel && panel.parentElement) {
      Array.prototype.slice.call(panel.parentElement.children).forEach((n) => {
        if (n !== panel) n.style.display = "none";
      });
    }
    if (keep && keep.parentElement) {
      Array.prototype.slice.call(keep.parentElement.children).forEach((n) => {
        if (n !== keep) n.style.display = "none";
      });
    }
    const fb = document.getElementById("dfFeedback");
    if (fb) fb.style.display = "none";
    const right = document.getElementById("dfFeedbackRight");
    if (right) right.style.display = "none";
    const sweep = document.getElementById("dfSweep");
    if (sweep) sweep.style.display = "none";
    startCalibration();
    if (keep) {
      keep.scrollIntoView({ block: "start" });
      window.scrollTo(0, 0);
    }
  }

  function newSessionId() {
    const d = new Date();
    const p = (n, w) => String(n).padStart(w, "0");
    return (
      "s-" +
      d.getUTCFullYear() +
      p(d.getUTCMonth() + 1, 2) +
      p(d.getUTCDate(), 2) +
      "-" +
      p(d.getUTCHours(), 2) +
      p(d.getUTCMinutes(), 2) +
      p(d.getUTCSeconds(), 2) +
      "-" +
      Math.random().toString(36).slice(2, 10)
    );
  }

  function trimPreview(arr, line) {
    arr.unshift(line);
    if (arr.length > 12) arr.length = 12;
    return arr.join("\n");
  }

  function isBleScanUnavailableErr(e) {
    if (!e) return false;
    const msg = (e.message || "").toLowerCase();
    return (
      e.name === "NotFoundError" ||
      e.name === "NotSupportedError" ||
      /adapter not available/.test(msg)
    );
  }

  function bleScanFailHint(e) {
    return isBleScanUnavailableErr(e) ? " — use Pick device instead" : "";
  }

  function manufacturerDataKeys(event) {
    if (!event.manufacturerData) return [];
    const keys = [];
    try {
      event.manufacturerData.forEach(function (_, key) {
        keys.push(key);
      });
    } catch (_) {}
    return keys;
  }

  function featureHints() {
    const missing = [];
    const native = inNativeApp();
    if (!native) {
      if (!navigator.bluetooth) {
        missing.push("Web Bluetooth");
      } else {
        if (!navigator.bluetooth.requestLEScan) {
          missing.push("Web Bluetooth LE scan (Experimental Web Platform features)");
        }
        if (!navigator.bluetooth.requestDevice) {
          missing.push("Web Bluetooth requestDevice");
        }
      }
      if (typeof Accelerometer === "undefined") {
        missing.push("Generic Sensor API");
      }
    }
    // Mic, camera, and browser geolocation are optional and must not
    // appear as a blocking "Missing APIs" error or disable session controls.
    return missing;
  }

  async function ensureWakeLock(on, quiet) {
    if (!on) {
      if (wakeLockSentinel) {
        try {
          await wakeLockSentinel.release();
        } catch (_) {}
        wakeLockSentinel = null;
      }
      return;
    }
    if (!("wakeLock" in navigator)) return;
    try {
      wakeLockSentinel = await navigator.wakeLock.request("screen");
    } catch (e) {
      if (!quiet) setAction("Wake Lock denied: " + e.message, true);
    }
  }

  function requestWakeLockIfEnabled(quiet) {
    const box = el("wakeLock");
    if (!box || !box.checked) return;
    return ensureWakeLock(true, quiet);
  }

  function formatBleErr(e) {
    if (!e) return "unknown error";
    const name = e.name || "Error";
    const msg = e.message || String(e);
    return name + (msg ? ": " + msg : "");
  }

  function attachBleAdListener() {
    if (bleAdListenerAttached) return;
    bleAdListenerAttached = true;
    navigator.bluetooth.addEventListener("advertisementreceived", onBleAd);
  }

  function signalSilenceMs() {
    const n = parseInt(el("signalSilenceSec") && el("signalSilenceSec").value, 10);
    if (!Number.isFinite(n)) return 8000;
    return Math.min(30, Math.max(1, n)) * 1000;
  }

  function isValidBleRssi(rssi) {
    if (rssi == null) return false;
    if (typeof rssi !== "number" || !Number.isFinite(rssi)) return false;
    if (rssi === 127) return false;
    return true;
  }

  function refreshBleRssiSkippedUI() {
    if (!bleRssiSkipped) return;
    bleRssiSkipped.textContent =
      "Skipped invalid RSSI (e.g. 127): " + bleRssiSkippedCount;
  }

  function unlockAlertAudio() {
    requestWakeLockIfEnabled(true);
    const AC = window.AudioContext || window.webkitAudioContext;
    if (!AC) return;
    if (!alertAudioCtx) alertAudioCtx = new AC();
    if (alertAudioCtx.state === "suspended") void alertAudioCtx.resume();
    if (audioCtx && audioCtx.state === "suspended") void audioCtx.resume();
  }

  window.BleDfPlayCueBeep = function () {
    playAlertBeep(false);
  };

  function playAlertBeep(lost) {
    if (el("muteSignalAlerts") && el("muteSignalAlerts").checked) return;
    try {
      unlockAlertAudio();
      const ctx = alertAudioCtx;
      if (!ctx) return;
      const osc = ctx.createOscillator();
      const g = ctx.createGain();
      osc.connect(g);
      g.connect(ctx.destination);
      osc.type = "sine";
      osc.frequency.value = lost ? 440 : 880;
      const t = ctx.currentTime;
      g.gain.setValueAtTime(0.12, t);
      g.gain.exponentialRampToValueAtTime(0.001, t + (lost ? 0.2 : 0.12));
      osc.start(t);
      osc.stop(t + (lost ? 0.2 : 0.12));
    } catch (_) {}
  }

  function speakAlert(phrase) {
    if (el("muteSignalAlerts") && el("muteSignalAlerts").checked) return;
    if (!window.speechSynthesis) return;
    try {
      const u = new SpeechSynthesisUtterance(phrase);
      u.rate = 1.1;
      window.speechSynthesis.speak(u);
    } catch (_) {}
  }

  function logSignalEvent(text, entry) {
    if (phase !== "recording") return;
    pushRecord("event", {
      text: text,
      id: entry.id,
      rssi: entry.lastRssi != null ? entry.lastRssi : null,
    });
  }

  function fireSignalAlert(kind, entry) {
    const lost = kind === "signal_lost";
    logSignalEvent(kind, entry);
    playAlertBeep(lost);
    speakAlert(lost ? "signal lost" : "signal back");
  }

  function markSignalLost(entry) {
    if (entry.signalLost) return;
    entry.signalLost = true;
    fireSignalAlert("signal_lost", entry);
    setStepWarn("Watch signal lost — still listening. You can Stop and save.");
    syncSaveButtons();
    if (entry.native || inNativeApp()) requestNativeScanRecover();
    else attemptRewatch(entry, "signal_lost");
  }

  function markSignalBack(entry) {
    if (!entry.signalLost) return;
    entry.signalLost = false;
    fireSignalAlert("signal_back", entry);
    setStepWarn("");
  }

  function touchWatchedAd(deviceId, rssi) {
    const entry = watchedBleDevices.find((w) => w.id === deviceId && w.watching);
    if (!entry) return;
    entry.lastAdMs = performance.now();
    if (isValidBleRssi(rssi)) entry.lastRssi = rssi;
    if (entry.signalLost) markSignalBack(entry);
  }

  function onWatchedGattDisconnect(device) {
    const entry = watchedBleDevices.find((w) => w.device === device && w.watching);
    if (!entry) return;
    markSignalLost(entry);
  }

  function checkSignalSilence() {
    if (!hasActiveBleWatch()) return;
    const threshold = signalSilenceMs();
    const now = performance.now();
    for (let i = 0; i < watchedBleDevices.length; i++) {
      const w = watchedBleDevices[i];
      if (!w.watching) continue;
      const adRef = w.lastAdMs != null ? w.lastAdMs : w.watchStartMs;
      if (adRef == null) continue;
      const quietFor = now - adRef;
      if (!w.signalLost && quietFor >= threshold) {
        markSignalLost(w);
      } else {
        let quietRef = adRef;
        if (w.lastRewatchMs != null && w.lastRewatchMs > quietRef) quietRef = w.lastRewatchMs;
        if (now - quietRef >= QUIET_REWATCH_MS) {
          if (w.native || inNativeApp()) requestNativeScanRecover();
          else attemptRewatch(w, "quiet");
        }
      }
    }
  }

  function ensureSignalCheckTicker() {
    if (signalCheckTick != null) return;
    signalCheckTick = setInterval(checkSignalSilence, 400);
  }

  function logRewatchEvent(text, entry, errStr, reason) {
    if (phase !== "recording") return;
    const payload = { text: text, id: entry.id };
    if (errStr) payload.error = errStr;
    if (reason) payload.reason = reason;
    pushRecord("event", payload);
  }

  function onRewatchOk(entry, reason) {
    entry.needsUserRewatch = false;
    entry.rewatchErr = null;
    if (entry.err && entry.watching) entry.err = null;
    logRewatchEvent("rewatch_ok", entry, null, reason);
    refreshRewatchUI();
    refreshWatchedList();
  }

  function onRewatchFail(entry, e, reason) {
    const detail = formatBleErr(e);
    entry.rewatchErr = detail;
    entry.needsUserRewatch = true;
    entry.err = detail;
    logRewatchEvent("rewatch_fail", entry, detail, reason);
    refreshRewatchUI();
    refreshWatchedList();
  }

  function abortEntryWatch(entry) {
    if (!entry.watchAbortController) return;
    try {
      entry.watchAbortController.abort();
    } catch (_) {}
    entry.watchAbortController = null;
  }

  function canStartRewatch(entry, now) {
    if (!entry || !entry.watching || !entry.device) return false;
    if (entry.native || inNativeApp()) return false;
    if (entry.rewatchInFlight) return false;
    if (entry.lastRewatchMs != null && now - entry.lastRewatchMs < MIN_REWATCH_GAP_MS) return false;
    return true;
  }

  function finishRewatchAttempt(entry, gen) {
    if (entry.watchGen !== gen) return;
    entry.rewatchInFlight = false;
    entry.lastRewatchMs = performance.now();
  }

  function attemptRewatch(entry, reason) {
    const now = performance.now();
    if (!canStartRewatch(entry, now)) return;
    entry.rewatchInFlight = true;
    abortEntryWatch(entry);
    const controller = new AbortController();
    entry.watchAbortController = controller;
    const gen = (entry.watchGen = (entry.watchGen || 0) + 1);
    let promise;
    try {
      promise = entry.device.watchAdvertisements({ signal: controller.signal });
    } catch (e) {
      finishRewatchAttempt(entry, gen);
      onRewatchFail(entry, e, reason);
      return;
    }
    promise.then(
      function () {
        finishRewatchAttempt(entry, gen);
        if (entry.watchGen !== gen) return;
        onRewatchOk(entry, reason);
      },
      function (e) {
        finishRewatchAttempt(entry, gen);
        if (entry.watchGen !== gen) return;
        if (e && e.name === "AbortError") return;
        onRewatchFail(entry, e, reason);
      }
    );
  }

  /** First statement must be watchAdvertisements — call only from a user-gesture handler. */
  function rewatchFromGesture(entry) {
    if (!entry || !entry.device) return;
    abortEntryWatch(entry);
    const controller = new AbortController();
    entry.watchAbortController = controller;
    entry.rewatchInFlight = true;
    const gen = (entry.watchGen = (entry.watchGen || 0) + 1);
    let promise;
    try {
      promise = entry.device.watchAdvertisements({ signal: controller.signal });
    } catch (e) {
      finishRewatchAttempt(entry, gen);
      onRewatchFail(entry, e, "user");
      return;
    }
    promise.then(
      function () {
        finishRewatchAttempt(entry, gen);
        if (entry.watchGen !== gen) return;
        onRewatchOk(entry, "user");
      },
      function (e) {
        finishRewatchAttempt(entry, gen);
        if (entry.watchGen !== gen) return;
        if (e && e.name === "AbortError") return;
        onRewatchFail(entry, e, "user");
      }
    );
  }

  function refreshRewatchUI() {
    const btn = el("btnBleRewatch");
    const statusEl = el("bleRewatchStatus");
    const need = watchedBleDevices.filter((w) => w.watching && w.needsUserRewatch);
    if (btn) {
      btn.hidden = need.length === 0;
      btn.textContent = need.length > 1 ? "Re-watch (" + need.length + ")" : "Re-watch";
    }
    if (!statusEl) return;
    if (!need.length) {
      statusEl.textContent = "";
      statusEl.className = "status-line";
      return;
    }
    const msgs = need.map((w) => (w.name || w.id) + " — " + (w.rewatchErr || "needs user gesture"));
    statusEl.textContent = "Re-watch required: " + msgs.join("; ");
    statusEl.className = "status-line err";
  }

  function tickRewatchAll() {
    for (let i = 0; i < watchedBleDevices.length; i++) {
      const w = watchedBleDevices[i];
      if (w.watching) attemptRewatch(w, "periodic");
    }
  }

  function ensureRewatchTicker() {
    if (rewatchTick != null) return;
    rewatchTick = setInterval(tickRewatchAll, REWATCH_INTERVAL_MS);
  }

  /** First statement must be requestLEScan — call only from a user-gesture handler. */
  function requestBleScanFromGesture(onDone) {
    let promise;
    try {
      promise = navigator.bluetooth.requestLEScan({
        acceptAllAdvertisements: true,
        keepRepeatedDevices: true,
      });
    } catch (e) {
      bleStatus.textContent = "BLE: " + formatBleErr(e);
      bleStatus.className = "status-line err";
      if (onDone) onDone(false);
      return;
    }
    promise
      .then((scan) => {
        bleScan = scan;
        bleStatus.textContent = "BLE: scanning";
        bleStatus.className = "status-line ok";
        attachBleAdListener();
        if (onDone) onDone(true);
      })
      .catch((e) => {
        const denied =
          e && (e.name === "NotAllowedError" || /user gesture|permission/i.test(e.message || ""));
        const hint = bleScanFailHint(e);
        bleStatus.textContent = denied
          ? "BLE: permission denied — " + formatBleErr(e) + hint
          : "BLE: " + formatBleErr(e) + hint;
        bleStatus.className = "status-line err";
        if (onDone) onDone(false);
      });
  }

  function refreshWatchedList() {
    const listEl = el("bleWatchedList");
    if (!listEl) return;
    if (!watchedBleDevices.length) {
      listEl.textContent = "Watched: (none)";
      listEl.className = "status-line";
      return;
    }
    const parts = watchedBleDevices.map((w) => {
      const label = w.name || w.id;
      return w.err ? label + " — " + w.err : label;
    });
    listEl.textContent = "Watched: " + parts.join("; ");
    listEl.className = watchedBleDevices.some((w) => w.err) ? "status-line err" : "status-line ok";
  }

  function hasActiveBleWatch() {
    return watchedBleDevices.some((w) => w.watching);
  }

  /** First statement must be requestDevice — call only from a user-gesture handler. */
  function requestBleDeviceFromGesture() {
    let promise;
    try {
      promise = navigator.bluetooth.requestDevice({
        acceptAllDevices: true,
        optionalServices: [],
      });
    } catch (e) {
      bleStatus.textContent = "BLE: " + formatBleErr(e);
      bleStatus.className = "status-line err";
      return;
    }
    promise
      .then((device) => {
        if (watchedBleDevices.some((w) => w.id === device.id && w.watching)) {
          bleStatus.textContent =
            "BLE: already watching " + (device.name != null ? device.name : device.id);
          bleStatus.className = "status-line ok";
          return null;
        }
        let entry = watchedBleDevices.find((w) => w.id === device.id);
        if (!entry) {
          entry = {
            id: device.id,
            name: device.name,
            device: device,
            watching: false,
            err: null,
            listenerAttached: false,
            gattDiscListenerAttached: false,
            lastAdMs: null,
            lastRssi: null,
            watchStartMs: null,
            signalLost: false,
            needsUserRewatch: false,
            rewatchErr: null,
            watchAbortController: null,
            watchGen: 0,
            rewatchInFlight: false,
            lastRewatchMs: null,
          };
          watchedBleDevices.push(entry);
        } else {
          entry.device = device;
          entry.name = device.name;
          entry.err = null;
        }
        if (!entry.listenerAttached) {
          device.addEventListener("advertisementreceived", onBleAd);
          entry.listenerAttached = true;
        }
        if (!entry.gattDiscListenerAttached) {
          device.addEventListener("gattserverdisconnected", () => onWatchedGattDisconnect(device));
          entry.gattDiscListenerAttached = true;
        }
        abortEntryWatch(entry);
        const controller = new AbortController();
        entry.watchAbortController = controller;
        const gen = (entry.watchGen = (entry.watchGen || 0) + 1);
        return device.watchAdvertisements({ signal: controller.signal }).then(
          function () {
            if (entry.watchGen !== gen) throw new Error("watch superseded");
            return entry;
          },
          function (e) {
            if (e && e.name === "AbortError") throw e;
            entry.err = formatBleErr(e);
            entry.watching = false;
            markSignalLost(entry);
            throw e;
          }
        );
      })
      .then((entry) => {
        if (!entry) return;
        const wasLost = entry.signalLost;
        entry.watching = true;
        entry.err = null;
        entry.watchStartMs = performance.now();
        if (window.BleDfPredictor) window.BleDfPredictor.setTargetId(entry.id);
        notifyNativeTarget();
        refreshWatchedList();
        const n = watchedBleDevices.filter((w) => w.watching).length;
        bleStatus.textContent = "BLE: watching " + n + " device(s)";
        bleStatus.className = "status-line ok";
        ensureStrongestTicker();
        ensureSignalCheckTicker();
        ensureRewatchTicker();
        if (wasLost) markSignalBack(entry);
      })
      .catch((e) => {
        const detail = formatBleErr(e);
        const cancelled =
          e &&
          (e.name === "NotFoundError" || e.name === "AbortError") &&
          /cancel/i.test(e.message || "");
        if (cancelled) {
          bleStatus.textContent = "BLE: " + detail;
          bleStatus.className = "status-line";
          return;
        }
        const denied =
          e && (e.name === "NotAllowedError" || /user gesture|permission/i.test(e.message || ""));
        const pending = watchedBleDevices.find((w) => !w.watching);
        if (pending) pending.err = detail;
        refreshWatchedList();
        bleStatus.textContent = denied ? "BLE: permission denied — " + detail : "BLE: " + detail;
        bleStatus.className = "status-line err";
      });
  }

  function pruneBleRecent(now) {
    const cutoff = now - BLE_STRONGEST_WINDOW_MS;
    if (bleRecentAds.length) {
      let i = 0;
      while (i < bleRecentAds.length && bleRecentAds[i].t < cutoff) i++;
      if (i > 0) bleRecentAds = bleRecentAds.slice(i);
    }
  }

  function refreshBleStrongest() {
    const now = performance.now();
    pruneBleRecent(now);
    if (!bleRecentAds.length) {
      bleStrongest.textContent = "Strongest: (no ads in last 4 s)";
      return;
    }
    const byAddr = new Map();
    for (let i = 0; i < bleRecentAds.length; i++) {
      const a = bleRecentAds[i];
      const prev = byAddr.get(a.address);
      if (!prev || a.rssi > prev.rssi) byAddr.set(a.address, a);
    }
    let best = null;
    byAddr.forEach((a) => {
      if (!best || a.rssi > best.rssi) best = a;
    });
    if (!best) {
      bleStrongest.textContent = "Strongest: (no ads in last 4 s)";
      return;
    }
    const label = best.name || "(no name)";
    const rssi =
      typeof best.rssi === "number" && Number.isFinite(best.rssi)
        ? String(best.rssi).padStart(4, " ")
        : "   ?";
    bleStrongest.textContent =
      "Strongest: " + label + " · " + best.address + " · " + rssi + " dBm";
  }

  function ensureStrongestTicker() {
    if (strongestTick != null) return;
    strongestTick = setInterval(refreshBleStrongest, 500);
  }

  function onBleAd(event) {
    const addr = event.device && event.device.id ? event.device.id : "unknown";
    const name = event.device && event.device.name != null ? event.device.name : null;
    const rssi = event.rssi;
    if (!isValidBleRssi(rssi)) {
      bleRssiSkippedCount++;
      refreshBleRssiSkippedUI();
      return;
    }
    const uuids = event.uuids || [];
    const payload = {
      address: addr,
      id: addr,
      name: name,
      rssi: rssi,
      txPower: event.txPower != null ? event.txPower : null,
      uuids: uuids,
      manufacturerData: manufacturerDataKeys(event),
    };
    if (phase === "recording") pushRecord("scan", payload);
    touchWatchedAd(addr, rssi);
    if (window.BleDfPredictor) window.BleDfPredictor.noteRssi(addr, name, rssi);
    if (window.BleDfSweep && typeof window.BleDfSweep.onRssi === "function") {
      window.BleDfSweep.onRssi(addr, name, rssi);
    }
    const rssiTxt = String(rssi).padStart(4, " ");
    const line = (name || "(no name)") + " · " + addr + " · " + rssiTxt + " dBm";
    blePreview.textContent = trimPreview(blePreviewLines, line);
    bleRecentAds.push({ address: addr, name: name, rssi: rssi, t: performance.now() });
    ensureStrongestTicker();
    refreshBleStrongest();
  }

  function sensorErrText(err) {
    const e = err && err.error ? err.error : err;
    if (!e) return "unknown error";
    const name = e.name || "Error";
    const msg = e.message || String(e);
    return name + (msg ? ": " + msg : "");
  }

  function refreshSensorPreview() {
    const lines = Object.keys(lastSensor).map((k) => k + ": " + JSON.stringify(lastSensor[k]));
    if (magnetometerFailReason) lines.push("magnetometer failed: " + magnetometerFailReason);
    sensorPreview.textContent = lines.join("\n");
  }

  function startSensor(name, Ctor, fields) {
    if (typeof Ctor === "undefined") return null;
    try {
      const s = new Ctor({ frequency: 30 });
      s.addEventListener("reading", () => {
        const values = {};
        fields.forEach((f) => {
          values[f] = s[f];
        });
        lastSensor[name] = values;
        if (phase === "recording") pushRecord("sensor", { type: name, values: values });
        if (window.BleDfPredictor && values && values.x != null) {
          if (name === "accelerometer") window.BleDfPredictor.noteAccel(values.x, values.y, values.z);
          if (name === "gyroscope") window.BleDfPredictor.noteGyro(values.x, values.y, values.z);
        }
        refreshSensorPreview();
      });
      s.addEventListener("error", (e) => {
        const detail = sensorErrText(e);
        if (!lastSensor[name + "_error"]) lastSensor[name + "_error"] = detail;
        refreshSensorPreview();
      });
      s.start();
      return s;
    } catch (e) {
      lastSensor[name + "_error"] = sensorErrText(e);
      refreshSensorPreview();
      return null;
    }
  }

  async function queryMagnetometerPermissions() {
    if (!navigator.permissions || !navigator.permissions.query) return;
    for (const name of ["magnetometer", "magnetometer-uncalibrated"]) {
      try {
        await navigator.permissions.query({ name: name });
      } catch (_) {}
    }
  }

  function startMagnetometer() {
    magnetometerFailReason = null;
    const factories = [];
    const Mag = globalThis.Magnetometer;
    const UMag = globalThis.UncalibratedMagnetometer;
    if (typeof Mag !== "undefined") {
      factories.push(() => new Mag({ frequency: 10 }));
      factories.push(() => new Mag());
    }
    if (typeof UMag !== "undefined") {
      factories.push(() => new UMag({ frequency: 10 }));
      factories.push(() => new UMag());
    }
    if (!factories.length) {
      magnetometerFailReason = "NotSupportedError: Magnetometer API missing (Generic Sensor extra classes)";
      refreshSensorPreview();
      return null;
    }
    let lastErr = null;
    for (let i = 0; i < factories.length; i++) {
      try {
        const s = factories[i]();
        const typeLabel =
          typeof UMag !== "undefined" && s instanceof UMag
            ? "magnetometer_uncalibrated"
            : "magnetometer";
        s.addEventListener("reading", () => {
          const values = { x: s.x, y: s.y, z: s.z };
          lastSensor.magnetometer = values;
          delete lastSensor.magnetometer_error;
          magnetometerFailReason = null;
          if (phase === "recording") pushRecord("sensor", { type: typeLabel, values: values });
          refreshSensorPreview();
        });
        s.addEventListener("error", (e) => {
          lastErr = e.error || e;
          magnetometerFailReason = sensorErrText(lastErr);
          lastSensor.magnetometer_error = magnetometerFailReason;
          refreshSensorPreview();
        });
        s.start();
        return s;
      } catch (e) {
        lastErr = e;
      }
    }
    magnetometerFailReason = sensorErrText(lastErr);
    lastSensor.magnetometer_error = magnetometerFailReason;
    refreshSensorPreview();
    return null;
  }

  function startSensors() {
    void queryMagnetometerPermissions();
    const list = [
      ["accelerometer", globalThis.Accelerometer, ["x", "y", "z"]],
      ["gyroscope", globalThis.Gyroscope, ["x", "y", "z"]],
    ];
    const abs =
      typeof AbsoluteOrientationSensor !== "undefined"
        ? new AbsoluteOrientationSensor({ frequency: 30 })
        : null;
    if (abs) {
      abs.addEventListener("reading", () => {
        const values = {
          quaternion: [abs.quaternion[0], abs.quaternion[1], abs.quaternion[2], abs.quaternion[3]],
        };
        lastSensor.absolute_orientation = values;
        if (phase === "recording") pushRecord("sensor", { type: "absolute_orientation", values: values });
        if (!inNativeApp()) feedHeadingFromQuaternion(values.quaternion);
        refreshSensorPreview();
      });
      abs.addEventListener("error", (e) => {
        lastSensor.absolute_orientation_error = sensorErrText(e);
        refreshSensorPreview();
      });
      try {
        abs.start();
        sensors.push(abs);
      } catch (_) {}
    }
    list.forEach(([name, Ctor, fields]) => {
      const s = startSensor(name, Ctor, fields);
      if (s) sensors.push(s);
    });
    const mag = startMagnetometer();
    if (mag) sensors.push(mag);
    const ok = sensors.length;
    const magNote = magnetometerFailReason ? " · magnetometer: " + magnetometerFailReason : "";
    if (inNativeApp()) {
      magnetometerFailReason = null;
      if (ok === 0) {
        sensorStatus.textContent = "Sensors: using the native app";
      } else {
        sensorStatus.textContent = "Sensors: " + ok + " in page, plus the native app";
      }
      sensorStatus.className = "status-line ok";
    } else if (ok === 0) {
      sensorStatus.textContent =
        "Sensors: none — enable Generic Sensor + magnetometer extra classes" + magNote;
      sensorStatus.className = "status-line err";
    } else {
      sensorStatus.textContent = "Sensors: " + ok + " active" + magNote;
      sensorStatus.className = magnetometerFailReason ? "status-line" : "status-line ok";
    }
  }

  function onGeo(pos) {
    lastGeo = {
      lat: pos.coords.latitude,
      lon: pos.coords.longitude,
      heading: pos.coords.heading,
      speed: pos.coords.speed,
      accuracy: pos.coords.accuracy,
      gpsTimeMs: pos.timestamp,
    };
    rememberGeo(lastGeo);
    if (calState) {
      if (calState.stage === 1 && !calState.anchor) trySetAnchor(false);
      refreshCalDistance();
    }
    if (window.BleDfPredictor && lastGeo.heading != null && isFinite(lastGeo.heading)) {
      window.BleDfPredictor.noteHeading(lastGeo.heading);
    }
    if (phase === "recording") {
      if (gpsStartMs == null) gpsStartMs = pos.timestamp;
      pushRecord("geo", {
        lat: lastGeo.lat,
        lon: lastGeo.lon,
        heading: lastGeo.heading,
        speed: lastGeo.speed,
        accuracy: lastGeo.accuracy,
        gpsTimeMs: pos.timestamp,
        phoneClockMs: Date.now(),
      });
    }
    const lat = lastGeo.lat.toFixed(6).padStart(11, " ");
    const lon = lastGeo.lon.toFixed(6).padStart(12, " ");
    const acc =
      lastGeo.accuracy != null
        ? String(Math.round(lastGeo.accuracy)).padStart(4, " ")
        : "   ?";
    geoPreview.textContent = lat + ", " + lon + "  ±" + acc + " m";
  }

  function startGeo() {
    if (inNativeApp()) {
      geoStatus.textContent = "Location and motion logged by the app";
      geoStatus.className = "status-line";
      return;
    }
    if (!navigator.geolocation) {
      geoStatus.textContent = "Geo: unavailable (session can still start)";
      geoStatus.className = "status-line";
      return;
    }
    geoWatchId = navigator.geolocation.watchPosition(
      onGeo,
      (e) => {
        geoStatus.textContent = "Geo: " + e.message + " (session can still start)";
        geoStatus.className = "status-line";
      },
      { enableHighAccuracy: true, maximumAge: 0, timeout: 20000 }
    );
    geoStatus.textContent = "Geo: watching";
    geoStatus.className = "status-line ok";
  }

  function floatTo16BitPCM(float32) {
    const out = new Int16Array(float32.length);
    for (let i = 0; i < float32.length; i++) {
      let s = Math.max(-1, Math.min(1, float32[i]));
      out[i] = s < 0 ? s * 0x8000 : s * 0x7fff;
    }
    return out;
  }

  function encodeWav(samples, sampleRate) {
    const numChannels = 1;
    const bytesPerSample = 2;
    const blockAlign = numChannels * bytesPerSample;
    const dataSize = samples.length * bytesPerSample;
    const buffer = new ArrayBuffer(44 + dataSize);
    const view = new DataView(buffer);
    function wstr(off, s) {
      for (let i = 0; i < s.length; i++) view.setUint8(off + i, s.charCodeAt(i));
    }
    wstr(0, "RIFF");
    view.setUint32(4, 36 + dataSize, true);
    wstr(8, "WAVE");
    wstr(12, "fmt ");
    view.setUint32(16, 16, true);
    view.setUint16(20, 1, true);
    view.setUint16(22, numChannels, true);
    view.setUint32(24, sampleRate, true);
    view.setUint32(28, sampleRate * blockAlign, true);
    view.setUint16(32, blockAlign, true);
    view.setUint16(34, 16, true);
    wstr(36, "data");
    view.setUint32(40, dataSize, true);
    let offset = 44;
    for (let i = 0; i < samples.length; i++, offset += 2) {
      view.setInt16(offset, samples[i], true);
    }
    return new Blob([buffer], { type: "audio/wav" });
  }

  function concatPcm() {
    let len = 0;
    pcmChunks.forEach((c) => (len += c.length));
    const all = new Int16Array(len);
    let off = 0;
    pcmChunks.forEach((c) => {
      all.set(c, off);
      off += c.length;
    });
    return all;
  }

  let nativeMicTick = null;
  function stopNativeMicMeter() {
    if (nativeMicTick) {
      clearTimeout(nativeMicTick);
      nativeMicTick = null;
    }
  }
  function startNativeMicMeter() {
    stopNativeMicMeter();
    if (micStatus) {
      micStatus.textContent = "Mic: native 16 kHz mono PCM16";
      micStatus.className = "status-line ok";
    }
    function tick() {
      nativeMicTick = null;
      try {
        if (!window.AndroidBleDf || typeof window.AndroidBleDf.getMicLevel !== "function") return;
        const rms = parseFloat(window.AndroidBleDf.getMicLevel());
        if (isFinite(rms) && micMeter) {
          const pct = Math.min(100, rms * 400);
          micMeter.style.width = pct + "%";
          if (micLevelReadout) {
            micLevelReadout.textContent = "RMS " + (rms * 100).toFixed(1).padStart(5, " ") + "%";
          }
        }
      } catch (_) {}
      nativeMicTick = setTimeout(tick, 120);
    }
    tick();
  }

  async function startMic() {
    if (inNativeApp()) {
      startNativeMicMeter();
      return;
    }
    if (!navigator.mediaDevices || typeof navigator.mediaDevices.getUserMedia !== "function") {
      micStatus.textContent = "Mic: not available (session can still start)";
      micStatus.className = "status-line";
      return;
    }
    try {
      micStream = await navigator.mediaDevices.getUserMedia({
        audio: { channelCount: 1, sampleRate: MIC_RATE, echoCancellation: false },
        video: false,
      });
    } catch (e) {
      micStatus.textContent = "Mic: " + e.message + " (session can still start)";
      micStatus.className = "status-line";
      return;
    }
    audioCtx = new AudioContext({ sampleRate: MIC_RATE });
    micSource = audioCtx.createMediaStreamSource(micStream);
    analyser = audioCtx.createAnalyser();
    analyser.fftSize = 256;
    micSource.connect(analyser);
    const proc = audioCtx.createScriptProcessor(4096, 1, 1);
    proc.onaudioprocess = (ev) => {
      const data = ev.inputBuffer.getChannelData(0);
      if (phase === "recording") {
        pcmChunks.push(floatTo16BitPCM(data));
      }
      let sum = 0;
      for (let i = 0; i < data.length; i++) sum += data[i] * data[i];
      const rms = Math.sqrt(sum / data.length);
      const pct = Math.min(100, rms * 400);
      micMeter.style.width = pct + "%";
      if (micLevelReadout) {
        micLevelReadout.textContent = "RMS " + (rms * 100).toFixed(1).padStart(5, " ") + "%";
      }
    };
    micSource.connect(proc);
    const silentOut = audioCtx.createGain();
    silentOut.gain.value = 0;
    proc.connect(silentOut);
    silentOut.connect(audioCtx.destination);
    recorderNode = proc;
    micStatus.textContent = "Mic: 48 kHz mono (preview level)";
    micStatus.className = "status-line ok";
    function loop() {
      meterRaf = requestAnimationFrame(loop);
    }
    loop();
  }

  async function maybeCamera() {
    if (!el("cameraToggle").checked) return;
    if (inNativeApp()) return;
    if (!navigator.mediaDevices || typeof navigator.mediaDevices.getUserMedia !== "function") return;
    try {
      cameraStream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: "environment" }, audio: false });
    } catch (e) {
      setAction("Camera optional: " + e.message);
    }
  }

  async function startPreview() {
    if (previewStarted) return;
    previewStarted = true;
    const miss = featureHints();
    if (miss.length && !inNativeApp()) setAction("Missing APIs: " + miss.join("; "), true);
    else if (inNativeApp()) setAction("");
    if (inNativeApp()) {
      bleStatus.textContent = "BLE: native scan running — pick your target device from the list";
      bleStatus.className = "status-line ok";
      renderNativeDevicePicker();
    } else if (!navigator.bluetooth || !navigator.bluetooth.requestLEScan) {
      bleStatus.textContent = "BLE: unavailable — enable Experimental Web Platform features";
      bleStatus.className = "status-line err";
    } else if (!bleScan && !hasActiveBleWatch()) {
      bleStatus.textContent =
        "BLE: tap Start BLE scan or Pick device (user gesture required)";
      bleStatus.className = "status-line";
    }
    refreshWatchedList();
    if (bleStrongest) {
      bleStrongest.textContent = "Strongest: (waiting for ads)";
    }
    startSensors();
    startGeo();
    await startMic();
    setState("preview — ready to Start");
    if (phase !== "recording") {
      if (el("btnStart")) el("btnStart").disabled = false;
    }
  }

  async function beginPageRecording(sid, opts) {
    opts = opts || {};
    if (phase === "recording") {
      if (sid && sessionId !== sid) sessionId = sid;
      return;
    }
    if (!opts.skipPreview) await startPreview();
    nativeStopSent = false;
    sessionId = sid;
    perfOrigin = performance.now();
    phoneClockStartMs = Date.now();
    gpsStartMs = lastGeo ? lastGeo.gpsTimeMs : null;
    records = [];
    pcmChunks = [];
    phase = "recording";
    sessionLabel.textContent = "Session: " + sessionId;
    if (window.BleDfSweep && typeof window.BleDfSweep.clearSessionCalibrations === "function") {
      window.BleDfSweep.clearSessionCalibrations();
    }
    setState("recording");
    setAction("");
    if (el("btnStart")) el("btnStart").disabled = true;
    if (el("btnStop")) el("btnStop").disabled = false;
    if (el("btnUpload")) el("btnUpload").disabled = false;
    if (el("btnClear")) el("btnClear").disabled = true;
    await ensureWakeLock(el("wakeLock").checked);
    await maybeCamera();
    if (inNativeApp() && !opts.skipNativeNotify) notifyNative("startRecording", sessionId);
    else if (!inNativeApp()) notifyNative("sessionStarted", sessionId);
    notifyNativeTarget();
    syncSaveButtons();
  }

  async function onStart(opts) {
    if (phase === "recording") return;
    await beginPageRecording(newSessionId(), opts);
  }

  async function stopSessionCore(fromNativeBar) {
    try { if (calState) stopCalibration("session_stop"); } catch (_) {}
    try {
      if (window.BleDfSweep) {
        if (typeof window.BleDfSweep.stopSpin === "function") window.BleDfSweep.stopSpin("session_stop");
        else if (typeof window.BleDfSweep.isSweeping === "function" && window.BleDfSweep.isSweeping()) {
          window.BleDfSweep.finish("session_stop");
        }
      }
    } catch (_) {}
    if (phase === "recording") {
      phase = "stopped";
      setState("stopped — ready to save");
      if (cameraStream) {
        try { cameraStream.getTracks().forEach((tr) => tr.stop()); } catch (_) {}
        cameraStream = null;
      }
    }
    if (fromNativeBar) {
      nativeStopSent = true;
    } else {
      try { requestNativeStopAndUpload(); } catch (_) {}
    }
  }

  async function onStop() {
    await stopSessionCore(false);
    syncSaveButtons();
  }

  function buildJsonl() {
    return records.map((r) => JSON.stringify(r)).join("\n") + (records.length ? "\n" : "");
  }

  function buildMetadata() {
    return {
      session_id: sessionId,
      gps_start_time_ms: gpsStartMs,
      phone_clock_start_ms: phoneClockStartMs,
      performance_time_origin_ms: perfOrigin,
      stopped_at_phone_ms: Date.now(),
      record_count: records.length,
    };
  }

  async function onUpload() {
    try { await onStop(); } catch (_) {}
    if (!sessionId) {
      setAction(inNativeApp()
        ? "Asked the app to save the walk now. Watch the status strip for an upload message."
        : "Nothing to save yet — press Start, then Upload.", !inNativeApp());
      syncSaveButtons();
      return;
    }
    setAction("Uploading…");
    el("btnUpload").disabled = true;
    const meta = buildMetadata();
    const jsonl = buildJsonl();
    const pcm = concatPcm();
    const wav = encodeWav(pcm, MIC_RATE);
    const fd = new FormData();
    fd.append("session_id", sessionId);
    fd.append("metadata", new Blob([JSON.stringify(meta)], { type: "application/json" }), "metadata.json");
    fd.append("records", new Blob([jsonl], { type: "application/x-ndjson" }), "records.jsonl");
    fd.append("audio", wav, sessionId + ".wav");
    try {
      const res = await fetch(UPLOAD_URL, { method: "POST", body: fd });
      const body = await res.json().catch(() => ({}));
      if (!res.ok) throw new Error(body.detail || body.error || res.statusText);
      setAction("Upload OK — " + (body.path || sessionId));
    } catch (e) {
      setAction("Upload failed: " + e.message, true);
      el("btnUpload").disabled = false;
    }
  }

  async function onClear() {
    if (calState) stopCalibration("session_clear");
    if (window.BleDfSweep && typeof window.BleDfSweep.reset === "function") {
      window.BleDfSweep.reset();
    }
    highlightHour(null);
    resetFeedbackStats();
    lastPredictionRecord = null;
    if (phase !== "stopped") return;
    records = [];
    pcmChunks = [];
    sessionId = null;
    perfOrigin = null;
    phoneClockStartMs = null;
    gpsStartMs = null;
    phase = "idle";
    sessionLabel.textContent = "Session: (preview)";
    setState("idle — preview continues");
    el("btnStart").disabled = false;
    el("btnUpload").disabled = true;
    el("btnClear").disabled = true;
    bleRssiSkippedCount = 0;
    refreshBleRssiSkippedUI();
    setAction("Buffers cleared; preview still active");
  }

  function onAnnotation() {
    const text = (el("annotationText").value || "").trim();
    if (!text) return;
    if (phase === "recording") {
      pushRecord("annotation", { text: text });
      setAction("Annotation logged");
    } else {
      setAction("Start recording to log annotations", true);
    }
    el("annotationText").value = "";
  }

  el("btnBlePickWatch").addEventListener("click", () => {
    unlockAlertAudio();
    if (inNativeApp()) {
      notifyNative("breadcrumb", "picker_open");
      renderNativeDevicePicker();
      const wrap = el("nativeDevicePicker");
      if (wrap) {
        wrap.hidden = false;
        if (wrap.scrollIntoView) wrap.scrollIntoView({ block: "nearest" });
      }
      bleStatus.textContent = nativePickedAddr
        ? "BLE: native target already set — tap another device to change"
        : "BLE: tap your target device in the list";
      bleStatus.className = "status-line ok";
      return;
    }
    if (!navigator.bluetooth || !navigator.bluetooth.requestDevice) {
      bleStatus.textContent = "BLE: unavailable — Web Bluetooth requestDevice missing";
      bleStatus.className = "status-line err";
      return;
    }
    requestBleDeviceFromGesture();
  });

  const btnBleRewatch = el("btnBleRewatch");
  if (btnBleRewatch) {
    btnBleRewatch.addEventListener("click", () => {
      const need = watchedBleDevices.filter((w) => w.watching && w.needsUserRewatch);
      if (!need.length) return;
      rewatchFromGesture(need[0]);
      unlockAlertAudio();
      for (let i = 1; i < need.length; i++) attemptRewatch(need[i]);
    });
  }

  el("btnBleScan").addEventListener("click", () => {
    unlockAlertAudio();
    if (inNativeApp()) {
      bleStatus.textContent = "BLE: native scan already running";
      bleStatus.className = "status-line ok";
      renderNativeDevicePicker();
      return;
    }
    if (bleScan) {
      bleStatus.textContent = "BLE: already scanning";
      bleStatus.className = "status-line ok";
      return;
    }
    if (!navigator.bluetooth || !navigator.bluetooth.requestLEScan) {
      bleStatus.textContent = "BLE: unavailable — enable Experimental Web Platform features";
      bleStatus.className = "status-line err";
      return;
    }
    requestBleScanFromGesture();
  });

  el("btnStart").addEventListener("click", () => {
    unlockAlertAudio();
    if (phase === "recording") return;
    if (inNativeApp()) {
      onStart().catch((e) => setAction(formatBleErr(e), true));
      return;
    }
    if (bleScan || hasActiveBleWatch()) {
      onStart().catch((e) => setAction(formatBleErr(e), true));
      return;
    }
    if (!navigator.bluetooth || !navigator.bluetooth.requestLEScan) {
      bleStatus.textContent = "BLE: unavailable — enable Experimental Web Platform features";
      bleStatus.className = "status-line err";
      onStart().catch((e) => setAction(formatBleErr(e), true));
      return;
    }
    requestBleScanFromGesture((ok) => {
      if (ok) {
        onStart().catch((e) => setAction(formatBleErr(e), true));
      } else if (hasActiveBleWatch()) {
        onStart().catch((e) => setAction(formatBleErr(e), true));
      }
    });
  });
  const photoBtn = el("btnTakePhoto");
  if (photoBtn) {
    photoBtn.addEventListener("click", function () {
      notifyNative("takePhoto");
    });
  }
  el("btnStop").addEventListener("click", () => { try { onStop(); } catch (e) { setAction("Stop failed: " + e.message, true); } });
  el("btnUpload").addEventListener("click", () => { try { onUpload(); } catch (e) { setAction("Upload failed: " + e.message, true); syncSaveButtons(); } });
  window.BleDfForceStopAndUpload = function () { return onUpload(); };
  window.BleDfSyncSaveButtons = syncSaveButtons;
  window.BleDfPage = {
    startFromNativeBar: function (nativeSessionId) {
      if (phase === "recording") return Promise.resolve();
      if (!nativeSessionId) return Promise.resolve();
      return beginPageRecording(String(nativeSessionId), { skipNativeNotify: true });
    },
    stopFromNativeBar: function () {
      return stopSessionCore(true).then(function () {
        syncSaveButtons();
      });
    },
  };
  setInterval(refreshPageBleAdsRate, 1000);
  syncSaveButtons();
  el("btnClear").addEventListener("click", () => onClear());
  el("addAnnotation").addEventListener("click", onAnnotation);
  const muteEl = el("muteSignalAlerts");
  if (muteEl) {
    muteEl.addEventListener("change", () => unlockAlertAudio());
  }
  el("wakeLock").addEventListener("change", () => {
    ensureWakeLock(el("wakeLock").checked);
  });
  document.addEventListener("pointerdown", function onFirstPointerForWakeLock() {
    document.removeEventListener("pointerdown", onFirstPointerForWakeLock, true);
    requestWakeLockIfEnabled(true);
  }, true);

  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState === "visible" && phase === "recording" && el("wakeLock").checked) {
      ensureWakeLock(true);
    }
  });

  function bindSetupDetails() {
    const d = document.getElementById("setupDetails");
    if (!d) return;
    try {
      d.open = localStorage.getItem("ble-df-setup-open") === "1";
    } catch (_) {}
    d.addEventListener("toggle", function () {
      try { localStorage.setItem("ble-df-setup-open", d.open ? "1" : "0"); } catch (_) {}
    });
    const ads = document.getElementById("sliceAdsNeeded");
    if (ads) {
      try {
        const saved = localStorage.getItem("ble-df-slice-ads");
        if (saved) ads.value = String(Math.max(1, Math.min(20, parseInt(saved, 10) || 5)));
      } catch (_) {}
      ads.addEventListener("change", function () {
        let n = parseInt(ads.value, 10);
        if (!isFinite(n) || n < 1) n = 5;
        if (n > 20) n = 20;
        ads.value = String(n);
        try { localStorage.setItem("ble-df-slice-ads", String(n)); } catch (_) {}
      });
    }
    const pace = document.getElementById("showPaceMarker");
    if (pace) {
      try { pace.checked = localStorage.getItem("ble-df-pace-marker") === "1"; } catch (_) {}
      pace.addEventListener("change", function () {
        try { localStorage.setItem("ble-df-pace-marker", pace.checked ? "1" : "0"); } catch (_) {}
      });
    }
  }

  bindSetupDetails();
  bindPredictorLabelUi();
  applyNativeAppUi();
  startPreview().catch((e) => setAction(e.message, true));
})();
