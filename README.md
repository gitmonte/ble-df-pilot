# BLE direction finding collector

A phone-based collector for learning the direction of a nearby Bluetooth Low Energy advertiser (for example a BLE heart-rate broadcaster) from RSSI, phone motion sensors, and on-page labels.

This tree is a snapshot of the Android app, the collector page, a small upload server, and training / export scripts. The Android sources are from **1:39:45 AM America/Chicago on 1 December 2026**, already numbered **0.2.3**, and still being edited at that moment (session rotation and leftover-upload work). There was no git history on the private tree.

## Architecture

Four parts work together:

1. **Android app** (`android/`) — a foreground collector with a WebView. The WebView has no Web Bluetooth, so the app exposes a native bridge, `window.AndroidBleDf`, and pushes BLE ads, sensors, and events into the page as `window.nativeBle`, `window.nativeSensors`, and `window.nativeEvent`. In parallel it writes a native session (records, 16 kHz mono WAV, photos) to app-private storage.
2. **Collector page** (`www/`) — setup, device picker, calibration, the 12-hour spin, live guesses (`predictor.js`), and labels / feedback. It can also run in a desktop browser that supports Web Bluetooth.
3. **Upload server** (`server/bledf_server.py`) — serves the page and accepts `POST .../upload` multipart sessions.
4. **Training** (`training/`) — builds windows from uploaded sessions and exports an ONNX model plus `model_meta.json` for the in-page predictor.

Set the collection server once and reuse it everywhere:

- Environment: `BLE_DF_SERVER_URL` (example: `http://127.0.0.1:8080/ble-df-collector/`)
- Android: the same value, or `bledf.serverUrl` in `android/local.properties` (see `android/local.properties.example`). The app compiles it into `BuildConfig.BLE_DF_SERVER_URL`. The public package id is `org.bledf.app`.

## Run the server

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

The page is at `http://127.0.0.1:8080/ble-df-collector/`. Uploads are `POST /ble-df-collector/upload`.

## Build the APK

You need JDK 17 and the Android SDK (compile / target SDK 36, min SDK 31).

    cd android
    cp local.properties.example local.properties
    # set sdk.dir and bledf.serverUrl
    ./gradlew assembleDebug testDebugUnitTest

This uses the default Android debug keystore. **Do not ship the debug key.** For a release build, generate your own keystore and point a `signingConfigs.release` block at it:

    keytool -genkeypair -v -keystore release.keystore -alias bledf \
      -keyalg RSA -keysize 2048 -validity 10000

Keep the keystore and passwords out of the repository.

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

Native `type` values: `scan` (BLE advertisement), `sensor`, `geo`, `photo`, `event`.

Page records use `timestamp` instead of `ts_wall_ms` and include `scan`, `sensor`, `geo`, `photo`, `event`, `label`, `feedback`, `prediction`, `sweep`, `sweep_pair`, and `annotation`.

Clock-hour labels are the usual training target: 12/11/1 = ahead, 3/2/4 = right, 6/5/7 = behind, 9/8/10 = left.

## Training and the live predictor

    cd training
    pip install -r requirements.txt
    export BLE_DF_DATA_DIR=/path/to/data
    export BLE_DF_WATCH_NAME="your device name substring"
    python3 run_train.py

`training/zerohero_lib/config.py` discovers session folders under `data/`, or you can copy `training/sessions.example.json` to `training/sessions.json` and assign site ids. Export an ONNX model and `model_meta.json` into `www/` for `predictor.js`. Trained weights are not included in this snapshot.

## Known issues

- In earlier app versions, rotating or restarting a native session could drop the previous session (including its microphone file) before it was uploaded. **0.2.3 is meant to fix that** (`SessionRotate`, leftover-session upload on launch, a Sessions screen, and Stop & Upload). This snapshot was taken while that work was still in progress, so treat 0.2.3 as unfinished until you verify a full session round-trip yourself.
- Android 8+ allows at most five BLE scan starts in 30 seconds; unfiltered scans are demoted after about 30 minutes. The app rate-limits starts and refreshes the scan on a timer.
- The in-page model is only as good as the labels and the RSSI rate in the session you train on.

## Tests

    cd android && ./gradlew testDebugUnitTest
    cd server && python3 -m unittest test_bledf_server.py
