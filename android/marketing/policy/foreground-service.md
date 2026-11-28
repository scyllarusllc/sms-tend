# Foreground service declaration (Play Console → App content → Foreground service permissions)

Docs: <https://developer.android.com/develop/background-work/services/fgs/service-types>,
<https://support.google.com/googleplay/android-developer/answer/13392821> (checked 2026-11-27).

- Service: `SyncService`, `android:foregroundServiceType="remoteMessaging"`, permission `FOREGROUND_SERVICE_REMOTE_MESSAGING`.
- Why this type: it relays the user's text messages between the phone and the user's own web client (Google's own example
  for `remoteMessaging` is sending texts from a web client through the phone).

## Declaration text (draft)

> **Task:** While "Live sync" or "Send website replies" is on, SMS Tend keeps the user's website in step with the phone's
> messages: it uploads messages the user reads, receives or sends within seconds, and sends replies the user writes on the
> website with the phone's SIM, then reports the result.
> **Started by:** the user, with the "Live sync" / "Send website replies" switches on the Sync tab.
> **Noticed by:** an ongoing "Live sync" notification for as long as it runs.
> **Stopped by:** turning both switches off.
> **If deferred:** a reply written on the website would not go out, and the website would show stale read state, until the
> user opened the app again.

## Video to record (Unlisted link, no private messages)

Use the demo emulator setup in `../README.md`:
1. Sync tab: turn on Live sync and Send website replies; the notification appears.
2. Put another app in front; on the website, write a reply; the phone sends it and the website shows "Sent".
3. Turn both switches off; the notification disappears.
