# First-release stability audit — PR #42

Base: `5200228087ffdbef2f80915931d9e69d6f57f616` (PR #41 merged). Target: 0.4.1-42, versionCode 37.

Scope: static review of the Android navigation, scanner/GATT transport, ViewModel/native boundary and polling, map lifecycle, packet feed/diagnostics, archive workers and manifest/build configuration. This is an initial risk-focused audit, not a completed security audit or proof of crash-free operation. No build, tests, workflows or hardware checks were initiated by the contributor.

## Findings addressed in this PR

| Area | Source finding | Change |
| --- | --- | --- |
| Navigation | The unanswered CHATTER placeholder appeared in both nav layouts. A saved obsolete selection could leave navigation without an active destination. | Single tab/icon list; remove placeholder; normalize obsolete selection to MAP and obsolete settings-return target to STATUS. |
| BLE scan | Scanner getter ran outside error handling, scan failures were silent, and fake fallback addresses could not be resolved. An empty permission result could start scanning. | Guard scanner lookup/start and publish errors; require a complete grant, reject invalid addresses, ignore results when not scanning and prevent repeated starts. |
| GATT cleanup | If disconnect threw after permissions changed, close was skipped. | Attempt disconnect and close independently after locally detaching the GATT session. |
| Map lifecycle | Registering a lifecycle observer catches it up to the current state; manually repeating start/resume duplicated transitions. The asynchronous ready callback could publish a map after disposal. | Track start/resume transitions for balanced cleanup; remove duplicate lifecycle calls and guard late map-ready callbacks. |
| Debug export | Missing JSON numeric fields parse as NaN; Android JSONObject rejects non-finite numbers, potentially throwing when the user taps Export. Invalid reported coordinates could also be serialized. | Finite SNR or JSON null, shared coordinate validity, consistent counts, handled chooser/serialization failure. |
| Diagnostics | Copied STATUS report contained raw frame hex and raw snapshot JSON on parse failure. Parser messages can quote input. | Copy timestamps/metadata/trace and parser type, not raw payloads or snapshot JSON; retain detailed local view, disclose identifiers and coordinate contents. Clipboard exceptions produce an error message. |

Pure helper regression-test source covers finite/missing signal values, valid/rejected coordinates, and parser summaries. Tests have not been run.

## PR #43 follow-up (0.4.1-43)

Source changes address the initial GATT lifecycle findings: per-attempt generation checks, main-looper serialization, stage deadlines, explicit failure cleanup, a bounded foreground-only scan, write backpressure/deadline and read-only fallback after a failed link transition. The idle pump slows without changing the live cadence. These are source-level fixes only; two-radio switching, pairing cancellation, permissions, disconnect/reconnect, background suspension and battery profiling remain unverified on hardware. No foreground service or automatic reconnect/replay is added.

## Open stability risks / release blockers

| Priority | Review finding / uncertainty | Next |
| --- | --- | --- |
| High | GATT callbacks check the current object but check/use can race with a new connection. Pairing/service discovery/descriptor operations and immediate write rejection paths need consistent failure recovery, including permission changes. Scan callbacks are not bound to a unique scan generation. | #43 source mitigations implemented; hardware acceptance outstanding, including write failure and stale callbacks. |
| High | A failed or interrupted handshake can leave a history transition waiting for verified identity; never merge histories by name or reuse a stale send destination. | #43 restores prior history read-only on failure; #44 and hardware tests must verify switching and persistence. |
| High | Async chat/traffic writes and ViewModel teardown need a clear durability boundary. Cancellation can leave pending writes; history-store closing may wait for a DB worker. | #44 source mitigation: serial process IO queues, best-effort final revision reconciliation and cutoff-aware removal. Owner must validate ordinary restart, retention, forced termination and storage failure; no process-death guarantee. |
| Medium | The protocol pump runs regularly even when no link is ready; polling/observer work and Android background power policy are not yet characterized. | #43 reduces idle cadence and stops scanning on background; battery/CPU profiling and OS suspension acceptance remain pending. |
| Medium | Map style callbacks, listener disposal, native annotations and memory pressure across repeated map opens/rotations require real-device regression testing. | #45 layout source changes preserve the full map viewport and adapt the menu to narrow windows; owner must exercise online/offline/radio-only transitions, foreground/background and repeated navigation. |
| Medium | Diagnostic exports intentionally include identities, packet metadata and reported locations. Local raw displays can be sensitive; copied metadata is not anonymous. | #47: review privacy wording and share flows; maintain local-only radio data. |
| Release | Multi-hop repeater hardware validation and hour-long analytics/retention acceptance remain incomplete. Signing/upgrade/release configuration not verified. | Owner tests or document limitations before stable. Preserve application ID and user data. |

## PR #44 follow-up — local persistence

Source changes keep accepted archive operations ordered across ordinary ViewModel teardown, avoid closing the SQLite helper on the main thread, prioritize chat flush on background and reconcile the final dirty full-key archive. A delayed removal must not delete a newer observation. Existing schemas and profile keys are unchanged. Added source tests for FIFO draining, failure recovery, replay suppression and identity separation; they have not been executed. Process death can interrupt pending writes; node observations that have not reached SQLite are also not guaranteed durable.

## PR #45 follow-up — responsive UI

Measured-space layout policy preserves navigation and compact settings access, reduces fixed headers when the keyboard is visible, makes feed controls/analytics scroll with content, and improves menu sizing and accessible control names. These are source-level mitigations, not a verified accessibility conformance claim. Local build, device rotation, split-screen/tablet, enlarged font and TalkBack testing are still required. No renderer, protocol, archive schema or application ID changes.

## PR #47 and #48 follow-up — RF and branding

Owner reported PR #47 working at a quick glance but did not test switching frequency. Do not claim frequency-switching or reconnect/read-back validation; it remains a release acceptance item alongside repeater and multi-hop coverage. PR #48 changes display name to MeshHalla and introduces adaptive/themed icon and About/upstream notices. Application ID, namespace, databases, settings and debug export format identifier retain their earlier names. Check the launcher and signed upgrade locally. Full dependency notices and privacy/release review remain pending (#49).

## Owner acceptance checklist

- [ ] Compile locally. Confirm version 0.4.1-42 / versionCode 37.
- [ ] Check five tabs, their correct icons, app settings and Back in both orientations. Upgrade from prior build without clearing data.
- [ ] Deny Bluetooth permission, retry with permission granted, test Bluetooth off/on, scan/stop, connect and disconnect. Check the error is visible and existing message/advert functions still work.
- [ ] Open and close MAP repeatedly, switch background/foreground, rotate and switch basemaps (including imported offline packs). Check markers, filters and routes remain usable.
- [ ] Export FEED debug data with no traffic and with adverts/direct traffic; check JSON remains valid, explicit missing SNR when applicable and correct coordinates/counts. Check share cancellation.
- [ ] Copy STATUS report. Verify raw frame hex and raw JSON are absent; no credentials or message bodies should be included. Inspect the local view as needed.
- [ ] Verify direct and channel messages, composer with keyboard, favorite groups and radio settings remain functional.

Keep geofencing and CoreScope deferred. No Android, host, or GitHub build requested in this PR.
