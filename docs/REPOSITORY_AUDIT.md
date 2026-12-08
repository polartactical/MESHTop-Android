# MESHTop upstream source audit

## Source snapshot
- Repository: https://github.com/HamRadioDude/MESHTop
- Input: user-uploaded `MESHTop-main.zip`
- Snapshot has no `.git` metadata, so its commit SHA cannot be established from the archive.
- The S3 PlatformIO target defines `SCOPETHING_VERSION="3.1.50"`; the P4 targets define `4.0.1`.
- Upstream project licence: MIT. See `LICENSE` and `CREDITS-UPSTREAM.md`.

## Confirmed architecture and features
The upstream README documents MESHtop as a MeshCore desk screen with a live packet map, offline maps, FEED, CHATTER, MY NODES, MESH messaging/administration, STATUS, data-source selection, browser settings and local logging.

The source tree confirms these boundaries:
- `src/core/companion.cpp` and `.h`: portable C++ MeshCore companion-radio protocol client.
- `src/core/model.cpp` and `.h`: portable network model, nodes, routes, feed, channels, alerts and watched nodes.
- `src/ui`: LVGL screens and presentation code; not used in Android.
- `src/device`: ESP32 platform implementation, including NimBLE BLE radio.
- `linux/radio_ble.cpp`: Linux/BlueZ implementation of the same Nordic UART BLE transport.
- `linux/ble_linux.cpp`: radio link event and queue boundary.
- `sim/test_radio.cpp`: upstream fake-radio tests exercising the actual companion protocol client.

## Confirmed MeshCore BLE transport
The upstream ESP32 and Linux implementations agree on the Nordic UART Service:

| Purpose | UUID |
|---|---|
| NUS service | `6E400001-B5A3-F393-E0A9-E50E24DCCA9E` |
| Radio write characteristic (NUS RX) | `6E400002-B5A3-F393-E0A9-E50E24DCCA9E` |
| Radio notify characteristic (NUS TX) | `6E400003-B5A3-F393-E0A9-E50E24DCCA9E` |

The BLE transport carries one complete companion frame per GATT write and one complete frame per notification; this is not the serial `<...>` framing. The upstream ESP32 code uses a 512-byte MTU request, secure bonding/MITM, and default PIN `123456`. The Android implementation uses Android's public GATT and system bonding flow; actual PIN entry and bond behavior must be verified with real companion hardware and Android versions.

The upstream scan logic accepts an advertisement containing the NUS service UUID or a device name beginning with `MeshCore`. The Android scanner follows that rule.

## Reused portable protocol code
Imported verbatim from `src/core`:
- `companion.cpp`, `companion.h`
- `pstr.h`
- `textfix.h`, `emoji_ranges.h`
- `aes128.h`, `sha256.h`

`PStr` and `ExtAlloc` require `st::extMalloc` / `st::extFree`; Android supplies those using the native heap. No LVGL, Arduino, FreeRTOS, ESP-IDF, NimBLE or board-display code is compiled into the Android native library.

The JNI bridge owns one `st::Companion`, forwards complete BLE notification frames to `Companion::frame`, calls `connected`, `disconnected` and `tick`, and drains protocol frames into the BLE write queue. It currently exposes a read-only snapshot of radio state, contacts, channels and conversation summaries, plus the upstream `sendText` operation.

## Validation performed
- Compiled upstream `companion.cpp` with the host C++ compiler (C++17): passed; upstream aggregate-initializer warnings remain.
- Compiled `native_bridge.cpp` against the installed host JNI headers: passed.
- Built and ran the upstream `sim/test_radio.cpp` against the imported `companion.cpp`: **RADIO TESTS OK**. This verifies the upstream protocol logic's channel-sync and duplicate-channel regression tests, not a real BLE link.

## Remaining audit/integration work
- The archive has no Git metadata; record the upstream commit when a Git checkout is available.
- Port `model.cpp` and its tests into an Android-friendly model module.
- Audit CoreScope API/WebSocket handling and preserve the upstream privacy invariant: radio-originated data must never be uploaded to CoreScope; CoreScope remains read-only.
- Audit `tiles.cpp` and the PMTiles v3 map-pack maker before choosing Android PMTiles rendering. Keep OSM attribution and provider tile-use policies.
- Review the upstream CREDITS inventory before adding map, emoji or other assets. The imported protocol subset is MIT project code; the Noto emoji artwork/font has separate OFL terms and is not imported as binary artwork.

## Android-specific caveats
- Android 12+ requires runtime `BLUETOOTH_SCAN` and `BLUETOOTH_CONNECT` permissions. Android 10/11 scanning requires location permission.
- Android controls BLE bonding UI. The app does not use hidden APIs to inject a fixed pairing PIN; the passkey prompt must be tested against the supported MeshCore Companion Radio firmware.
- BLE connections can be suspended or terminated by Android background and power-management policy. Persistent/background radio operation is a later lifecycle milestone, not yet claimed as implemented.
