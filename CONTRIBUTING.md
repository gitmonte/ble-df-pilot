# Contributing

Please open one topic per pull request and include a short description of what you changed and how you tested it.

## Tests

Android unit tests (Java 17, from `android/`):

    ./gradlew testDebugUnitTest

Upload server tests (Python 3, from `server/`):

    python3 -m unittest test_bledf_server.py

## Config

Do not commit `local.properties`, keystores, session recordings, or trained weights. Set `BLE_DF_SERVER_URL` (or `bledf.serverUrl` in `android/local.properties`) to your own collection server.
