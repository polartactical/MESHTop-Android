# MESHTop Android – BLE / protocol diagnostics

This build adds a text-only diagnostics view under the **STATUS** tab. It is intended to identify whether a radio connection stops at Android BLE, Nordic UART notifications, or the MeshCore Companion protocol.

## Test procedure

1. Install the new debug APK.
2. Open **MESH**, scan, and connect to the MeshCore radio. Complete Android Bluetooth pairing if prompted.
3. Leave the app connected for 10–15 seconds so the companion handshake and initial synchronization can run.
4. Open **STATUS**.
5. Review the connection, GATT services, protocol state, counters, and last-frame activity.
6. Tap **Copy diagnostic report** and paste the text into the development conversation. No screenshot or attachment is needed.

## Reading the results

- **Service discovery = Completed, MeshCore NUS found = Yes**: Android found the expected Nordic UART service and both characteristics.
- **Local notifications = Enabled locally** and **CCCD = Enabled (write confirmed)**: Android enabled notifications on the TX characteristic and the descriptor write completed successfully.
- **Notifications received > 0**: the radio has sent data over the NUS TX characteristic. The last RX timestamp and first 32 bytes are shown.
- **Frames queued for write / Writes confirmed**: companion protocol requests are being handed to Android GATT and the write callbacks are completing.
- **Protocol state = Syncing**: BLE has delivered data to the protocol client, but initial radio synchronization has not completed.
- **Protocol state = Connected**: the upstream Companion client has reached its ready state. Contacts and channels should then populate if the radio returns those records.
- **RX remains 0**: investigate the notification subscription, radio firmware behavior, or whether the radio sends a response after the initial request.
- **Write errors > 0**: inspect the last event and GATT status. The app now chooses `WRITE` with response when supported, otherwise `WRITE_NO_RESPONSE`, based on the RX characteristic properties.

## Privacy

The diagnostic report includes the Bluetooth device name/address, protocol counters, and a short hexadecimal preview of the most recent BLE frames. Review it before sharing. It does not intentionally include the full message transcript.

## Build status

The source changes have not been compiled with Android Gradle Plugin in this environment because Android SDK / Gradle are not installed here. Build and install the debug variant in Android Studio before field testing.
