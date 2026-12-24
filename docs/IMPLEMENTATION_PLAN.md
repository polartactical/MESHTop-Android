# MeshHalla Android implementation plan (formerly MESHTop Android)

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

## Phase 4 validation status
- **Confirmed on real hardware:** BLE scanning/connection, GATT communication, companion handshake, direct messaging and channel messaging.
- **Still pending:** verify the exact direct-message delivery-receipt status transitions with two radios; verify channel relay evidence when a repeater is available; exercise repeater management and route tracing on a real network.
- Continue checking incoming messages with a conversation open and with the conversation list visible, unread counters, mark-read behaviour, reconnect handling and message ordering.
- Keep protocol diagnostics free of PINs, message bodies and private keys.

## Phase 5 — Live map and packet visualisation (0.3.3 in progress)

### Implemented in the first 0.3.3 increment
- Added MapLibre Native Android and an online vector basemap using the OpenFreeMap Fiord style.
- Replaced the MAP placeholder with a live radio map. It plots geolocated contacts and location-bearing adverts reported by the connected companion.
- Connected the upstream companion `onHeard` callback to a bounded native packet-history buffer (80 entries). The Android snapshot exposes packet type, flood/direct routing flag, hop prefixes, SNR/RSSI, packet ID, advert identity/location, channel/sender metadata and receive time. Message bodies are deliberately not copied into the map/feed packet model.
- Added a local FEED view for radio-heard packet metadata.
- Draws a packet path only when it is a flooded packet with at least two hops and every hop prefix resolves to exactly one geolocated contact. Ambiguous or incomplete paths are omitted rather than guessed.
- Kept BLE transport, companion protocol handling and messaging operations unchanged.

### 0.3.3 limitations / validation
- The map currently requires an internet connection for its basemap. Offline PMTiles support is not included in this first increment.
- Packet paths depend on the radio's receive log and known contact coordinates. A radio with no geolocated contacts can show the basemap and packet feed but no mapped route.
- The path renderer intentionally does not invent positions for unknown repeater hops. Repeater coverage and multi-hop path rendering still need real network testing.
- CoreScope has not been connected in this increment. Radio-originated data remains local; there is no upload path.
- Verify MapLibre rendering, node markers, packet feed updates and path overlays on the user's Android device. For the current workflow, the project owner compiles and tests locally; do not trigger a GitHub build for contributor PRs.

### Original Phase 5 increments (historical)
1. Validate packet metadata and path rendering with two radios; add route/trace overlays using actual companion trace results.
2. CoreScope read-only opt-in source (deferred beyond the first stable release); if resumed, radio-only mode must never contact it and radio-originated data must never be uploaded.
3. Add filters, map style controls and node selection/details.
4. Implement and test PMTiles v3 offline map packs, including attribution and storage limits.

## 0.4.0 milestone status

- PR #16: native map markers, categories, map favorites and filters verified on device.
- PR #21–23: route resolution and simulation, back/landscape and radio/message recovery; basic hardware acceptance reported, multi-hop repeater validation remains pending.
- PR #24: offline raster PMTiles importer, online/radio-only fallback and basemap selector merged. User confirmed real offline rendering.
- PR #25: independent Map Pack Creator 0.1.0 confirmed working and held stable.
- PR #26: local My Nodes watchlist and advert-quiet indicators merged; user confirmed functional acceptance. CoreScope and background notifications remain deferred.
- PR #27: manual direct/flood self adverts via the existing companion command queue; user confirmed working and merged.
- PR #28: floating right-edge map menus; no viewport resize, collapse on outside tap/Back, preserve filters and existing map actions. Merged.
- PR #29: local packet activity analytics in FEED; user reported functions working, full one-hour observation remains to be confirmed.
- PR #30: persistent app-private SQLite traffic archive; separate Live session/Saved history views, 24-hour, 7-day and 30-day windows, configurable age and row caps, confirmed clear, CSV streaming and background IO queue. Merged; sustained observation/retention acceptance pending.
- PR #31: centralized application settings (shared map options, display, manual connection confirmation, existing basemap/watch/retention preferences, diagnostics and non-destructive reset). User confirmed initial functional acceptance and merged.
- PR #32: messaging improvements; Unicode emoji picker, validated 150-byte composer, per-link drafts, delivery/relay details, copy/insert actions and explicit current-link retry. Merged; user reported most features working.
- PR #33: explicit direct-message share of the connected radio's reported location into a reviewed draft; compact advert dialog with pinned direct/flood actions. Tested and merged.
- PR #34 (0.4.0-34): named map favorite groups, existing favorites preserved, multi-group membership, local management and persistent group filters in the map overlay. Merged.
- PR #35 (0.4.0-35): verified public-key chat history, replay deduplication, persistent read/delivery/relay state, destination-scoped drafts, local clear with bounded replay suppression and isolated read-only legacy history. Partially tested on device and merged; full history stress/replay acceptance remains pending.
- PR #36 (0.4.1-36): MESH → Radio settings, separate from app preferences. Read reported RF/firmware capabilities and channel slots; explicit confirmed identity, stored position/sharing policy, clock, contact auto-add, supported path hash size, Public/hashtag join, private-channel rename and confirmed removal. Channel writes require a complete slot list and matching read-back. RF parameters are read-only for this increment; regional presets, private-key creation/import/export and other potentially disruptive changes are deferred until hardware validation.
- PR #37 (0.4.1-37): radio settings inline editors, prefilled text fields and selection inputs with an independent Save button beneath each field/group. Normal field edits no longer require an extra edit dialog; sensitive/destructive actions retain confirmation. Scrollable layout and IME inset support; broader landscape/accessibility review remains pending.
- PR #38 (0.4.1-38): clock synchronization correction after device testing showed error 6. Firmware refuses backwards RTC writes. Read before writing, skip within a two-second tolerance or if ahead, read back after a forward attempt, display sampled time/offset, and add fake-radio coverage. No automatic retries.
- PR #39 (0.4.1-39): selected map node shows approximate horizontal LOS distance from the verified connected radio's stored coordinates, including cached targets with an explicit cached label. No phone location, terrain or packet-path inference.
- PR #40 (0.4.1-40): keyboard layout correction, one root IME inset owner and explicit activity resize instead of pan; hide global navigation/header during keyboard entry, keep conversation header and composer in the resized window, preserve draft and follow-latest behavior.
- PR #41 (0.4.1-41): compact connected Bluetooth summary in landscape/short windows with expandable connection details, quick radio settings and advert actions, and a pinned application settings cog outside the scrolling navigation rail; preserve keyboard layout and portrait behavior.
- PR #42 (0.4.1-42): first stabilization pass, remove the unfinished CHATTER/CoreScope tab; guard BLE scanner access and cleanup, correct map lifecycle duplication, harden diagnostic export and redact raw bytes/snapshot from copied STATUS reports. Static source review only; local compile and device acceptance pending.

- PR #43 (0.4.1-43): isolate each scan/GATT attempt on the main looper, bound setup and write failure recovery, stop scanning in the background, restore prior history read-only after a failed switch, and slow the idle pump. Manual reconnect only; no automatic transmissions or continuous background guarantees. Local compile and hardware acceptance pending.

- PR #44 (0.4.1-44): ordered archive IO queues survive ordinary ViewModel teardown, prioritize background chat flush, reconcile final dirty revisions without cross-radio history merging, drain traffic commands, protect newer cached observations from delayed removals. No schema changes; normal shutdown is best-effort and hardware validation remains pending.

- PR #45 (0.4.1-45): responsive navigation, compact settings access, bounded feed and analytics scrolling, keyboard-constrained composer, adaptive map overlay and accessibility labels. Added pure layout-policy test sources; local compile, device and TalkBack acceptance pending.

- PR #46 (0.4.1-46): fix the PR #45 Compose scope compile error in the compact message composer by capturing the outer measured height. Local rebuild pending; rebranding moves to #47.

- PR #47 (0.4.1-47): editable RF parameters and separate TX power, two-stage explicit confirmations, limited offline reference preset dropdown, preserved client repeat mode, and extra acknowledgment setting. No automatic RF writes, regions or firmware changes; local acceptance pending. Rebranding direction: MeshHalla with M + H mesh motif, pending final name/design approval.

- PR #48 (0.4.1-48): MeshHalla display branding, original MH mesh monogram launcher resources (adaptive and themed), About screen and bundled offline upstream attribution/license files. Keep application ID, local storage and diagnostic schema unchanged. Local installation/upgrade and launcher checks pending. Owner reported PR #47 looking good; actual frequency switching remains untested.

- PR #49 (0.4.1-49): About refinements, privacy and direct-dependency notices, signing checklist and manual-only CI. Merged; owner confirmed debug and signed release APKs worked.

- PR #50 (0.5.0-RC1, versionCode 45): first feature-frozen release candidate; optional local release signing and release notes. Merged; owner hit a Gradle 9.6/AGP 8.9.2 compatibility error before signing could run.

- PR #51 (0.5.0-RC2, versionCode 46): pin Gradle 8.11.1 for AGP 8.9.2, remove Gradle 9.4+ parallel sync setting, retain optional local signing. Create the separate clean MeshHalla repository only after the corrected candidate is merged and tested.

## First stable release — 0.5.0 target

Feature freeze. Prioritize reliable existing functions rather than introducing new functionality. PR numbers are indicative and may move when regressions are found.

| Planned PR | Scope |
| --- | --- |
| #42 | Initial stability audit, targeted low-risk fixes, remove CHATTER, release roadmap |
| #43 | GATT lifecycle, scan/connection failure recovery, reconnection and background reliability |
| #44 | Data persistence, message history/replay, retention, cache cleanup and process lifecycle |
| #45 | Portrait/landscape/tablet, keyboard and accessibility regression sweep |
| #46 | Compile fix for PR #45 compact conversation composer |
| #47 | Editable RF settings, confirmations, reference presets, extra acknowledgments |
| #48 | Approved application name, launcher icon, About section, upstream credits |
| #49 | Release documentation, privacy review, signing readiness and installation/upgrade checks |
| #50 | 0.5.0-RC1 candidate and optional local signing |
| #51 | 0.5.0-RC2 toolchain compatibility fix and local regression validation before stable |

Before release, test direct/flood adverts, send/receive and acknowledgements on two radios, scan/disconnect/reconnect and switching radios, history/drafts/retention after app restart, online/offline/radio-only rendering, favorites and filters, long sessions, and portrait/landscape. Repeater and multi-hop claims require a real repeater or must be documented as not fully hardware-validated. Do not describe a radio acceptance as a remote delivery receipt. Keep Map Pack Creator 0.1.0 unchanged. Release signing is owner-controlled.

## Deferred beyond first stable release

- Separate portable Windows companion client, after Android stability and release acceptance.
- CoreScope backend and CHATTER UI (no active integration).
- All geofence types and related alerts, including those based on periodic adverts.
- New background notifications or continuous tracking.
- Attachments/binary messages, advanced radio configuration beyond PR #47 and live official preset synchronization, private key management.
- Encrypted chat storage, export/backup, and reviewed legacy-history migration. Old name-keyed archive remains browseable, not automatically merged.
- Additional upstream algorithms, map styles, packet animations, and major new map/analytics functions.

See [PR #42 stability audit](RELEASE_STABILITY_AUDIT.md) for reviewed risks and targeted fixes.

## Release outputs
- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Release APK: `app/build/outputs/apk/release/app-release.apk` with optional local signing, or `app-release-unsigned.apk` without it.
- Release AAB: `app/build/outputs/bundle/release/app-release.aab`

Release signing remains under the owner's control. Do not commit signing keys or passwords.


## Local chat history
- PR #35 replaces the unreliable name-keyed 0.3.1 store with a separate full-public-key SQLite archive and destination-scoped drafts. The old database is kept intact and accessible read-only. Verify radio switching, replay suppression, draft restoration and local history clearing with hardware before accepting the milestone.
- The radio remains authoritative for live delivery status and remote receipt; locally cached history is not proof of delivery.
- Channel messages do not expose a per-recipient delivery receipt. The companion can observe repeaters forwarding a channel message; that is relay evidence, not proof that a channel member received it.
