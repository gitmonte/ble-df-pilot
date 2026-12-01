# BLE direction-finding exploratory pilot

**Early draft. Experimental. Not validated. Not for operational use.**

This repository is a learning project: a first, still-iterating snapshot of a Bluetooth Low Energy (BLE) direction-finding collector, a small on-page model, and the training and upload tools around them. Work is ongoing. The code and the results will change.

This Bluetooth work is an exploratory pilot toward lightweight, wearable-based direction finding for first responder and volunteer disaster rescue. The aim is something that is easy to use and lightweight, ideally deployable on both Android and iPhone, that could potentially network together in an ad hoc crisis situation, and that would be immediately useful to people at the ground level and at the NIMS and ICS command level and fire department level — all the different levels — to preserve, save, and recover.

It is a progress update for an exploratory pilot, not a finished result. We will continue to iterate.

> Do not use this software to make safety-critical or operational decisions. It has not been validated in controlled trials, has been tested with a narrow set of devices and places, and has known failure modes (including lost recordings).

## Status

This is an early version of the project, packaged as a draft so the work can be reviewed and extended.

- Collector **page** version in this snapshot: `20261201-0048`.
- Android app in this snapshot: **0.2.3** (`versionCode` 5), snapshotted at **1:39:45 AM America/Chicago on 1 December 2026** from sources last modified at **1:38:48 AM** the same morning. Version 0.2.3 was still being edited at the time of the snapshot.
- The live on-page model in the original project is a small CNN (about **18,935 parameters**, 30 Hz sensor grid, 4-second window) trained with a label-and-feedback flywheel. **Model weights are not included here** (see [Open choices](#open-choices)).
- The cause of several lost native uploads is now known (see [Iterations and problems](#iterations-and-problems)). This snapshot streams large uploads, retries failed sends, never deletes a local session folder, and raises the server size cap. A full field round-trip should still be verified before treating that bug as closed.

The Android sources had no prior git history on the private tree.

## Method: a data flywheel and small models

The core approach is a **data flywheel** built around **small-model training**, and it will expand as the learning continues:

1. **Collect** a session (BLE advertisements from a target, phone motion and orientation, optional microphone, camera, and location).
2. **Label** it in the field: close-up calibration, a step-and-hold spin / sweep, and clock-hour taps, plus right/wrong feedback on live guesses.
3. **Train** a small model on those labels and on earlier sessions.
4. **Deploy** the exported model to the collector page (and, later, more fully onto the app).
5. **Field-test**, gather new labels and feedback, and **repeat**.

A concept to carry forward, not built yet: these kinds of lightweight disaster models would ideally self-calibrate, or calibrate as a team, and calibrate to the environment, with small automatic updates and an ignore list for devices the team already knows about. That self-enhancing calibration needs to be explored in future iterations.

The current live model is small on purpose (tens of thousands of parameters, trainable on a CPU in minutes). As the flywheel grows — more devices, more distances, more sites — the training setup can grow with it. The point of this draft is to keep that loop moving, not to present a finished detector.

One-off retrain scripts that hard-coded private session identifiers are not in this tree. The training library (`training/zerohero_lib/`), `training/run_train.py`, and `training/train_30hz.py` remain. Point them at your own recordings with `BLE_DF_DATA_DIR` and, optionally, `training/sessions.example.json` copied to `training/sessions.json`. A flywheel pass pools label and feedback records, holds out the newest session as an honest gate, upweights wrong-verdict examples, and should not auto-deploy a model that fails that gate.

## Architecture

Four pieces work together:

| Piece | Role |
| --- | --- |
| **Android app** (`android/`) | A WebView host with a native BLE scan, sensors, optional microphone and camera, and private on-device session storage. The WebView does not provide Web Bluetooth. |
| **Collector page** (`www/`) | The field UI: pick a target, calibrate, spin/sweep, label, and see a live guess. It can also run in a desktop browser that supports Web Bluetooth. |
| **Upload server** (`server/bledf_server.py`) | A small standalone, stdlib-only HTTP module that serves the page and accepts a session (`metadata.json`, `records.jsonl`, a WAV, optional JPEGs). |
| **Training and export** (`training/`) | Scripts and a small library that turn labeled sessions into a compact ONNX model. The page loads that model with `www/predictor.js`. |

The page talks to the app through a native JavaScript bridge, `window.AndroidBleDf`. The app pushes advertisements, sensor samples, and events into the page through `window.nativeBle`, `window.nativeSensors`, and `window.nativeEvent`. When a session stops, the page can ask the app to close and upload the native recording. Uploads go to the server URL you configure — there is no hard-coded server address in this snapshot.

Set the collection server once and reuse it everywhere:

- Environment: `BLE_DF_SERVER_URL` (example: `http://127.0.0.1:8080/ble-df-collector/`)
- Android: the same value, or `bledf.serverUrl` in `android/local.properties` (see `android/local.properties.example`). The app compiles it into `BuildConfig.BLE_DF_SERVER_URL`. The application id in this snapshot is `org.bledf.app`.

The intended field setup is: the app opens the collector page, the collector page is also reachable as a site in a regular browser, and both upload sessions to the same handler.

## Models

All of the figures below are from CPU training on a small set of field walks. Weights are not in this repository. Times are America/Chicago.

**Early GPS-label CNN (30 November 2026, late evening into midnight).** A first CPU train used GPS-derived direction labels on three walks (about 15 minutes and about 300 target advertisements in total), with a compact CNN of about 15,287 parameters. A later check found that those labels came from GPS bearing, not from body-relative clock calls, so those accuracies are **not** a fair measure of the current method and are not quoted as results here. The project then switched to on-page clock labels.

**Clock-label models (evening of 30 November 2026), from the contemporaneous progress note:**

- A model trained on calibration labels and deployed at 7:56 PM. In a walk in a new area at 8:02 PM it agreed with the labels **40.4%**, versus a **31.1%** majority-class baseline — the first clear win over guessing at an unseen site in that note.
- A three-session retrain deployed at 8:13 PM reached **0.440** on that new-area holdout, versus **0.422** for the 7:56 PM model and **0.291** majority.
- Leave-one-session-out figures in that same note improved on all three walks after pooling sessions (0.396→0.422, 0.502→0.526, 0.422→0.433).

**Live flywheel model `20261130-2054`** (the model version recorded in later sessions). Direction head trained on labels plus feedback, with the newest session held out entirely, wrong-verdict examples upweighted by 2, left/right mirroring and class balance, 14 epochs chosen on that holdout. Honest holdout direction accuracy **0.401**, versus **0.371** for the then-live model. About **18,935** parameters, 30 Hz sensor grid, 4-second window, nine input channels (normalized RSSI, a presence mask, relative heading, accelerometer, gyroscope). This is a small improvement on a small holdout, not a claim of operational accuracy.

`www/predictor.js` consumes that window shape and produces distance and direction logits. Export your own `www/model.onnx` and `www/model_meta.json` to use it.

## Results

Numbers below are from sessions stored on the project server and from training reports written at the time. **Session files themselves are not in this repository.** Times are America/Chicago. Session identifiers are omitted here; counts and dates are enough.

As of the snapshot, **23 sessions** had been uploaded: 20 from the collector page and 3 from the native app.

The model figures are in [Models](#models) above.

**Field session starting 1:12:48 AM on 1 December 2026**, checked against the uploaded records (page session, model `20261130-2054`). Duration **426 seconds** (~7.1 minutes):

- **Calibration:** 10 close-up touches at 12 o'clock. The model predicted `ahead` on all 10. Nearby live RSSI was about **−44 dBm**.
- **Spin / sweep:** all 12 clock-hour slices went green (advertisement counts 7, 5, 5, 10, 17, 16, 7, 10, 16, 7, 6, 7) with the configured rule of **≥5 advertisements** and **≥1 s** dwell. No sweep warning. The sweep peak was **17.9°**, then adjusted by **−14°** to **3.9°** (accepted as 12 o'clock). Both the original and adjusted bearings were stored. During the spin window, 113 target advertisements averaged **−75.5 dBm**.
- **After the spin,** five Watch-at taps (12, 3, 12, 9, 12): the model matched **2 of 5**. Right/Wrong votes on the session were **3 and 3**.
- **379** live direction predictions in the file: `ahead` **70.4%**, `behind` **13.2%**, `right` **13.2%**, `left` **3.2%**. The model leaned toward `ahead`.
- **184** advertisements from the chosen target (0.434 per second over 424 s), mean RSSI **−71.3 dBm**. The same file also contains 7,953 scan records for all nearby devices. The session's uploaded audio file is empty (44-byte WAV placeholder).

These figures describe one night of iteration, not a completed system.

## Iterations and problems

The project has been moving quickly. The list below is the recent page and app line, with the problem, the cause as we understand it, and the fix or status. Page versions are cache-bust stamps on the collector files (backed up beside the page). App versions are `versionName` / `versionCode` from Gradle backups.

**Page line:** `2251` → `2305` → `2317` → `2338` → `0015` → `0048`  
(full stamps: `20261130-2251`, `20261130-2305`, `20261130-2317`, `20261130-2338`, `20261201-0015`, `20261201-0048`)

**App line:** `0.1.0` (versionCode 1) → `0.2.0` (2) → `0.2.1` (3) → `0.2.2` (4) → **`0.2.3` (5, in this snapshot)**

### Zero BLE advertisements (scan started before the permission grant)

**Problem.** A first install could show no advertisements until the app was force-stopped. The process had already started a scan. **Cause.** The collector service could start the unfiltered BLE scan before the Nearby Devices permission had been granted. The foreground service also survived a swipe-away, so a failed early scan could stick. **Fix / status.** The current scanner refuses to start without the permission, and it restarts when the permission is granted, when Bluetooth turns back on, and on resume if the scan has gone quiet. A health check restarts after about 8 seconds of silence. Shipped from 0.2.0 onward; still present in this 0.2.3 snapshot.

### No Web Bluetooth in the WebView (native bridge)

**Problem.** The field page is shown inside the Android app's WebView, which does not provide Web Bluetooth, so a browser-style `requestDevice` path cannot scan there. **Cause.** Platform limitation of the WebView, not a missing permission in the page. **Fix / status.** The app scans natively and exposes `window.AndroidBleDf`. It pushes advertisements, sensor samples, and events to `window.nativeBle`, `window.nativeSensors`, and `window.nativeEvent`. Page version `2251` is the backed-up native-sensor integration. A regular browser can still use the page when Web Bluetooth is available; the app path does not depend on that.

### The jumping device list

**Problem.** The nearby-device list jumped as advertisements arrived, which made tapping a target difficult. **Cause.** The list was not a fixed-height box and was not kept in a stable order. **Fix / status.** Page version `2305` (`devlist` backup): a fixed 220 px list, sorted by signal strength (strongest first). Still in `0048`.

### A stuck spin, then step-and-hold, data-driven slices

**Problem.** An early spin could get stuck or feel like a timed animation that did not follow the actual turn. **Cause.** The first spin pacing was time-based rather than driven by whether each clock-hour slice had enough data. **Fix / status.** The spin is now step-and-hold: 12 slices around the compass. A slice turns green when it has at least five advertisements and at least one second of dwell (both configurable in Setup; those defaults are what the 1:12 AM session stored). A cue beep marks a completed slice, then the operator turns to the next. The spin starts only when the operator starts it — it does not auto-start after calibration. Page layout work around `2317` placed the Start/Stop/Redo/Accept controls directly under the compass, with the ring itself on the compass.

### The confusing pace dot

**Problem.** A moving pace mark on the compass was easy to mistake for a direction reading or a required target. **Cause.** An optional timed “keep turning” cue was visible by default. **Fix / status.** The timed pace marker is off by default. A Setup checkbox can turn it back on. The data-driven green slices are the primary cue.

### Android scan limits (5 starts / 30 s, 30-minute opportunistic)

**Problem.** Scans died or went quiet after repeated restarts, or after a long run. **Cause.** Android allows at most five unfiltered `startScan` calls in 30 seconds (`SCAN_FAILED_SCANNING_TOO_FREQUENTLY`). Unfiltered scans can also be demoted to opportunistic after about 30 minutes. **Fix / status.** `ScanStartLimiter` caps restarts at four per 30 seconds with backoff. The scanner refreshes at 25 minutes, before the 30-minute window, and restarts after 8 seconds of silence. Unit tests cover the limiter. Shipped in 0.2.1 and still in this snapshot.

### Page advertisement rate versus the native log

**Problem.** The collector page often saw a thin stream of target advertisements, on the order of **0.4 per second**, which is barely enough to fill spin slices. **Cause.** Early collection used a browser Web Bluetooth path that delivered a much lower advertisement rate than a native Android scan. Even after the page began ingesting native advertisements, the chosen target can still appear only a few times per second, depending on the broadcaster and the filter. **Fix / status.** The app records a native scan into the session and forwards advertisements to the page. In the 1:12 AM session, records are marked `source: native` and still contain only **184** target advertisements (**0.434/s**), while the same file has **7,953** scan records for all nearby devices (~18.8/s). Three uploaded native-app sessions show about **0.6–0.7** target advertisements per second. The native log is the more complete record and should be the training source when it is present. Getting that log uploaded reliably is the next item.

### Microphone and camera added late

**Problem.** Early sessions had no field audio or photos, even though spoken commentary and a picture of the setup are useful for later training and review. **Cause.** Version 0.1.0 and page `2338` (`nomic` backup) shipped without that capture path. **Fix / status.** The app later added a 16 kHz mono PCM WAV and on-demand JPEGs, and the page gained the matching controls after `2338`. Those captures only help if the native session is actually closed and uploaded.

### Stop / Upload failing, and lost sessions

**Problem.** After a long walk, Stop and Upload on the page did not save the session. Reloading the page and installing an update were used as rescues; some walks never arrived on the server. **Cause.** The page's Stop/Upload path did not reliably call the app's close-and-upload, and a session held only in the page can disappear on reload. Native recordings live in app-private storage, but they still have to be closed and sent. Large native sessions also failed in transit (next item). **Fix / status.** Page `0048` exposes Upload at the top and asks the app to save. App 0.2.2 uploads leftover unsent sessions on start, repairs an audio file that was not closed cleanly when it can, and adds a native Stop & Upload control. 0.2.3 adds a saved-session list and the streaming upload described below. A 10-minute walk from earlier in the night of 1 December 2026 still never appeared on the server. Treat leftover-session rescue as improved but not yet proven for every case.

### Native session lost on rotation — root cause and 0.2.3 fix

**Problem.** Starting or rotating a page session, or tapping Stop & Upload, could abandon a native recording. The 1:12 AM session's uploaded audio is an empty 44-byte WAV; a longer native recording from that stretch did not arrive. **Cause.** This first looked like a hand-off bug in session rotation. The root cause found in the 0.2.3 work is more specific: `SessionUploader` loaded the whole session into memory with `readBytes()` and could run out of memory on a large recording, and the upload server rejected bodies above an **80 MB** cap. Either failure could look like a lost rotation. **Fix / status.** This snapshot streams the multipart body from disk (64 KiB chunks, fixed-length streaming mode), retries a send when the response is not HTTP 200, and **never deletes** a session folder after an attempt. The standalone server's cap is **512 MB**. `SessionRotate` still serializes close → upload-if-content → start, and leftover sessions can be sent on launch. Verify a full field round-trip (records, audio, and photos) before treating the bug as closed.

### Install-over versus uninstall, and `versionCode`

**Problem.** An update that required uninstalling the app would delete walks still stored on the phone. **Cause.** Android will not install over an existing app unless the new APK is signed with the same key and has a higher `versionCode`. A lower or equal `versionCode`, or a different signature, leads to an uninstall/reinstall path. Uninstall wipes app-private session files. **Fix / status.** Keep one private keystore, increment `versionCode` on every build you want to install over the previous one (`0.1.0`=1 … `0.2.3`=5 in this line), and never uninstall to “make the update work” if unsent sessions matter. This repository does **not** include a keystore. Generate your own, and keep it out of git. Debug builds here use the default Android debug keystore.

### Sweep line freeze and adjust

**Problem.** A live sweep line that kept moving after the turn was hard to trust, and there was no way to fine-tune the peak before accepting it. **Cause.** The first sweep UI did not freeze the line at the end of the spin or offer an adjust step. **Fix / status.** When the sweep ends, the line freezes. The operator can nudge it (the 1:12 AM session stored an original peak of 17.9° and an adjusted peak of 3.9°) and then Accept. The original, adjusted, and accepted bearings are written to the session.

### The model leaning toward “ahead,” and weakness at distance

**Problem.** Live guesses are often “ahead,” and they are less reliable once the target is no longer at close-up RSSI. **Cause.** Small data, a single antenna, body shadowing, and a class balance that still favors `ahead` in the field. On the 1:12 AM session the model was correct on all 10 close-up calibration touches at about −44 dBm, then only 2 of 5 taps at about −70 to −80 dBm, and 70.4% of all live predictions were `ahead`. **Fix / status.** Open, and exactly what the flywheel is for: more labeled distance and direction examples, not just another architecture change. No retrain was run on the 1:12 AM session in this snapshot.

## Limitations

- Not validated; not for operational or safety-critical use.
- One target type has been used in the field work so far: a BLE heart-rate broadcaster. One kind of Android receiver has carried the collector. Other devices and distances are future work.
- A single phone antenna is a weak direction sensor. Body shadowing and phone orientation dominate; RSSI alone is not a bearing.
- The live model leans toward `ahead` and is weaker at a distance than up close.
- Training sets are still small. Holdout gains are real but modest (for example 0.401 vs 0.371 on one honest holdout).
- GPS-derived direction labels were tried and rejected; do not revive that labeling method without a new design.
- Native recordings can still fail to arrive if an upload is not verified. Uploaded audio may be empty even when the operator recorded. The 0.2.3 streaming fix should be confirmed in the field.
- The page's view of the target can be much thinner than the unfiltered native scan of all nearby devices.
- The Android app is the only native host so far. An iPhone build is a goal, not a deliverable in this draft.
- Location, audio, and photos are sensitive. This repository ships no session data. If you collect your own, treat it as private.

## Repository layout

```
android/     Android app (Gradle, Kotlin, unit tests), application id org.bledf.app
www/         Collector page, predictor, sweep UI, vendored ONNX Runtime Web
server/      Standalone upload-and-static server (stdlib only) and tests
training/    Training library, run_train / train_30hz, and checks
data/        Empty placeholder (.gitkeep). Session recordings are not shipped.
```

Session recordings, WAV files, photos, APKs, keystores, Gradle and `node_modules` caches, and model weights are intentionally absent. One-off training scripts that named real session identifiers are also omitted.

## Data format

Each uploaded session is a directory named after `session_id`:

```
data/<session_id>/
  metadata.json
  records.jsonl
  <session_id>.wav
  photo-....jpg          # optional
```

The multipart form always sends `session_id`, `metadata`, `records`, and `audio`. Photos use fields named `photo__<filename>`.

### `metadata.json`

Native app (source `native`):

```json
{
  "session_id": "s-example-001",
  "linked_session_id": null,
  "source": "native",
  "app_version": "0.2.3",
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

Page records use `timestamp` instead of `ts_wall_ms` and include `scan`, `sensor`, `geo`, `photo`, `event`, `label`, `feedback`, `prediction`, `sweep`, `sweep_pair`, and `annotation`.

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

Install-over only works when the new APK is signed with the **same** key as the app already on the device and `versionCode` is **higher**. Uninstalling deletes locally stored sessions.

## Training and exporting a model

    cd training
    pip install -r requirements.txt
    export BLE_DF_DATA_DIR=/path/to/data
    export BLE_DF_WATCH_NAME="your device name substring"
    # optional: export BLE_DF_WATCH_ID=...
    python3 run_train.py

`training/zerohero_lib/config.py` discovers session folders under `data/`, or you can copy `training/sessions.example.json` to `training/sessions.json` and assign site ids. Export an ONNX model and `model_meta.json` into `www/` for `predictor.js`. A CPU is enough for these small models.

## Tests

    cd android && ./gradlew testDebugUnitTest
    cd server && python3 -m unittest test_bledf_server.py

Additional checks in this tree:

- `training/verify_needle_geometry.py` — compass-needle geometry check.
- `training/feedback_shape_dry_run.js` — shape check for feedback records (Node).
- `training/sweep_peak_check.js` — sweep peak helper check (Node; expects `www/sweep.js`).

Session playback tests that need private recordings are not included.

## Roadmap / next iterations

- Verify a full native session round-trip (records, audio, photos) with the 0.2.3 streaming uploader and the 512 MB server cap.
- Retrain on a held-out field session once a complete recording is in hand.
- Reduce the “ahead” bias and improve distance behavior with more labeled examples, not just another architecture change.
- Collect with more than one receiver and more than one class of target, at more distances and sites.
- Carry the small model more fully onto the app, including an on-device “calibrate on this phone” fine-tune if it stays small enough.
- Explore team calibration and an ignore list for already-known devices.
- An iPhone collector remains a goal.

## License

MIT. See [LICENSE](LICENSE).

## Open choices

- **License.** MIT is proposed for this draft. It can be changed before a public release.
- **Model weights.** The live ONNX file is small (~78 KB) but is omitted here, along with training exports, so this tree does not ship a fitted model or training-run metadata. Export your own into `www/model.onnx` and `www/model_meta.json`.
- **Repository name.** A neutral name such as `ble-df-pilot` fits the framing.

## Snapshot note

Android and collector sources were copied from a read-only snapshot taken at 1:39:45 AM America/Chicago on 1 December 2026. The Android tree was at version 0.2.3 and was being edited in parallel; this package does not modify that original tree.
