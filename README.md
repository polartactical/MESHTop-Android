# Use Meshalla repo instead !!

# MeshHalla (Android)

Native Android companion client for MeshCore Companion Radio, formerly MESHTop Android and based on the user-supplied MESHTop upstream source snapshot. Current release candidate: **0.5.0-RC2** (PR #51, versionCode 46). [Release notes](docs/RELEASE_NOTES.md) · [Local release signing](docs/RELEASE_SIGNING.md).

## Branding and upgrade compatibility (0.4.1-48)

MeshHalla adopts an original MH mesh-network launcher mark with dark background, teal mesh and light monogram. Adaptive launcher resources support Android launcher masks and an Android 13+ monochrome themed icon. Application settings → About MeshHalla displays version/build details, explicit project and attribution links, and the original upstream MIT license, notice and credits packaged as offline assets. The older upstream credits describe some desktop/firmware components that are not compiled into MeshHalla. About also includes the offline privacy notice and direct Android dependency inventory. See [privacy](PRIVACY.md) and the [release checklist](docs/RELEASE_CHECKLIST.md) for remaining verification before distribution.

The repository, package/namespace and application ID (`org.meshtop.android`, debug suffix `.debug`), local database and preference names, map pack storage, protocol implementation and debug export format identifier `MESHTop-debug-export` are unchanged. Display names and suggested traffic CSV filenames use MeshHalla. Existing installations can update in place when signed with the same key; no data migration or uninstall is required. Original MESHTop upstream and Map Pack Creator remain separate.

Owner acceptance: compile locally, upgrade using the existing signing key, verify launcher name/icon in portrait/landscape, adaptive and themed icon if supported; open About, each offline notice and return using Back; inspect version, project links, map/messages/history, favorites, settings, and offline packs. The owner reported PR #47 looking good but did not test switching to another RF frequency. Actual frequency switching and read-back remain unverified. PR #48 and #49 were owner-tested; the owner confirmed that the PR #49 debug APK and signed release APK worked. PR #50 encountered an AGP/Gradle compatibility error before plugin configuration. PR #51 pins the Gradle runtime to the AGP 8.9.2 baseline and remains pending local acceptance.

## Toolchain
- Android Studio with Android SDK Platform 35
- JDK 17
- Android NDK 27.0.12077973
- CMake 3.22.1
- Android Gradle Plugin 8.9.2 with the pinned Gradle 8.11.1 wrapper and JDK 17. Do not auto-upgrade to Gradle 9.6+: AGP 8.x references a removed internal Problems API. Keep the wrapper selected in Android Studio.

## Build
Open this directory in Android Studio, allow Gradle sync, and install the requested SDK/NDK/CMake components.

```bash
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
./gradlew :app:bundleRelease
```

On Windows use `gradlew.bat` instead of `./gradlew`. The wrapper JAR and properties are included. After fetching PR #51, verify the selected runtime with `gradlew.bat --version` (Gradle 8.11.1); reload Gradle in Android Studio using the wrapper distribution and JDK 17. The first sync may download this distribution. Do not accept an incompatible automatic Gradle upgrade.

The release build must be signed by the project owner before distribution. PR #50 adds optional release signing from four MeshHalla-specific properties in the user's local Gradle home (see [setup](docs/RELEASE_SIGNING.md)). Without those properties, assembleRelease still produces an unsigned APK; incomplete or invalid signing settings fail rather than producing an unexpectedly unsigned build. Keep signing keys and credentials outside Git. PRs are source-only; builds and device acceptance belong to the owner. See the [release checklist](docs/RELEASE_CHECKLIST.md).

## MeshCore radio
The app targets MeshCore Companion Radio BLE firmware using the Nordic UART service. The UUIDs and protocol implementation are imported from the upstream project. The Android BLE layer transports complete notification/write frames to the upstream C++ `st::Companion` implementation through JNI.

The app discovers MeshCore radios, connects over Nordic UART, completes the companion handshake, and supports direct and channel messaging. The MapLibre live map displays geolocated contacts and adverts, a local packet feed, saved node locations, and complete or partial routes using only adjacent resolved hops. CoreScope and its unfinished CHATTER tab are excluded from the first stable release.

## Offline maps (0.4.0-24)

MAP → Basemap → Import PMTiles accepts local **raster PMTiles v3** archives (PNG, JPEG or WebP, 256 px tiles, up to 2 GiB per archive). This includes the PNG packs created by the original [MESHTop map pack maker](https://github.com/HamRadioDude/MESHTop/tree/main/tools/mappack). Vector PMTiles, MBTiles and simultaneous mosaicking of several packs are not included in this increment.

1. Zoom to an area in MAP and use Basemap → Copy visible-region command, or choose an area in the original PC tool. The copied command selects a bounded zoom range; it does not start a network transfer. Run it in the original repository's `tools/mappack` folder after preparing the tool; adding `--dry-run` previews the tile count.
2. Copy the resulting `.pmtiles` file to the phone; choose Import PMTiles using Android's document picker.
3. Select **Use map**. The app makes a private, persistent copy and fits to the pack's coverage. One pack is active at a time.
4. With mobile data/Wi-Fi disabled and Bluetooth left on, the local style loads without network resources. Markers, routes and labels remain independent of the basemap. Outside coverage the background is blank; no online tile requests are made in offline mode.
5. Switch to online or radio-only before deleting a pack. Deletion removes the private copy, not the original document or node/message history.

Online mapping remains available. If the online style fails or does not load within 12 seconds, radio-only mode preserves the overlay. Use Basemap to retry or select a local pack. Online style success does not guarantee every tile is cached.

## My Nodes (0.4.0-26)

MY NODES lists known contacts, heard adverts and saved locations (including nodes without GPS), with Watched, Favorites and Known filters. Tap Watch on a known node to persist its watch locally by complete public key; Unwatch only removes the local watch. Radio favorites and map favorite overrides appear in Favorites. Last heard is a locally recorded advert reception; the contact-table advert time is separate. RSSI/SNR describe the last RF hop, not necessarily a direct link to the originating node.

Choose a quiet threshold (1 minute for testing, up to one day). The in-app quiet badge counts watches without a new full-key advert during the continuous foreground listening window. Old contact data and retained packets never restart the timer. Disconnect, radio session changes, leaving the foreground and reopening the app pause/reset monitoring. Quiet does not mean proven offline. There are no background notifications, transmissions, added radio queries or internet services in this feature. Watch membership and last known activity persist locally; confirmed node removal/forget after adding a watch also removes that watch. Bulk clearing the map database does not clear explicit watches.

## Send advert (0.4.0-27)

MESH → Send advert opens a choice between **Direct advert** (direct radio range) and **Flood advert** (may be relayed by repeaters). The connected radio uses its configured identity and location-sharing settings; the app does not change those settings. Only one request can be pending, with no automatic retransmission after timeout or reconnect. The radio command response, rejection, timeout or disconnect is shown on the MESH screen; acceptance is not a delivery receipt or proof that another device heard it.

## Collapsible map controls (0.4.0-28)

The MAP screen starts with all menu panels collapsed. Three compact buttons on the right open floating **Filters**, **Map**, and **Tools** panels over the existing full-size MapLibre viewport. The same button, Close, an outside tap or Android Back collapses the panel; selecting another button switches panels. The outside tap is consumed so it does not select a marker behind the menu. Pan/zoom is available normally when closed. Panels and the edge buttons scroll in short landscape windows.

- **Filters:** nodes/other roles, repeaters, room servers, favorites only.
- **Map:** basemap/PMTiles management, labels, route visibility/categories (including debug-only demo), fit visible.
- **Tools:** search, stored-node management, expandable marker legend and map diagnostics.

Opening or closing controls does not fit the map, change zoom, reload the basemap, recreate native markers, or clear selections. Existing camera and filter behavior remains unchanged; explicit Fit, Search, style changes and new node geometry can still change the camera as before. Offline pack attribution and the simulation warning remain visible with panels closed.

## Local radio traffic analytics (0.4.0-29)

FEED → Analytics shows the retained receive log for the current or most recently disconnected Bluetooth link. Select 5 minutes, 15 minutes, 1 hour or Session. The timeline has 12 equal time bins and updates while listening. Packet-type counts, direct-routed vs flooded receptions (with/without reported hops), and RSSI/SNR min/mean/max describe the same selected interval.

Each valid native heard-packet callback has a per-link reception sequence independent of the payload hash. Repeated snapshots are not new receptions; repeated over-the-air copies are separate receptions. The native FEED and map still use the 80-record log. Analytics keeps the latest 10,000 records in process memory, on every tab. It freezes at disconnect and resets on a new link or app process restart. Sequence gaps and retention evictions are disclosed; counts are observations, not complete RF/network-wide traffic, unique messages, airtime, or deliveries. Window timestamps use the Android device wall clock. Direct routing does not prove a direct RF hop.

Export selected period (CSV) writes a user-selected Android document with the exact retained samples for the shown window. Columns: radio session, reception sequence, received epoch milliseconds, numeric packet type, route, reported flood hop count (blank for direct), RSSI dBm, and SNR dB. No names, message contents, keys, channels, coordinates or hop hashes are exported. Analytics does not transmit, poll extra radio commands, use the internet or add a database. The existing FEED debug export is unchanged.

## Persistent radio traffic history (0.4.0-30)

FEED → Analytics now has two views. **Live session** preserves the PR #29 dashboard and its 10,000-reception in-memory limit. **Saved history** reads an app-private SQLite database, including earlier Bluetooth links and app runs. Select 5 minutes, 15 minutes, 1 hour, 24 hours, 7 days or 30 days. It refreshes every 10 seconds while open (or tap Refresh now); the existing packet-type, routing and signal statistics use the same selected records as the activity graph.

Each newly seen native reception is submitted once to a bounded background IO queue, before any live-buffer eviction. A random run identifier combined with the native link number and reception sequence prevents duplicate archive rows across reconnects and process restarts. Only numeric receive metadata and this anonymous link ID are stored; no radio identity, keys, locations, names, channel names, hop hashes or message contents. History may combine different radios/frequencies; empty bins can mean disconnected, unobserved or pruned traffic rather than radio silence. No extra radio polling or internet traffic is introduced. Queue or write failures are disclosed for the current run; a sudden process kill may lose outstanding uncommitted records.

Retention defaults to 7 days; choose 1, 7 or 30 days. Reducing retention requires confirmation and removes older records immediately. The archive additionally keeps at most 50,000 receptions (oldest first eviction). Cleanup runs at startup, on writes and periodically while the app is alive; SQLite may reuse deleted pages. **Clear saved traffic history** requires confirmation and deletes preceding saved receptions without replaying buffered packets. Subsequent receptions are saved normally; current live-session stats, map nodes, watches, chat history and previously exported files are untouched. Previously collected PR #29 in-memory history cannot be restored after upgrading.

**Export saved period (CSV)** writes the exact displayed saved rows, with an anonymous archive-link column and reception sequence. Export streams to a user-selected Android document on an IO dispatcher. The live-session and debug exports remain available and unchanged in format.

## Application settings (0.4.0-31)

Open the gear in the normal app header, the Settings rail item when the header is compact/hidden, or **STATUS → Application settings** (available in all layouts). Settings is a scrollable app page; Back returns to the previous tab. Existing navigation and map overlay menus remain available.

- **Map:** select the current online/radio-only/installed offline basemap; persist node/repeater/room/favorite filters, labels, route visibility and route categories, legend expansion and map diagnostics. Changes in the map's menus update the same preferences. Menus still start collapsed; debug simulation has independent transient display options. Import/delete map packs remains in MAP.
- **Display:** compact header, optional keep-screen-awake while the app view is visible (may increase battery use), and default Live session/Saved history analytics view.
- **Radio and monitoring:** optional confirmation for manual Disconnect/Reconnect, plus the existing My Nodes quiet threshold. The actual radio configuration and explicit direct/flood advert choices are unchanged. No automatic reconnection/transmission or background service is introduced.
- **Traffic storage:** select the existing saved traffic retention of 1, 7 or 30 days; reducing it requires confirmation. Actual export/clear remains in Saved history.
- **Diagnostics:** choose whether map diagnostics are expanded in Tools and recent native events shown in STATUS. These are display-only controls; diagnostic collection and exports are unchanged.

The app preferences reuse the existing map-options file and migrate the existing label preference without resetting it. Basemap selection, watch threshold and retention are still owned by their existing settings/storage implementations. Reset app preferences needs confirmation and resets display and manual connection-confirmation options only; it does not change the selected basemap, watch threshold, retention or delete stored nodes, watchlists, messages, saved traffic or map packs.

## Messaging improvements (0.4.0-32)

MESH conversations have an integrated emoji picker, a UTF-8 byte counter for the trimmed payload, and an explicit send limit of 150 bytes matching the bundled companion client. Over-limit, malformed Unicode and embedded NUL text cannot be queued; the draft remains editable instead of silently truncating it. The radio may still reject a request. Emoji and pasted text can be inserted at the composer selection. The original per-link drafts have been replaced by persistent radio- and destination-scoped drafts in 0.4.0-35 (see below). The compact conversation layout supports landscape and the keyboard; Jump to latest is available when reading older messages.

Tap or long-press a bubble for message details, copy text or insert it into the draft. Status distinguishes queued/sending, radio accepted, direct acknowledgment, failed/uncertain, no delivery receipt and unknown status. Channel relay evidence is separate from recipient delivery. Historical status is not a guarantee that a new transmission will succeed.

A failed outgoing attempt can be explicitly retried once on the same radio link if its native attempt ID and status still match. Retry asks for confirmation, may cause a duplicate if the original was transmitted, and queues a new message, leaving the original status untouched. Missing receipts never trigger a retry. Retrying earlier-link/cached messages is intentionally not enabled; insert text into a draft, verify the current destination, and send manually if appropriate. Attempt IDs are runtime metadata only, not wire data or stored in the SQLite chat history. Persistent conversation history is implemented in PR #35 below.

## Location messages and compact advert controls (0.4.0-33)

In a direct conversation, use the location-pin button when the connected companion reports a valid self location. The preview identifies the recipient and the radio's coordinates (rounded to four decimal places). Insert appends a plain-text location line to the draft without replacing its existing contents; the regular 150-byte limit applies. Press Send separately after reviewing the text. No phone GPS, background collection, internet request, radio setting change or automatic transmission is introduced. The reported position may be configured rather than current; a disconnect, missing position or invalid coordinates disable the action. Channel conversations do not show the shortcut. Sent coordinates are ordinary message content and may be retained by local chat history and the recipient.

The MESH advert dialog has concise direct/flood explanations, with Direct, Flood and Cancel in the dialog's action area instead of its scrollable body. The radio still uses its configured identity and location-sharing settings. Confirmation is discarded when the link changes; queuing also checks the expected link/identity. No change to the advert wire command or status reporting.

## Named favorite groups (0.4.0-34)

MAP → Filters → Manage groups creates, renames, edits and deletes locally named groups. Tap a located node's marker and choose Favorite groups to assign it to one or several groups. Group membership uses the complete public key, not node name or abbreviated key. Joining any group adds the existing green favorite/star; removing group memberships or deleting a group does not remove the regular favorite star. Removing a regular favorite that belongs to groups asks for confirmation and removes its memberships as well. Groups can contain members whose coordinates are currently unavailable; edit a group to remove those members without needing a marker. Existing ungrouped and radio-inherited favorites are unchanged.

Tap group filters in the floating MAP Filters menu: selected groups are combined as a union, then intersected with node-role filters and Favorites only. Clear group filters restores the normal map view. The receiving-radio marker and packet routes remain independent; labels, search and Fit visible nodes use the filtered markers. Group selections persist with map display preferences and can also be cleared in Settings. Deleting a selected group removes its selection. Reset app preferences clears selections, not groups or memberships. Debug simulation neither uses nor changes favorite groups.

Groups and memberships are saved on-device (up to 32 groups, 4,096 memberships total) alongside the existing favorite overrides. No radio commands, internet requests, or changes to saved node coordinates, watches or chat history are introduced. Forgetting cached locations or clearing stored map nodes keeps memberships, just as it keeps regular favorites; rediscovered members retain their groups. Unreadable group data is protected from edits.

## Persistent conversation history (0.4.0-35)

MESH restores chats for the most recently verified radio when offline and switches to the new radio's archive only after its full public key is reported. A Bluetooth or node name is not an identity. During an unidentified handshake, prior chats are hidden. Direct chats use the full peer key when available; unresolved/ambiguous peers remain viewable but cannot be sent to until the destination is independently verified. Channels are scoped by slot, reported name and an opaque configuration token derived natively from the channel key with an app-private random salt. Raw channel secrets are never returned to Kotlin, logged or stored in the chat database. Renaming/reconfiguring a channel creates a separate history/draft, and old history is read-only when its destination is unavailable.

Messages are stored in an app-private SQLite database with up to 500 retained arrivals per conversation. The transcript preserves arrival order, read/unread flags, radio-accepted/acknowledged status and relay counts. Replayed nonzero-timestamp incoming messages from the same on-wire sender with identical bodies deduplicate; the protocol provides no globally unique message ID, so such identical deliberate messages in the same second cannot always be distinguished. Zero-timestamp receipts and outgoing attempts use local run/sequence identifiers instead. Native send status now follows that sequence rather than a shifting transcript index. Runtime retry IDs are not restored; a queued send recovered after a process kill is marked uncertain, not automatically retransmitted. The radio remains authoritative for live delivery evidence.

Drafts (up to 64 nonempty drafts per radio, max 4,096 UTF-16 units each) are stored with their destination and restored across app restarts and reconnections. They can be edited offline but are never automatically sent. The normal 150-byte transmit limit and current-link/destination checks still apply. If the user reaches the draft limit, another draft must be cleared before creating a new one.

Open a chat and choose its three-dot menu → Clear local history. Confirm to remove that conversation's stored messages and unread indicators; its draft and other chats remain. A bounded list of up to 2,000 content fingerprints per conversation suppresses already-seen cleared/pruned messages from the live buffer and later replays; very old or zero-timestamp replays may reappear. This never deletes radio-side queued messages or any remote transcript, and is not a forensic secure erase. New incoming messages are saved normally.

The prior name-keyed `meshtop_chat_history.db` remains unchanged. If it exists, MESH → Legacy history (read-only) browses its old named profiles and transcripts; no automatic import or send is allowed because their radio identity cannot be proven. The new `meshtop_chat_history_v2.db` uses verified identities. It remains local and unencrypted beyond Android's normal device/app-private storage protections. SQLite work runs on a bounded serialized IO path, with coalesced writes and load/save failure feedback. A failed load does not overwrite that radio's stored archive; session messages remain usable. A sudden process kill can lose outstanding uncommitted changes; allow the status to reach Local history saved before stopping the app.

## Radio settings (0.4.1-36; inline editors from 0.4.1-37)

Open **MESH → Radio settings** to view the verified connected companion's identity, firmware, battery, RF parameters and configured channel slots. Android application preferences remain in their existing Settings screen. Configurable text values are prefilled in editable inputs and supported modes use dropdown fields. Each field or position pair has its own Save button; unchanged or invalid values cannot be saved. Save writes only that setting, with the same radio identity checks and command result handling. Routine edits need no separate dialog; enabling location sharing, clearing coordinates, removing a channel, joining Public and clock sync retain confirmation. RF information remains read-only.

- Advertised name: edit the inline field, then Save (31 UTF-8 bytes maximum). No automatic advert is sent.
- Stored radio coordinates: explicitly turn advert location sharing off before editing or clearing the radio's position. Latitude/longitude are decimal degrees rounded to microdegrees. A stored position is not a phone GPS fix; Null Island (0, 0) is the protocol's empty-position sentinel. Enable sharing only in its own separate confirmation. Already shared positions may remain on other radios. No background GPS or automatic advert.
- Radio clock: check the radio against the phone, then advance it only when more than two seconds behind. Firmware [d929643](https://github.com/meshcore-dev/MeshCore/blob/d929643/examples/companion_radio/MyMesh.cpp#L1234-L1249) rejects backwards time writes with error 6. Startup and manual sync query first and read back after a forward write; a radio ahead of the phone is left unchanged. The two-second window accommodates timestamp granularity and BLE delay. The displayed time and offset are from the last actual read, not an extrapolated clock. Auto-add contacts and known path hash sizes (1–3 bytes) are editable; unrecognized modes are left untouched. Other parameter bytes are preserved when editing auto-add or advert policy.
- Channels: join Public or a normalized hashtag in a free slot, rename a private channel without changing the key, or explicitly remove a selected slot. All slots must have been read successfully; duplicate keys/names and full capacity are rejected. Raw private secrets are never copied to Android/UI/logs. Read-back checks the exact slot, name and key before marking success. Removing a channel removes its key from the radio, not its saved local chat. Private keys cannot be restored using this screen. Existing archive/drafts remain scoped to their verified channel identities.
- Radio-confirmed OK is distinguished from matching channel read-back. One settings command is allowed at a time, with current radio identity and settings rechecked before queuing. No auto-retry, and no optimistic update before OK. A timeout, unexpected response or mismatched configuration requires reconnect; if the result of a settings command is uncertain, the companion protocol pauses until a new link reads back settings. Radio writes affect the connected radio, not other radios in the mesh.
- RF frequency, bandwidth, spreading/coding rate and power are informational in this increment. Regional presets and RF edits, private channel key creation/import/export, PIN and reboot remain deferred.

### PR #36 manual validation (not run by the contributor)

1. With a connected companion, compare firmware, identity, stored position, RF and channel capacity with the radio's usual client. Disconnect/reconnect and switch to a second radio; no stale settings may be applied. Back returns to MESH.
2. Cancel name changes; apply a short UTF-8 name and reject more than 31 bytes. Reconnect to check persistence, then send a manual advert separately if desired.
3. Disable advert sharing (if enabled); change/clear benign test coordinates and check after reconnect. Verify coordinate range validation, explicit opt-in, no automatic advert, and independent direct-message location behavior.
4. Toggle auto-add and restore the original setting; test supported hash sizes and clock sync, then restore original path hash size. Check older firmware hides unsupported modes.
5. With disposable Public/hashtag test slots, join, reject duplicates, verify read-back, remove and reconnect. For private rename use a disposable channel whose key has been backed up separately; verify its key remains unchanged and old history stays separate. Never remove a private channel without its backup. Check existing messaging and map behavior.
6. Interrupt a settings write in flight and verify that uncertainty is reported, settings edits are blocked and no automatic retry occurs. Reconnect and check actual values before deciding whether to retry.
7. Check small phones/landscape: settings list and confirmation body scroll; Apply and Cancel remain reachable.

### PR #37 inline settings manual validation (not run by contributor)

1. Open MESH → Radio settings: check that advertised name, stored latitude/longitude, location policy, auto-add, supported path hash and private channel names show their current reported values in input fields. Each Save button is below its corresponding field or position pair.
2. Change name and auto-add without saving. Wait for radio polling, scroll away and back, and verify drafts remain. Save only name; confirm auto-add on the radio has not changed, then save it separately. Reconnect and verify both accepted values. Revert test settings.
3. Confirm invalid/unchanged values cannot be saved, duplicate hashtag/channel names are rejected and rejected writes retain the input. Verify one command at a time and no automatic transmission. Check sharing opt-in, coordinate clear and private removal confirmations; cancel must send no command.
4. Rotate the phone and use the software keyboard; ensure inputs and Save remain reachable by scrolling. Switch radios or reconnect before saving a draft; the new link must display its own reported values, not reuse the previous draft. RF values remain informational.

### PR #38 clock sync regression checklist (not run by contributor)

- With the phone using correct automatic date/time, reconnect and open Radio settings → Radio clock. Check the last-read time and sampled difference.
- Tap Check / sync. Clocks within two seconds should require no write; a radio more than two seconds ahead should show an explanatory result, not attempt to set it backwards. A radio more than two seconds behind should be advanced once and read back.
- If error 6 races a forward write, read the actual time once without repeating the write. Verify that the result explains any remaining offset. Do not intentionally change the radio or phone clock far ahead to test on a live mesh; the native fake-radio test source covers these cases.
- Verify ordinary adverts and messaging after sync or an ahead-clock result. A lost/malformed reply remains uncertain until reconnect.

## Selected map node distance (0.4.1-39)

Tap a node, repeater or room-server marker to see its LOS distance in the node details, expressed in metres below 1 km and kilometres otherwise. This is the approximate shortest great-circle geographic separation between the selected coordinates and the verified connected radio's stored position. It is not a measured RF range, a routed packet distance, a terrain-clearance check or a guarantee of line of sight. Cached targets are explicitly labelled; when either position is unavailable the distance is unavailable rather than guessed. The calculation is local and works with online, offline and radio-only maps. No phone GPS or radio transmissions are required.

Manual check: connect a companion with configured coordinates, tap a located marker and compare its distance with a geographic distance calculator. Check a nearby marker (metres), a more distant marker (kilometres), a cached node, a radio without coordinates, a disconnect/reconnect with another radio and offline map mode. Simulation retains its existing behavior. Pure unit test source covers coincident points, meridian separation, the antimeridian, antipodal points, invalid/unset coordinates and locale-aware units. Not built or tested by the contributor.

## Conversation keyboard layout (0.4.1-40)

The Android activity explicitly resizes for the software keyboard and uses edge-to-edge Compose insets. The main app shell reserves the IME space once, temporarily hides the global header and bottom navigation/rail while the keyboard is visible, and leaves the active page's header intact. The message composer uses the remaining height above the keyboard; only the weighted transcript shrinks. Short landscape windows constrain composer lines, and the transcript follows its newest message on resize only when already at the end. Closing the keyboard restores the usual navigation and layout. Draft validation, persistence, send and emoji behavior are unchanged.

Manual device validation (not built or tested by the contributor):
- Open a short Public conversation and a longer direct conversation, then open/close the keyboard. The conversation header should stay visible below the system status bar, the composer and byte counter should remain immediately above the keyboard, and no keyboard-sized gap or window pan should occur.
- Type multiline text, use emoji and switch keyboard layouts. Check the send button, draft and latest-message scroll behavior; deliberately browse older history and ensure keyboard resizing does not jump to the newest message.
- Repeat in landscape, with gesture and button navigation, and with the keyboard closed. The app navigation must return and Radio settings inputs should remain reachable when editing.
- Check map, feed, settings, and Back navigation after dismissing the keyboard; keep existing app chrome when it is closed.

## Compact landscape MESH and settings (0.4.1-41)

The landscape/short-window MESH screen starts with Bluetooth details collapsed when connected, showing connection state, radio identity, a Bluetooth expansion button and quick actions for Send advert and Radio settings. The full scan, stop, disconnect, reconnect, candidate list and recovery details remain available on expansion; a disconnected radio starts with these details expanded. Portrait retains the expanded default. The conversation and contact lists use the existing scrollable layout. The application settings cog is fixed at the bottom of the landscape navigation rail, independent of its scrollable tabs. The keyboard still hides global navigation while editing.

Manual device validation (not built or tested by the contributor):
- With a connected radio, rotate to landscape and open MESH: check that conversations are reachable without the expanded Bluetooth panel occupying the page, and both quick actions are reachable.
- Expand/collapse Bluetooth, scan for radios, and verify candidate selection, stop, reconnect/disconnect confirmations and automatic expansion when disconnected.
- Tap the pinned application settings cog, return using Back, then open Radio settings from MESH. Scroll the navigation rail to check all destinations, including STATUS.
- Rotate back to portrait, open a channel/direct conversation and type with the keyboard; check the PR #40 composer layout and navigation restoration.

## First-release stabilization (0.4.1-42)

The app now has five navigation destinations: MAP, FEED, MY NODES, MESH and STATUS. The unused CHATTER/CoreScope placeholder has been removed from bottom navigation and landscape rail; no real radio feature was removed. If Android restores an old CHATTER selection, the app opens MAP instead.

Bluetooth scan failures/denied permissions are reported in the connection panel instead of allowing scanner access errors to escape; cleanup attempts both disconnect and close even when Bluetooth permission is revoked. MapLibre receives a single lifecycle start/resume notification per transition and ignores a map-ready callback after disposal.

FEED debug exports preserve the schema and identifiers, but unknown/non-finite SNR is JSON null and invalid/unset positions have no coordinates. Failed export or clipboard operations report an error rather than crashing. Copied STATUS diagnostics omit raw native snapshot JSON, raw RX/TX hex and parser source text; the detailed raw view remains on the phone. Review all reports before sharing: identifiers and reported node locations may still be present.

Feature freeze: target 0.5.0 as the first stable public release. CoreScope, geofencing and other major new features are deferred. See [release stability audit](docs/RELEASE_STABILITY_AUDIT.md) and [implementation plan](docs/IMPLEMENTATION_PLAN.md) for outstanding acceptance checks. No contributor build, automated test execution or hardware validation has been performed for PR #42.

## Bluetooth lifecycle and reconnect (0.4.1-43)

Scan and connection callbacks are isolated to their original attempt. Platform GATT callbacks are dispatched to the main looper and checked against the active generation, GATT object and setup stage before updating the companion. Disconnect or replacement invalidates that attempt before closing it. New connections start cleanly; failed attempts restore available prior history read-only, not a send target.

- Low-latency scans stop automatically after 30 seconds or when the app leaves the foreground. Discovered candidates remain selectable; a new scan replaces the candidate list.
- Pairing (120 s), GATT connection (30 s), MTU negotiation (12 s), service discovery (15 s) and notification subscription (12 s) have stage timeouts. A failed operation closes the affected session and reports the reason. A subscribed but unverified/syncing companion that receives no frames for 30 seconds is disconnected; a responding long sync is not cut off merely for its duration.
- BLE writes remain serialized, with backpressure before native dequeue. A rejected, failed or unconfirmed BLE write (6 s) ends the uncertain link without replaying frames. GATT confirmation is not radio/recipient delivery confirmation. Use Reconnect explicitly and review message status before any deliberate retry.
- If no live link or connection transition remains, the protocol pump waits one second between housekeeping iterations instead of 250 ms. Live pumping remains 40 ms. There is no new foreground service, wake lock, automatic reconnect, retransmission, or guarantee of uninterrupted operation while Android suspends/kills the process.
- Raw last-frame details reset on each link; aggregate counters remain per app run. STATUS and MESH report actual transport failures. The saved previous radio is available only for reading until an identity is verified again.

Owner acceptance checks (not run):
1. Scan until the 30-second timeout, stop/restart rapidly, background/return, deny/regrant permission and turn Bluetooth off/on. Check no late scan results replace the new list.
2. Pair a radio (including cancel/retry if practical). Connect, disconnect during sync, reconnect and quickly switch between two radios; verify the displayed identity and histories never cross.
3. With each radio, send and receive direct/channel messages and direct/flood adverts. Power off the connected radio during ordinary idle listening and, if practical, during a disposable test message. Check the error, read-only history and manual reconnect; an uncertain message must not resend by itself.
4. Leave the app connected while rotating and briefly backgrounding/foregrounding and locking/unlocking the phone. Check real receive behavior and battery use; Android may suspend or terminate the connection and no always-on guarantee is claimed.
5. Verify Radio settings, map, feed, favorites and previous chat drafts still work. No build, automated tests or hardware validation performed by the contributor; pure unit test source covers generation fencing and pump/handshake policy.

## Local data durability (0.4.1-44)

- Chat history and traffic archive writes use separate process-local FIFO IO workers, not cancellable activity/ViewModel jobs. Accepted writes drain in order during normal ViewModel teardown. On backgrounding, dirty chat revisions are prioritized; teardown reconciles the latest dirty full-key archive before closing the helper.
- History that has not finished loading is merged only after a successful full-key database read; read errors never authorize replacement. Previously read messages, cleared-message suppression and drafts survive replay. Runtime send/retry identifiers are never restored.
- Saved traffic append, retention and clear operations execute in order; queue overflow and storage failures are still reported. Retention remains enforced on startup and while the app is active.
- Confirmed delayed contact removal only deletes cached observations and signal samples at or before its cutoff; a newer advert is not removed. Clearing a location cache does not remove live contacts or prevent future observations.
- No SQLite schema, application ID, map pack, or radio protocol changes. These are best-effort normal lifecycle improvements, not a promise that pending writes survive Android process termination, force-stop, power loss or storage failure.

Owner regression: upgrade without clearing app data; create and read messages and drafts; background/reopen, dismiss/relaunch, and switch between radios; clear a conversation and verify replay does not restore cleared rows; verify traffic retention/clear and cached node removal/re-advert; check favorites and offline maps. Run `ArchiveIoQueueTest` and `ConversationHistoryMergeTest` locally. No build or test run was performed for this PR.

## Responsive layout and accessibility stabilization (0.4.1-45)

- Measured window dimensions, keyboard visibility and larger text determine compact navigation/header behavior; wide windows use the rail, compact portrait retains the settings cog where space permits, and STATUS always provides a settings entry.
- FEED uses one bounded scrolling list for the summary, debug export and packets; Analytics mode controls scroll with their corresponding live/saved list. Horizontal filter rows remain reachable in narrow windows.
- Conversations prioritize the composer and explicit Send in very short keyboard-resized windows. The title/Back header returns on keyboard dismissal; the byte counter and validation detail remain scrollable in the smallest windows. Narrow or large-text headers move additional actions into the conversation menu. Existing draft, retry, receipt and send behavior is unchanged.
- Map menus remain overlays on the full-size map; a narrow expanded menu can temporarily cover the menu rail. Map rendering, native markers and offline map selection are unchanged.
- Radio settings heading and contact actions scroll/wrap in short or narrow layouts. Improved accessible names for conversation options, unread counts, map sections and contact management. Native marker interaction and screen-reader behavior still require device testing; MAP → Tools → Search nodes is an alternate list-based entry point.

Local acceptance: compile and upgrade without clearing data; try portrait, landscape, tablet/split screen, large system font/display size, Gboard or another keyboard, system Back and TalkBack. Exercise all five tabs, application/radio settings, direct/flood advert dialogs, direct/channel composing, FEED/Analytics export, map menus/filters, online/offline/radio-only maps, and favorite/watch actions. Run `ResponsiveLayoutTest` locally. No build, emulator or tests were run by the contributor.

## Responsive layout compile fix (0.4.1-46)

Capture the measured conversation height in `BoxWithConstraints` before entering the nested composer `Column`. This resolves the PR #45 Kotlin implicit-receiver compile error without changing the layout policy or message behavior. Local rebuild and device acceptance pending.

## Editable radio RF settings (0.4.1-47)

- MESH → Radio settings → RF configuration starts locked. Edit RF requires a loss-of-signal warning and affirmative confirmation. Frequency (MHz), bandwidth (kHz), spreading factor and coding rate can then be edited or populated by an offline reference preset. Preset selection itself never sends a radio command.
- Save RF parameters shows the current and proposed settings, then writes one tracked command. TX power has its own input, reported hardware limit, independent Save and confirmation. After a queued save the RF editor locks again. The status reports radio acceptance/rejection; reconnect to verify persistence. No automatic advert, reconnect, transmission retry, or region-based selection.
- The four reference presets are a deliberately limited offline list, not a live copy of the [MeshCore preset API](https://github.com/meshcore-dev/MeshCore/blob/main/docs/radio_presets.md). EU/UK values come from [MeshCore discussion #1650](https://github.com/meshcore-dev/MeshCore/discussions/1650); EU 433 is a reference from the [meshcore-open catalog](https://github.com/zjs81/meshcore-open/blob/main/lib/models/radio_settings.dart). Custom values remain available. Presets do not include power or enable client repeat.
- The [companion firmware](https://github.com/meshcore-dev/MeshCore/blob/main/examples/companion_radio/MyMesh.cpp) encodes RF frequency as kHz and bandwidth as Hz; v9+ has a client repeat flag. Preserve the reported flag, refuse parameter writes if it is missing, and leave power unchanged when changing other RF settings. Firmware and hardware limits are not regulatory limits. Configure only supported, locally permitted settings.
- Additional radio behavior: extra acknowledgments (supported firmware v7+ reporting mode 0/1), with a separate Save; preserve all other raw parameters. Existing identity, location-sharing, auto-add, path hash, clock and channel settings remain.
- RF, power and extra-ACK operations use existing full-key identity/connection checks and serialized configuration acknowledgments. No schema, hardware firmware or application ID changes. Native/Kotlin regression test sources are added, **not executed**.

Owner acceptance: test cancel at both confirmations; verify fields are locked initially and on switching or reconnecting; select a preset and confirm no write until Save; record existing setup and use only compatible permitted settings; verify accepted/rejected commands, unchanged repeat mode and power after RF edits, signed power input and firmware maximum, extra ACK without changing other fields, reconnect/readback; regression-check direct/channel messaging and map. Native test `tests/native/test_radio.cpp` and Kotlin `RadioConfigurationTest` should be run locally.

## Protocol regression test
On a host with a C++20 compiler:

```bash
./scripts/test-upstream-radio-core.sh
```

This runs the upstream fake-radio protocol regression test. It does not replace testing with a real radio and Android phone.

## Project notes
- `docs/REPOSITORY_AUDIT.md`: source findings and validation record.
- `docs/IMPLEMENTATION_PLAN.md`: current state and remaining work.
- MapLibre Native Android renders the map; OpenFreeMap Fiord is the current online style. The online style supplies its map attribution; local packs display attribution from their metadata.
- `LICENSE`: upstream MIT licence.
- `CREDITS-UPSTREAM.md`: upstream third-party credits and licence inventory.
- `UPSTREAM_NOTICES.md`: project-specific reuse notes.

## Offline map pack creator (desktop)

The independent [MESHTop Map Pack Creator](tools/map-pack-creator/README.md) selects a region and renders Android-compatible raster PMTiles from a local Protomaps map archive or an official regional archive extract. It includes a Windows setup script, a region-selection GUI, a command-line interface, and a network-free synthetic test fixture. No Android application build is required to use the creator.
