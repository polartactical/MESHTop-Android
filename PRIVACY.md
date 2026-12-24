# MeshHalla — privacy and local data

MeshHalla is an independent Android companion for a compatible MeshCore radio. This notice describes the current app's data handling, not the privacy practices of other radios or third-party services.

## Local storage and radio communication

Messages and drafts, read status, contacts and reported node locations, favorites and watches, traffic history, radio identity information, preferences and imported map packs can be stored on the device. App-private storage and Android device security protect these files from ordinary access by other apps; MeshHalla does not add encryption to its local databases. Android automatic app backup is disabled in the manifest.

Bluetooth scanning and communication are used to find and control the companion radio. On Android 11 and earlier, the location permission is required by Android for Bluetooth discovery. The app does not continuously track phone GPS. When sharing a location via a message, the app uses the connected radio's stored position, if available, and requires user action. Sending messages or adverts can transmit information over the radio network; other devices may receive or relay it depending on the protocol and configuration.

## Online and offline mapping

Online basemaps request mapping resources over the internet. Mapping providers can receive ordinary network information (such as IP address) and tile requests that reflect the area being viewed. This is not an anonymous browsing guarantee. Offline imported map packs and radio-only mode avoid online basemap requests. Imported maps retain their provider attribution. External web links are opened only when selected.

The current app source does not implement a MeshHalla cloud account, cloud synchronization or advertising/analytics collection. Radio traffic analytics are computed locally. Third-party software and map providers have their own terms and privacy practices.

## Exporting and removing data

Diagnostic reports and feed exports can include radio identifiers, reported coordinates and protocol events. Review them before copying or sharing. Exports are user-initiated; saved copies outside the app are managed separately. Local history and saved-node controls can remove the corresponding records. Android's Clear storage option removes all app-local data, including preferences and private offline map copies; it does not erase the connected radio's storage or copies exported elsewhere.

Privacy questions: use the project's GitHub issue tracker without posting private messages, precise coordinates, or unredacted diagnostics. The source repository is linked in About MeshHalla.
