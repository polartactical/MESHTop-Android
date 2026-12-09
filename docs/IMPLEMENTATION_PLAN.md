# MESHTop Android implementation plan

## Implemented in this protocol-alpha increment
- Native Kotlin / Jetpack Compose application shell with responsive phone bottom navigation and tablet navigation rail.
- MeshCore-specific BLE candidate discovery (NUS service advertisement or `MeshCore` name prefix).
- Android GATT transport for the upstream Nordic UART service: service/characteristic discovery, notification subscription, MTU request, serialized writes and complete-frame notifications.
- Imported upstream portable C++ companion client and its direct dependencies; no ESP32/LVGL firmware is compiled.
- JNI adapter for companion lifecycle, frame exchange, periodic tick, outgoing frames, send-text operation and radio/contact/channel/conversation snapshots, including the in-memory message transcript.
- First usable MESH messaging flow: conversation list, channel transcripts, direct-message creation for chat contacts, message composition/sending, read/unread handling, timestamps and basic send status.
- Host-side regression test script using the upstream fake-radio test.
- APK and AAB Gradle build variants are configured; no release APK/AAB has yet been built or signed in this environment.

## Next milestone: hardware messaging validation
1. Open each configured channel and confirm that the transcript is populated from the radio.
2. Open a chat-capable contact and confirm a direct conversation is created.
3. Send a short channel message and a short direct message; verify radio acceptance, send status and remote receipt.
4. Receive messages while a conversation is open and while the conversation list is visible.
5. Verify unread counters, mark-read behaviour, reconnect handling and message ordering.
6. Add instrumentation logs that never contain PINs, message bodies or private keys.

## Remaining feature work
- Extend messaging: emoji picker, attachments/binary messages, message retry, delivery details and richer contact/conversation actions.
- Extend local history storage with retention controls, export/backup and optional encrypted-at-rest storage; add settings and node watch lists.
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


## Local chat history
- MESHTop 0.3.1 stores conversation metadata and message transcripts in an app-private SQLite database keyed by radio identity. History is restored on launch and merged with the live companion transcript after reconnect.
- The radio remains authoritative for live delivery status and remote receipt; locally cached history is not proof of delivery.
