# android

Kotlin Android app that reads SMS and uploads them to the website. Its only library is Google Play Billing (SMS Tend Pro).

- **Package**: release builds are `com.smstend.app` (registered on Google Play); debug builds keep `com.example.smstend`,
  so a development install keeps its role and settings. Version: CalVer `2026.11.28` / `26112802` in `app/build.gradle.kts`.
- **Google Play**: listing, graphics, screenshots, policy answers and the blocker list are in [`marketing/`](marketing/README.md).
- **SMS Tend Pro** (US$1.99/month, 7-day trial, `Pro.kt`): live sync, website replies, website reads on the phone and
  names to contacts. Free: the SMS app, Sync all SMS, new SMS forwarded. Debug builds count as Pro.
- **Default SMS app first** (Google Play's SMS policy): the app asks for the SMS role before any SMS use; the role brings
  the SMS permissions. Without it the app does not read, send or forward SMS.

The UI follows ADB Ease (`~/github/adb-ease`): midnight surfaces (`#0A0F1D`, cards `#161E31` with a thin `#24324F`
line), a mint accent (`#34D399`), large headers, 24dp rounded cards, 48dp touch targets and a bottom pill navigation
with a light haptic tick. Everything is built in code from the helpers in `Ui.kt`; the theme is
`res/values/theme.xml` and the adaptive icon `res/mipmap-anydpi-v26/ic_launcher.xml`.

- **Messages**: your conversations on this phone (unread bold with a mint count), search, *New message to …* when you
  type a number. Tap one for the conversation: bubbles (received on a card, sent in mint) and a reply box.
  - **Unread**, like the website: *All* / *Unread* chips (the choice is remembered). With *Unread* on, a conversation
    you have just read stays a second, fades, then its card closes. *Mark all read* (after a confirmation) and a long
    press on a conversation (*Mark as read* / *Mark as unread*, which marks its newest received SMS) change the phone's
    READ flags; live sync then updates the website. Changing read state needs SMS Tend to be the default SMS app.
  - **In the text** (`Finds.kt` finds, `Links.kt` acts; `./gradlew :app:testDebugUnitTest` checks the rules):
    verification codes copy on tap, and their notification has *Copy 123456*; links show the domain, the full address
    and a scam warning before *Open* / *Copy* / *Share*; phone numbers (with 转 / ext.) *Call* / *Send message* /
    *Add to contacts*; dates *Add to calendar*; tracking numbers and email addresses. Lists tint links blue.
- **Sync**: website URL and token, *Sync all SMS*, the *Live sync* and *Send website replies* switches.
- **Phone**: default SMS app (make default / switch back), permissions, the device name the website sees.

- `minSdk 26`, `targetSdk / compileSdk 36`, AGP 8.9, Kotlin 2.1, Gradle 8.12 (wrapper included)
- Permissions: `READ_SMS`, `RECEIVE_SMS`, `SEND_SMS`, `READ_CONTACTS` (optional: contact names), `RECEIVE_MMS` /
  `RECEIVE_WAP_PUSH` (default SMS app), `INTERNET`, `ACCESS_NETWORK_STATE`, `RECEIVE_BOOT_COMPLETED`, foreground service
  (`remoteMessaging`), notifications

## Build and install

Needs JDK 17+ and the Android SDK (`ANDROID_HOME` or `local.properties` with `sdk.dir`).

```bash
cd android
./gradlew assembleDebug                 # app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug                  # install on a connected device / emulator
```

Or open the `android` folder in Android Studio.

## Use

1. Start the website (`cd ../website && make dev`, or `make dev-lan` for a real phone).
2. On the **Sync** tab, sign in with the website address and the admin email and password (or tap *Use a sync token
   instead* and paste `SMS_TEND_DEVICE_TOKEN` from `website/.env`):
   - emulator: `http://10.0.2.2:8120` (the default)
   - real phone on the same Wi-Fi: `http://<computer LAN IP>:8120`
3. Allow the SMS permissions, tap **Sync all SMS**.
4. New SMS are stored, notified and forwarded by `SmsDeliverReceiver` (SMS Tend must be the default SMS app).
5. **Live sync** (on by default): `SyncService` runs as a foreground service (a quiet notification shows it) and
   watches the phone's SMS store. When you read, receive or send an SMS on the phone, it compares the newest 300
   messages with what it uploaded last and sends only what changed, within a few seconds. `ReadSyncJob` does the same
   every 15 minutes as a fallback and restarts the service if Android stopped it; `BootReceiver` starts both after a
   reboot or an app update.
6. **Names from the website** ("Add to contacts" on the Messages page): about every 15 seconds the service fetches
   names saved or removed on the website (`/api/phone/contacts`) and writes them to the address book as phone-only
   contacts with the note "Added by SMS Tend". A number that already has a contact on the phone is left alone
   (reported as `exists`); renaming or removing a name changes or deletes only contacts SMS Tend created (their ids are
   kept in the app's preferences). Each result is reported back and shown on the website. Needs `WRITE_CONTACTS`
   (asked together with the contacts permission; `make dev-android` grants it).
7. **Send replies written on the website**: the same service asks the website every 5 seconds for queued replies,
   sends them with this phone's SIM (long texts are split into parts) and reports the result.
8. **Default SMS app** (Phone tab → *Make default SMS app*, or the card on Messages; Android asks you to confirm).
   SMS Tend then stores each new SMS itself (`SmsDeliverReceiver`), shows a notification, and writes the SMS it sends
   to the phone's SMS store. What you read or mark unread on the website is applied to the phone within about 15
   seconds. The Messages tab is its inbox; the conversation screen (`ThreadActivity`) also opens for `sms:` links.
   Opening a conversation marks it read.
   - **Picture and group messages (MMS)** are downloaded, stored, shown and pictures can be sent (`MmsStore.kt`). They
     need mobile data and the carrier's MMS settings; sending on a real SIM is not yet verified with every carrier.
   - **Switch back**: Phone tab → *Switch back…* opens Android's default apps settings; choose your usual messaging app
     (for example Google Messages). Messages SMS Tend stored stay in the phone's SMS store, so that app shows them.

```bash
adb shell cmd role get-role-holders android.app.role.SMS                       # who is the default now
adb shell cmd role add-role-holder android.app.role.SMS com.google.android.apps.messaging 0   # back to Google Messages
```

Test an incoming SMS on the emulator:

```bash
adb emu sms send 5550100 "hello from the emulator"
```

## Code

`app/src/main/java/com/example/smstend/`

- `MainActivity.kt` – the app: Messages, Sync and Phone tabs; permission request
- `ThreadActivity.kt` – one conversation and its reply box
- `Ui.kt` – colors and building blocks (card, button, input, header, section, pill, system bar insets)
- `SmsReader.kt` – reads the SMS content provider (received and sent; each message carries the `READ` flag)
- `SmsStore.kt` – writes to the SMS store (default SMS app only): received and sent SMS, read flags; conversation lists
- `ReadSync.kt` – uploads what changed (reads, new and sent messages); applies website reads to the phone
- `SyncService.kt` – live sync and website replies; `ReadSyncJob.kt` – 15-minute fallback; `BootReceiver.kt`
- `SmsSender.kt` – sends an SMS, stores it, reports website replies (`/api/outbox/claim`, `/api/outbox/{id}/result`)
- `SmsDeliverReceiver.kt` – default SMS app: stores, notifies and forwards (`SMS_DELIVER`); `MmsReceiver` / `MmsStore.kt` (picture and group messages)
- `HeadlessSmsSendService.kt` – "respond via message" from the call screen; `Notifier.kt` – notifications
- `ContactNames.kt` – contact name for a number (only with `READ_CONTACTS`; falls back to matching the last digits, since
  Android's lookup misses short numbers written two ways, e.g. `10086910` and `+8610086910`)
- `PhoneContacts.kt` – writes names saved on the website into the address book (`WRITE_CONTACTS`)
- `SyncClient.kt` – `POST /api/messages`, `/api/outbox/...`, `/api/phone/read-marks`
- `SyncSettings.kt` – URL / token in SharedPreferences

## Notes

- Google Play only allows `READ_SMS` / `RECEIVE_SMS` for apps that qualify under its SMS
  permission policy (for example the default SMS app). Sideloading for personal use is fine.
- `android:usesCleartextTraffic="true"` is for plain `http` on a LAN during development;
  use HTTPS and remove it for real use.
