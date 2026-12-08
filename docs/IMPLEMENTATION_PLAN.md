# MESHTop Android implementation plan

## Implemented in this protocol-alpha increment
- Native Kotlin / Jetpack Compose application shell with responsive phone bottom navigation and tablet navigation rail.
- MeshCore-specific BLE candidate discovery (NUS service advertisement or `MeshCore` name prefix).
- Android GATT transport for the upstream Nordic UART service: service/characteristic discovery, notification subscription, MTU request, serialized writes and complete-frame notifications.
- Imported upstream portable C++ companion client and its direct dependencies; no ESP32/LVGL firmware is compiled.
- JNI adapter for companion lifecycle, frame exchange, periodic tick, outgoing frames, send-text operation and radio/contact/channel/conversation snapshots.
- Host-side regression test script using the upstream fake-radio test.
- APK and AAB Gradle build variants are configured; no release APK/AAB has yet been built or signed in this environment.

## Next milestone: hardware protocol validation
1. Test scan and GATT service discovery on the target MeshCore Companion Radio.
2. Verify Android system pairing/passkey behavior with the radio's configured BLE PIN.
3. Confirm that descriptor subscription succeeds and the radio's device-query/app-start/contact-sync handshake reaches `R_READY`.
4. Compare Android BLE frames with the upstream simulator's expected complete-frame behavior.
5. Test contacts, channel slots, incoming/outgoing DMs, channel messages, acknowledgements and reconnect handling.
6. Add instrumentation logs that never contain PINs, message bodies or private keys.

## Remaining feature work
- Complete MESH UI: conversation transcript, compose/send, message status, channels, emoji, contact details, repeater operations and radio configuration.
- Add persistence (Room) for local chat history, settings and node watch lists.
- Port upstream model algorithms for feed, node/route mapping, alerts and My Nodes.
- Implement CoreScope read-only API/WebSocket integration and privacy tests. Radio-only mode must not contact CoreScope; radio-originated data must never be sent to CoreScope.
- Implement MapLibre presentation, packet streak overlays, day/night styles and verified PMTiles v3 offline support.
- Implement settings, diagnostics, notifications and carefully scoped background operation.
- Phone/tablet layout, accessibility, battery/performance, and Android version testing.

## Release outputs
- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Release APK: `app/build/outputs/apk/release/app-release.apk`
- Release AAB: `app/build/outputs/bundle/release/app-release.aab`

Release signing remains under the owner's control. Do not commit signing keys or passwords.
