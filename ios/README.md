# ios

SwiftUI app (iOS 17+, no third-party libraries).

## Why the iOS app does not read SMS

iOS gives third-party apps **no API to read SMS or iMessage**. So this app does two realistic things instead:

1. **Viewer** – lists the messages the website has (synced from an Android phone or from Shortcuts),
   with search and pull to refresh.
2. **Shortcuts forwarder** – the app adds a Shortcuts action, **Forward SMS to SMS Tend**
   (`ForwardSmsIntent`), that uploads one message. A personal automation can run it for every
   incoming message:
   1. Open **Shortcuts → Automation → New Automation → Message**.
   2. Choose "Sender" / "Message Contains" as needed, select **Run Immediately**.
   3. Add the action **Forward SMS to SMS Tend**: set *Sender* to the *Shortcut Input → Sender*
      and *Message* to *Shortcut Input → Content*.

   (Without the app you can do the same with the built-in **Get Contents of URL** action:
   `POST` JSON to `/api/messages` with the `Authorization: Bearer <token>` header.)

## Build and run

Needs Xcode 16 or newer.

```bash
cd ios
open SmsTend.xcodeproj
```

Choose a simulator and press Run. To run on an iPhone, pick your team under
*Signing & Capabilities* and change the bundle id `com.example.smstend`.

Command-line build check (simulator, no signing):

```bash
xcodebuild -project SmsTend.xcodeproj -scheme SmsTend -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
```

In the app, tap the gear and set the website URL (`http://localhost:8120` in the simulator,
`http://<computer LAN IP>:8120` or `http://<name>.local:8120` on a device) and the device token (`SMS_TEND_DEVICE_TOKEN` from `website/.env`).

## Files

- `SmsTend/SmsTendApp.swift`, `ContentView.swift`, `SettingsView.swift` – UI
- `SmsTend/SyncAPI.swift` – `GET` / `POST /api/messages`
- `SmsTend/ForwardSmsIntent.swift` – Shortcuts action (App Intents)
- `SmsTend-Info.plist` – `NSAllowsLocalNetworking` so plain `http` works on the LAN in development
