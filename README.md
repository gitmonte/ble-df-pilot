# BLE direction-finding exploratory pilot

**Early draft. Experimental. Not validated. Not for operational use.**

This repository is a learning project: a first, still-iterating draft of a Bluetooth Low Energy (BLE) direction-finding collector, a small on-page model, and the training and upload tools around them. Work is ongoing. The code and the results will change.

This Bluetooth work is an exploratory pilot toward lightweight, wearable-based direction finding for possible first-responder, emergency, and disaster use. The long-term hope is a tool that is easy to carry, ideally on both Android and iPhone, and that could later be networked in an ad hoc crisis. Whether it can help people on the ground, or staff at a NIMS/ICS (National Incident Management System / Incident Command System) or fire-department command post, is an open question — nothing here has been evaluated with responders. The aspiration is to help preserve life and property and to support recovery work.

This is an early draft. We will keep iterating.

> Do not use this software to make safety-critical or operational decisions. It has not been validated in controlled trials, has been tested with a narrow set of devices and places, and has known failure modes (including lost recordings).

## Status

This is an early version of the project, packaged as a draft so the work can be reviewed and extended.

- Collector **page** cache-bust stamps in this package: `app.js` / `predictor.js` at `20261205-0210` (see `www/index.html`).
- Android app in this package: **0.2.12** (`versionCode` 15), application id `com.bledf.app` (synced Dec 9, 2026).
- The live on-page model in the original project is a small CNN (about **18,935 parameters**, 30 Hz sensor grid, 4-second window) trained with a label-and-feedback flywheel. **Model weights are not included here** (see [Open choices](#open-choices)).
- A likely cause of some lost native uploads is discussed in [Iterations and problems](#iterations-and-problems). The current code streams large uploads, retries failed sends, never auto-deletes a local session folder after an upload attempt (the user can delete sessions from the list), and sets the standalone server size cap to 512 MB. That account is plausible from the code history but has not been verified in the field. A full field round-trip should still be confirmed before treating the bug as closed.

The Android sources had no prior git history on the private tree.

## Changes since Dec 1

Synced from the private `ble-df-android` and `ble-df-collector` trees (Dec 9, 2026). Summary of app and collector work between the Dec 1 GitHub package and **v0.2.12**:

**Android 0.2.10** (`versionCode` 13): Fixed BLE WebView starvation by throttling page flush (`FlushPolicy`, oldest-pending coalescing) instead of canceling flushes on every advert. Session bulk delete (`SessionDelete`, checkboxes on the session list). Native bottom bar only in the app (page `#dfBottomBar` hidden in WebView). Horizontal RSSI signal strip under the compass wheel. JVM unit tests grew past the prior 73-test baseline.

**Android 0.2.11** (`versionCode` 14): Recording state machine (`RecordingMachine`) — idle BLE scan on launch, no auto session until Start; Stop closes and uploads once; Close tears down the service. Nordic Semiconductor BLE library 2.11.0 for GATT RSSI with retry policy and target resolver. `BlePageFeedScheduler` replaces the throttled coalescer for page feed (~100 ms ticks). Page copy and GATT status lines; Web Bluetooth controls hidden in the native shell.

**Android 0.2.12** (`versionCode` 15): Classic Bluetooth inquiry alongside LE scan — merged device rows on the page, `classic.jsonl` while recording, LE ads/s split while classic discovery runs, toggle for A/B. Upload multipart includes `classic.jsonl` when present; the standalone `server/bledf_server.py` in this repo still only persists metadata, `records.jsonl`, audio, and photos (classic and paired streams are not written yet).

**Collector page (`www/`)**: Native classic payloads (`source: classic`), merged LE+classic device list with badges, classic toggle and discoverable hint, recording/UI fixes from the 0.2.10–0.2.12 plans (signal strip, one action bar in WebView, GATT and ads/s status).

**Training (`training/`)**: `flywheel_retrain.py`, `run_train.py`, `train_30hz.py`, and `sweep_retro_check.py` updated from the collector tree; `flywheel_io.py` remains package-only.

## Method: a data flywheel and small models

The core approach is a **data flywheel** built around **small-model training**, and it will expand as the learning continues:

1. **Collect** a session (BLE advertisements from a target, phone motion and orientation, optional microphone, camera, and location).
2. **Label** it in the field: close-up calibration, a step-and-hold spin / sweep, and clock-hour taps, plus right/wrong feedback on live guesses.
3. **Train** a small model on those labels and on earlier sessions.
4. **Deploy** the exported model to the collector page (and, later, more fully onto the app).
5. **Field-test**, gather new labels and feedback, and **repeat**.

A concept to carry forward, not built yet: these kinds of lightweight disaster models would ideally self-calibrate, or calibrate as a team, and calibrate to the environment, with small automatic updates and an ignore list for devices the team already knows about. That self-enhancing calibration needs to be explored in future iterations.

The current live model is small on purpose (about 19,000 parameters; an earlier, similar CNN finished a full CPU train in about a minute and a half). As the flywheel grows — more devices, more distances, more sites — the training setup can grow with it. The point of this draft is to keep that loop moving, not to present a finished detector.

`training/flywheel_retrain.py` is the script that produced the live on-page model. It pools on-page label and feedback records, holds out the newest labeled session as a gate, upweights wrong-verdict examples, and does not auto-deploy a model that fails that gate. Epochs are chosen on that same holdout, so the holdout score is selection-biased. Point it at your own recordings with `BLE_DF_DATA_DIR`. A starting `www/model.onnx` and `www/model_meta.json` are required.

`training/run_train.py` and `training/train_30hz.py` are earlier trainers. They label direction from GPS bearing to an estimated watch point, minus phone heading — the approach that was later rejected for live work. `run_train.py` requires `--smoke` or `--full`. `train_30hz.py` expects a site-1 / site-2 / site-3 session layout and an existing `www/model.onnx`. They remain as a record of that method, not as the way to train the live flywheel model.

The training library is `training/zerohero_lib/`. You can also list sessions in `training/sessions.json` (see `training/sessions.example.json`).

## Architecture

Four pieces work together:

| Piece | Role |
| --- | --- |
| **Android app** (`android/`) | A WebView host with a native BLE scan, sensors, optional microphone and camera, and private on-device session storage. Android WebView does not implement the [Web Bluetooth API](https://developer.mozilla.org/en-US/docs/Web/API/Web_Bluetooth_API#browser_compatibility). |
| **Collector page** (`www/`) | The field UI: pick a target, calibrate, spin/sweep, label, and see a live guess. It can also run in a desktop browser that supports Web Bluetooth. |
| **Upload server** (`server/bledf_server.py`) | A small standalone, stdlib-only HTTP module that serves the page and accepts a session (`metadata.json`, `records.jsonl`, a WAV, optional JPEGs). |
| **Training and export** (`training/`) | Scripts and a small library that turn labeled sessions into a compact ONNX model. The page loads that model with `www/predictor.js`. |

The page talks to the app through a native JavaScript bridge, `window.AndroidBleDf`. The app pushes advertisements, sensor samples, and events into the page through `window.nativeBle`, `window.nativeSensors`, and `window.nativeEvent`. When a session stops, the page can ask the app to close and upload the native recording. Uploads go to the server URL you configure — there is no hard-coded server address in this package.

Set the collection server once and reuse it everywhere:

- Environment: `BLE_DF_SERVER_URL` (example: `http://127.0.0.1:8080/ble-df-collector/`)
- Android: the same value, or `bledf.serverUrl` in `android/local.properties` (see `android/local.properties.example`). The app compiles it into `BuildConfig.BLE_DF_SERVER_URL`. The application id in this package is `com.bledf.app`.

The intended field setup is: the app opens the collector page, the collector page is also reachable as a site in a regular browser, and both upload sessions to the same handler.

## Models

Figures below are from CPU training on a small set of field walks. Weights are not in this repository. Clock times are UTC. Version stamps such as `20261130-2054` are identifiers, not timezone claims.

**Early GPS-label CNN.** Training started at 05:47 UTC on 30 November 2026 (late on 29 November in North American Central Time). This first compact CNN (about 15,287 parameters) was trained on three walks, about 15 minutes and about 300 target advertisements in total. Direction labels were designed, from the start, as GPS bearing to an estimated watch point minus phone heading. That labeling method was later rejected for live work (see the 00:14 and 00:59 UTC models below). Those early accuracies are not a fair measure of the current clock-label method and are not quoted as results here.

**Later GPS-label models (30 November into 1 December 2026).** After that first CNN, two further GPS-bearing models were trained the next evening:

- At 00:14 UTC on 1 December, a 1 Hz retrain.
- At 00:59 UTC, a 30 Hz GPS-label model (about 18,935 parameters) that was deployed to the live page. A later check found that these evening models were still supervised by GPS bearing, not by body-relative clock calls, and they were superseded by the clock-label work below.

**Clock-label models, from a contemporaneous progress note:**

- A model trained on calibration labels and deployed at 01:56 UTC on 1 December. In a walk in a new area at 02:02 UTC it agreed with the labels **40.4%**, versus a **31.1%** majority-class baseline — the first clear win over guessing at an unseen site in that note.
- A three-session experiment around 02:13 UTC produced two related numbers. A model trained with the new-area walk held out, taking the best of 15 epochs at epoch 11, reached **0.440** on that holdout (versus **0.422** for the 01:56 model and **0.291** majority on that fold). The model actually deployed at 02:13 was then **refit on all three sessions, including the new-area walk**, so 0.440 is not the deployed model's holdout score.
- Leave-one-session-out figures in that same note improved on all three walks after pooling sessions (0.396→0.422, 0.502→0.526, 0.422→0.433).

**Other small models tried (not deployed).** A LightGBM two-way bakeoff, reported around 03:06 UTC on 1 December, scored **0.291** and **0.329** on an earlier walk and was not deployed. A MiniRocket model (aeon) reported around 03:17 UTC scored **0.406** versus the then-live **0.401** on that same walk, and **0.398** versus **0.358** on a later walk; it was also not deployed. `training/requirements.txt` lists `lightgbm` and `aeon` as optional extras for those comparisons.

**Live flywheel model `20261130-2054`** (the model version recorded in later sessions). The direction head was trained with `training/flywheel_retrain.py` on labels plus feedback, with the newest session held out entirely, wrong-verdict examples upweighted by 2, left/right mirroring and class balance. **14 epochs were chosen on that same holdout**, so the holdout figure is selection-biased. Direction accuracy on that holdout was **0.401**, versus a majority baseline of **0.380** and **0.371** for the then-live model (the previous live model was below majority). About **18,935** parameters, 30 Hz sensor grid, 4-second window, nine input channels (normalized RSSI, a presence mask, relative heading, accelerometer, gyroscope). This is a small difference on a single holdout walk, not a claim of operational accuracy.

`www/predictor.js` consumes that window shape and produces distance and direction logits. Export your own `www/model.onnx` and `www/model_meta.json` to use it (see [Training](#training-and-exporting-a-model)).

## Results

Numbers below are from sessions stored on the project server and from training reports written at the time. **Session files themselves are not in this repository.** Clock times are UTC. Session identifiers are omitted here; counts and dates are enough.

On the project server through 1 December 2026, **31 sessions** had been uploaded, excluding two test uploads: **20** from the collector page and **11** from the native app. The latest of those native uploads arrived at 07:27 UTC on 1 December, before the 07:39 UTC copy date.

The model figures are in [Models](#models) above.

**Field session starting 07:12:48 UTC on 1 December 2026**, checked against the uploaded records (page session, model `20261130-2054`). Duration about **426 s** (~7.1 minutes; **~426.3 s** from first to last scan row for the rates below):

- **Calibration:** one 10-second close-up hold at 12 o'clock, stored as 10 one-second calibration labels. The model predicted `ahead` on all 10 labels. Nearby live RSSI was about **−44 dBm**.
- **Spin / sweep:** all 12 clock-hour slices went green (advertisement counts 7, 5, 5, 10, 17, 16, 7, 10, 16, 7, 6, 7) with the rule of **≥5 advertisements** and a **fixed 1 s** dwell. No sweep warning. The sweep peak was **17.9°**, then adjusted by **−14°** to **3.9°** (accepted as 12 o'clock). Both the original and adjusted bearings were stored. During the spin window, 113 target advertisements averaged **−75.5 dBm**.
- **After the spin,** five Watch-at taps (12, 3, 12, 9, 12): the model matched **2 of 5**. Right/Wrong votes on the session were **3 and 3**.
- **379** live direction predictions in the file: `ahead` **70.4%**, `behind` **13.2%**, `right` **13.2%**, `left` **3.2%**. The model leaned toward `ahead`.
- **184** advertisements from the chosen target (**0.432/s** over the **~426.3 s** session span used for scan rows), mean RSSI **−71.3 dBm**. The same file also contains 7,953 scan records for all nearby devices (**18.7/s** over that same span). The session's uploaded audio file is empty (44-byte WAV placeholder).

These figures describe one stretch of iteration, not a completed system.

## Iterations and problems

The project has been moving quickly. The list below is the recent page and app line, with the problem, the cause as we understand it, and the fix or status. Page versions are cache-bust stamps on the collector files. App versions are `versionName` / `versionCode` from Gradle backups.

**Page line:** `2201` → `2230` → `2249` → `2251` → `2305` → `2317` → `2338` → `2341` → `0015` → `0048` and later (this package: `20261205-0210`)  
(full stamps: `20261130-2201`, `20261130-2230`, `20261130-2249`, `20261130-2251`, `20261130-2305`, `20261130-2317`, `20261130-2338`, `20261130-2341`, `20261201-0015`, `20261201-0048`, … `20261205-0210`). Stamp `2341` added the page microphone and photo controls. Stamps `2201`, `2230`, and `2249` are earlier native-integration pages.

**App line:** `0.1.0` (versionCode 1) → `0.2.0` (2) → `0.2.1` (3) → `0.2.2` (4) → `0.2.3` (5) → `0.2.10` (13) → `0.2.11` (14) → **`0.2.12` (15)**

### Zero BLE advertisements (scan started before the permission grant)

**Problem.** Early on, a first install could show no advertisements until the app was force-stopped. That report is from field use; no log of that first failure is in this tree. **Cause (as understood).** The collector service could start the unfiltered BLE scan before the Nearby Devices permission had been granted. The foreground service also survived a swipe-away, so a failed early scan could stick. **Fix / status.** The current scanner refuses to start without the permission, and it restarts when the permission is granted, when Bluetooth turns back on, and on resume if the scan has gone quiet. The permission gate and those restarts shipped in 0.2.0. A health check that restarts after about 8 seconds of silence shipped in **0.2.1**. Those behaviors are still in the 0.2.3 and later line (this package is **0.2.12**).

### No Web Bluetooth in the WebView (native bridge)

**Problem.** The field page is shown inside the Android app's WebView, so a browser-style `requestDevice` path cannot scan there. **Cause.** Android WebView does not implement the [Web Bluetooth API](https://developer.mozilla.org/en-US/docs/Web/API/Web_Bluetooth_API#browser_compatibility). **Fix / status.** The app scans natively and exposes `window.AndroidBleDf`. It pushes advertisements, sensor samples, and events to `window.nativeBle`, `window.nativeSensors`, and `window.nativeEvent`. Page version `2251` is a native-sensor integration on that line (earlier native work appears in `2201`, `2230`, and `2249`). A regular browser can still use the page when Web Bluetooth is available; the app path does not depend on that.

### The jumping device list

**Problem.** The nearby-device list jumped as advertisements arrived, which made tapping a target difficult. **Cause.** The list was not a fixed-height box and was not kept in a stable order. **Fix / status.** Device-list work began in page version `2305`. A fixed 220 px list appears in later page files (it is not in the pre-change `2305` copy). The current sort pins selected devices first, then orders the rest by signal strength (strongest first). Still in `0048` and later page stamps (this package: `20261205-0210`).

### A stuck spin, then step-and-hold, data-driven slices

**Problem.** An early spin could get stuck or feel like a timed animation that did not follow the actual turn. **Cause.** The first spin pacing was time-based rather than driven by whether each clock-hour slice had enough data. **Fix / status.** The spin is now step-and-hold: 12 slices around the compass. A slice turns green when it has at least five advertisements (configurable in Setup, capped at 20) and at least one second of dwell (**fixed at 1 s**, not configurable). A cue beep marks a completed slice, then the operator turns to the next. The spin starts only when the operator starts it — it does not auto-start after calibration. The Start/Stop/Redo/Accept controls sit directly under the compass starting in page version `2338` (in the `2317` page the spin button was still above the compass). The ring itself stays on the compass.

### The confusing pace dot

**Problem.** A moving pace mark on the compass was easy to mistake for a direction reading or a required target. **Cause.** An optional timed “keep turning” cue was visible by default. **Fix / status.** The timed pace marker is off by default. A Setup checkbox can turn it back on. The data-driven green slices are the primary cue.

### Android scan limits (5 starts / 30 s, 30-minute opportunistic)

**Problem.** Scans died or went quiet after repeated restarts, or after a long run. **Cause.** Android reports [`SCAN_FAILED_SCANNING_TOO_FREQUENTLY`](https://developer.android.com/reference/android/bluetooth/le/ScanCallback#SCAN_FAILED_SCANNING_TOO_FREQUENTLY) when an app starts scans too often. Unfiltered scans may also be downgraded to [opportunistic](https://developer.android.com/reference/android/bluetooth/le/ScanSettings#SCAN_MODE_OPPORTUNISTIC) after a long run. The figures used here — at most five unfiltered `startScan` calls in 30 seconds, and a roughly 30-minute window before demotion — are the usual description of that platform behavior. **Fix / status.** `ScanStartLimiter` caps restarts at four per 30 seconds with backoff. The scanner refreshes at 25 minutes, before the 30-minute window, and restarts after 8 seconds of silence. Unit tests cover the limiter. Shipped in 0.2.1 and still in the 0.2.3 and later line (this package is **0.2.12**).

### Page advertisement rate versus the native log

**Problem.** The collector page often saw a thin stream of target advertisements, on the order of **0.4 per second**, which is barely enough to fill spin slices. **Cause.** Early collection used a browser Web Bluetooth path. Measured target rates on that path were about **0.19–0.63 per second**, versus about **0.58–0.70 per second** in later native-app sessions — overlapping ranges, not a large gap. Across the 07:12 UTC page session and native sessions checked for that period, the chosen target appeared about **0.41–0.70 times per second** (under once per second). **Fix / status.** The app records a native scan into the session and forwards advertisements to the page. In the 07:12 UTC session, scan rows carry `payload.source = native` (there is no top-level `source` on those page records) and still contain only **184** target advertisements (**0.432/s**), while the same file has **7,953** scan records for all nearby devices (**18.7/s** over the ~426.3 s session). Three of the uploaded `s-*-native` sessions are about **0.58–0.70** target advertisements per second; eight further native sessions use an `n-*` prefix. The native log is the more complete record of nearby devices and should be the training source when it is present. Uploading that log reliably is covered later in this list.

### Microphone and camera added late

**Problem.** Early sessions had no field audio or photos, even though spoken commentary and a picture of the setup are useful for later training and review. **Cause.** Version 0.1.0 and page `2338` shipped without a photo control on the page. **Fix / status.** The app later added a 16 kHz mono PCM WAV and on-demand JPEGs. Page version `2341` added the matching microphone and photo controls, after `2338`. Those captures only help if the native session is actually closed and uploaded.

### Stop / Upload failing, and lost sessions

**Problem.** After a long walk, Stop and Upload on the page did not save the session. Reloading the page and installing an update were used as rescues; some walks were thought not to have arrived on the server. **Cause.** The page's Stop/Upload path did not reliably call the app's close-and-upload, and a session held only in the page can disappear on reload. Native recordings live in app-private storage, but they still have to be closed and sent. Large native sessions also failed in transit (next section). **Fix / status.** Page `0048` and later exposes Upload at the top and asks the app to save. The current app tree includes leftover-session upload on start, repair of an audio file that was not closed cleanly, a native Stop & Upload control, and a saved-session list. The 0.2.2 source backup on hand is only a partial tree, so those features are not attributed to a specific version here. Completeness of every walk is not verified; at least one native session from early 1 December did reach the server.

### Native session lost on rotation — a plausible cause, fixed in 0.2.3 (unverified in the field)

**Problem.** Starting or rotating a page session, or tapping Stop & Upload, could abandon a native recording. The 07:12 UTC session's uploaded audio is an empty 44-byte WAV; a longer native recording from that stretch did not arrive. **Cause (likely, not yet verified in the field).** This first looked like a hand-off bug in session rotation. A plausible cause in the 0.2.3 work is that an older `SessionUploader` loaded session files into memory with `readBytes()` (that pattern is confirmed in the 0.1.0 uploader; the 0.2.2 uploader was not backed up) and could run out of memory on a large recording. No OOM log was found, and uploads as large as about 66 MB did arrive, so this remains a hypothesis. **Fix / status.** The current code streams the multipart body from disk (64 KiB chunks, fixed-length streaming mode), retries a send when the response is not HTTP 200, and does not auto-delete a session folder after a failed upload attempt (the user can delete sessions from the list). The standalone server's cap is **512 MB**. `SessionRotate` is meant to serialize close → upload-if-content → start, and leftover sessions can be sent on launch. Verify a full field round-trip (records, audio, and photos) before treating the bug as closed.

### Install-over versus uninstall, and `versionCode`

**Problem.** An update that required uninstalling the app would delete walks still stored on the phone. **Cause.** Android will not replace an installed app unless the new APK is signed with the [same key](https://developer.android.com/studio/publish/app-signing) and has a [higher `versionCode`](https://developer.android.com/studio/publish/versioning). A lower or equal `versionCode`, or a different signature, leads to an uninstall/reinstall path. Uninstall removes [app-private files](https://developer.android.com/training/data-storage). **Fix / status.** Keep one private keystore, increment `versionCode` on every build you want to install over the previous one (`0.1.0`=1 … `0.2.12`=15 in this package), and never uninstall to “make the update work” if unsent sessions matter. This repository does **not** include a keystore. Generate your own, and keep it out of git. Debug builds here use the default Android debug keystore.

### Sweep line freeze and adjust

**Problem.** A live sweep line that kept moving after the turn was hard to trust, and there was no way to fine-tune the peak before accepting it. **Cause.** The first sweep UI did not freeze the line at the end of the spin or offer an adjust step. **Fix / status.** When the sweep ends, the line freezes. The operator can nudge it (the 07:12 UTC session stored an original peak of 17.9° and an adjusted peak of 3.9°) and then Accept. The original, adjusted, and accepted bearings are written to the session.

### The model leaning toward “ahead,” and weakness at distance

**Problem.** Live guesses are often “ahead,” and they are less reliable once the target is no longer at close-up RSSI. **Possible factors** (not isolated by an ablation): small data, a single antenna, body shadowing, and a class balance that still favors `ahead` in the field. On the 07:12 UTC session the model was correct on all 10 one-second labels from the close-up calibration hold at about −44 dBm, then only 2 of 5 taps at about −70 to −80 dBm, and 70.4% of all live predictions were `ahead`. **Fix / status.** Open, and exactly what the flywheel is for: more labeled distance and direction examples, not just another architecture change. No retrain was run on the 07:12 UTC session in this package.

## Limitations

- Not validated; not for operational or safety-critical use.
- One target type has been used in the field work so far: a BLE advertiser. In the 07:12 UTC session the chosen device advertised services `0x180F` (Battery), `0x180A` (Device Information), and `0xFEE7` only — not the Heart Rate service (`0x180D`). One kind of Android receiver has carried the collector. Other devices and distances are future work.
- A single phone antenna is a weak direction sensor. Body shadowing and phone orientation are likely to matter; RSSI alone is not a bearing.
- The live model leans toward `ahead` and is weaker at a distance than up close.
- Training sets are still small. On the flywheel holdout (one held-out walk) the selected model scored 0.401, versus a majority baseline of 0.380 and a previous live score of 0.371; 14 epochs were chosen on that same holdout, and there is no significance test.
- GPS-derived direction labels were tried and rejected for live work. `run_train.py` and `train_30hz.py` still implement that older method; use `flywheel_retrain.py` for the label-and-feedback path.
- Native recordings can still fail to arrive if an upload is not verified. Uploaded audio may be empty even when the operator recorded. The 0.2.3 and later streaming uploader should be confirmed in the field.
- The page's view of the target can be thinner than the unfiltered native scan of all nearby devices.
- The Android app is the only native host so far. An iPhone build is a goal, not a deliverable in this draft.
- Location, audio, and photos are sensitive. This repository ships no session data. If you collect your own, treat it as private.

## Repository layout

```
android/     Android app (Gradle, Kotlin, unit tests), application id com.bledf.app
www/         Collector page, predictor, sweep UI, vendored ONNX Runtime Web
server/      Standalone upload-and-static server (stdlib only) and tests
training/    Training library, flywheel_retrain, run_train / train_30hz, and checks
data/        Empty placeholder (.gitkeep). Session recordings are not shipped.
```

Session recordings, WAV files, photos, APKs, keystores, Gradle and `node_modules` caches, and model weights are intentionally absent. One-off training scripts that named real session identifiers are also omitted, except for the sanitized flywheel trainer described above.

## Data format

Each uploaded session is a directory named after `session_id`:

```
data/<session_id>/
  metadata.json
  records.jsonl
  <session_id>.wav
  photo-....jpg          # optional
  classic.jsonl          # optional (native app, when present)
```

The multipart form always sends `session_id`, `metadata`, `records`, and `audio`, and `classic.jsonl` when present (the standalone server in this repo does not save it yet). Photos use fields named `photo__<filename>`.

### `metadata.json`

Native app (source `native`):

```json
{
  "session_id": "s-example-001",
  "linked_session_id": null,
  "source": "native",
  "app_version": "0.2.12",
  "started_at_phone_ms": 0,
  "stopped_at_phone_ms": 0,
  "record_count": 0,
  "collects": ["ble", "sensors", "gps", "wifi", "audio", "photos"],
  "audio_filename": "s-example-001.wav",
  "audio_sample_rate": 16000,
  "audio_channels": 1,
  "audio_bits": 16,
  "photos": []
}
```

The page also writes a shorter metadata object with `gps_start_time_ms`, `phone_clock_start_ms`, `performance_time_origin_ms`, `stopped_at_phone_ms`, and `record_count`.

Audio is 16 kHz mono PCM16 WAV. WAV `t=0` is the session start.

### `records.jsonl`

One JSON object per line.

Native records:

```json
{
  "ts_wall_ms": 0,
  "elapsed_realtime_ns": 0,
  "source": "native",
  "type": "scan",
  "payload": {},
  "session_id": "s-example-001"
}
```

Native `type` values: `scan` (BLE advertisement), `sensor`, `geo`, `photo`, `event`, and on some sessions `wifi_scan`.

Page records use `timestamp` instead of `ts_wall_ms` and include `scan`, `sensor`, `geo`, `photo`, `event`, `label`, `feedback`, `prediction`, `sweep`, `sweep_pair`, and `annotation`. On page sessions, native-scan rows typically carry `source` inside `payload`, not at the top level.

Clock-hour labels are the usual training target: 12/11/1 = ahead, 3/2/4 = right, 6/5/7 = behind, 9/8/10 = left.

RSSI 127, null, and non-finite values are treated as invalid and should be dropped before training.

## Running the upload server

Python 3, standard library only:

    python3 server/bledf_server.py

Defaults:

| Variable | Default |
| --- | --- |
| `BLE_DF_BIND` | `127.0.0.1` |
| `BLE_DF_PORT` | `8080` |
| `BLE_DF_DOCROOT` | `www/` |
| `BLE_DF_DATA_DIR` | `data/` |
| `BLE_DF_PUBLIC_PATH` | `/ble-df-collector` |
| `BLE_DF_ALLOWED_NET` | unset (any client). Set to a CIDR to restrict uploads. |

The page is at `http://127.0.0.1:8080/ble-df-collector/`. Uploads are `POST /ble-df-collector/upload`. The maximum upload size is 512 MB. Default bind is localhost. Do not expose the server to the public internet without adding your own authentication and access control.

## Building the Android app

You need JDK 17 and the Android SDK (compile / target SDK 36, min SDK 31). This tree does not include a keystore, `local.properties`, or a prebuilt APK.

    cd android
    cp local.properties.example local.properties
    # set sdk.dir and bledf.serverUrl (or export BLE_DF_SERVER_URL)
    ./gradlew assembleDebug testDebugUnitTest

This uses the default Android debug keystore. **Do not ship the debug key.** For a release build, generate your own keystore and point a `signingConfigs.release` block at it:

    keytool -genkeypair -v -keystore release.keystore -alias bledf \
      -keyalg RSA -keysize 2048 -validity 10000

Keep the keystore and passwords out of the repository.

To install over an existing copy of the app, the new APK must be signed with the [same key](https://developer.android.com/studio/publish/app-signing) and a [higher `versionCode`](https://developer.android.com/studio/publish/versioning). Uninstalling deletes [locally stored sessions](https://developer.android.com/training/data-storage).

## Training and exporting a model

Install the core packages, then run the flywheel trainer (the path used for the live model):

    cd training
    pip install -r requirements.txt
    export BLE_DF_DATA_DIR=/path/to/data
    export BLE_DF_WATCH_NAME="your device name substring"
    # optional: export BLE_DF_WATCH_ID=...
    # Requires an existing www/model.onnx and www/model_meta.json to fine-tune.
    python3 flywheel_retrain.py --dry-run
    # If the gate passes and you want to copy into www/:
    python3 flywheel_retrain.py

`flywheel_retrain.py` writes ONNX and `model_meta.json` under `training/exports/`, and on a successful (non-dry-run) gate it also copies them into `www/`. Add `--verify-http` if you want it to fetch `BLE_DF_SERVER_URL` after the copy and roll back on failure.

The earlier GPS-bearing trainers, kept for reference:

    python3 run_train.py --smoke
    python3 run_train.py --full --epochs 30
    python3 train_30hz.py

`run_train.py` exports to `training/exports/model.onnx` and does not write `model_meta.json`. `train_30hz.py` expects an existing `www/model.onnx`, a site-1 / site-2 / site-3 session layout, and can write a 30 Hz model plus metadata under `training/exports/`. Neither script is the live flywheel path.

`training/zerohero_lib/config.py` discovers session folders under `data/`, or you can copy `training/sessions.example.json` to `training/sessions.json` and assign site ids. The Marimo notebook `train_zerohero_cnn.py` needs the optional `marimo` package, which is not in the core `requirements.txt`. Optional `lightgbm` and `aeon` extras are listed there for the bakeoffs described in [Models](#models). A CPU is enough for these small models.

## Tests

Run each suite from the repository root, in separate commands:

    ./android/gradlew -p android testDebugUnitTest
    python3 -m unittest discover -s server -t server

Or `cd` into one directory at a time (`cd android && ./gradlew testDebugUnitTest`, then return to the root before `cd server && python3 -m unittest test_bledf_server.py`).

Additional checks in this tree:

- `training/verify_needle_geometry.py` — compass-needle geometry check.
- `training/feedback_shape_dry_run.js` — shape check for feedback records (Node).
- `training/sweep_peak_check.js` — sweep peak helper check (Node; expects `www/sweep.js`).

Session playback tests that need private recordings are not included.

## Roadmap / next iterations

- Verify a full native session round-trip (records, audio, photos) with the 0.2.3 and later streaming uploader and the 512 MB server cap.
- Retrain on a held-out field session once a complete recording is in hand, using `flywheel_retrain.py`.
- Reduce the “ahead” bias and improve distance behavior with more labeled examples, not just another architecture change.
- Collect with more than one receiver and more than one class of target, at more distances and sites.
- Carry the small model more fully onto the app, including an on-device “calibrate on this phone” fine-tune if it stays small enough.
- Explore team calibration and an ignore list for already-known devices.
- An iPhone collector remains a goal.

## License

MIT (proposed for this draft; may change before a public release). See [LICENSE](LICENSE).

## Open choices

- **License.** Same as the [License](#license) section above unless changed before a public release.
- **Model weights.** The live ONNX file is small (~78 KB) but is omitted here, along with training exports, so this tree does not ship a fitted model or training-run metadata. Export your own into `www/model.onnx` and `www/model_meta.json`.
- **Repository name.** A neutral name such as `ble-df-pilot` fits the framing.

## Source note

Android and collector sources were copied from a read-only copy taken at 07:39:45 UTC on 1 December 2026 (Android at 0.2.3). This package was synced again from the private `ble-df-android` and `ble-df-collector` trees on **Dec 9, 2026** at **0.2.12** (see [Changes since Dec 1](#changes-since-dec-1)); it does not modify those original trees.
