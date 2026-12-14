# MESHTop Android implementation plan

## Implemented in this protocol-alpha increment
- Native Kotlin / Jetpack Compose application shell with responsive phone bottom navigation and tablet navigation rail.
- MeshCore-specific BLE candidate discovery (NUS service advertisement or `MeshCore` name prefix).
- Android GATT transport for the upstream Nordic UART service: service/characteristic discovery, notification subscription, MTU request, serialized writes and complete-frame notifications.
- Imported upstream portable C++ companion client and its direct dependencies; no ESP32/LVGL firmware is compiled.
- JNI adapter for companion lifecycle, frame exchange, periodic tick, outgoing frames, send-text operation and radio/contact/channel/conversation snapshots, including the in-memory message transcript.
- First usable MESH messaging flow: conversation list, channel transcripts, direct-message creation for chat contacts, message composition/sending, read/unread handling, timestamps and basic send status.
- Phase 4 increment 0.3.2: repeater contact detail and management actions (favorite, share, forget route, route trace, remove); direct-message no-receipt state is distinct from a send failure; channel relay evidence is exposed separately from recipient delivery.
- Host-side regression test script using the upstream fake-radio test.
- APK and AAB Gradle build variants are configured; no release APK/AAB has yet been built or signed in this environment.

## Phase 4 validation still required
1. Verify direct-message delivery receipts using two radios; confirm that a returned receipt changes the message to Delivered.
2. Confirm that a direct message with no receipt is labelled "No delivery receipt", not "Failed".
3. Test channel sends. Channel messages do not have per-recipient delivery receipts; verify only observed repeater relay evidence where available.
4. Test repeater detail, favorite/unfavorite, share contact, forget saved route, route trace, and remove contact on a real radio.
5. Receive messages while a conversation is open and while the conversation list is visible.
6. Verify unread counters, mark-read behaviour, reconnect handling and message ordering.
7. Keep protocol diagnostics free of PINs, message bodies and private keys.

## Deferred
- Persistent chat history debugging remains on the backburner; the 0.3.1 persistence implementation is not considered fully working.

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


## Local chat history (backburner)
- MESHTop 0.3.1 stores conversation metadata and message transcripts in an app-private SQLite database keyed by radio identity. The feature is not currently considered reliable and is deferred for later debugging.
- The radio remains authoritative for live delivery status and remote receipt; locally cached history is not proof of delivery.
- Channel messages do not expose a per-recipient delivery receipt. The companion can observe repeaters forwarding a channel message; that is relay evidence, not proof that a channel member received it.
