# Data safety answers (draft, from the code on 2026-11-27)

Definitions: <https://support.google.com/googleplay/android-developer/answer/10787469>.

SMS Tend's only SDK is Google Play Billing (`com.android.billingclient:billing-ktx`, for the Pro subscription). No
analytics, no ads, no advertising ID. Check Google's own disclosure for the Billing Library when filling the form:
<https://developers.google.com/android/guides/play-data-disclosure>. Purchases are handled by Google Play; the app only
reads whether the subscription is active and sends nothing about it anywhere.
It sends data only to the website address the user types into the app. That website is the user's own server, not the
developer's, but data leaves the device, so it is declared as **collected** to be safe.

| Data type (Play name) | Collected | Shared | Why | Optional |
|---|---|---|---|---|
| Messages → SMS or MMS | Yes: text, sender/recipient number, time, read flag | No | App functionality | No (the core feature) |
| Personal info → Phone number (of the people the user texts) | Yes, as part of each message | No | App functionality | No |
| Contacts | Yes: the contact name for a number, only with the contacts permission | No | App functionality | Yes |
| Device or other IDs | Yes: the device name (`Build.MANUFACTURER` + `Build.MODEL`, not an ID) is sent with messages | No | App functionality | No |

- **Processed ephemerally:** No (the website stores messages).
- **Encrypted in transit:** only if the user's website uses https. The app currently allows plain http
  (`usesCleartextTraffic="true"`), so answer **No** until release builds require https (see the blockers in `../README.md`).
- **Deletion:** the data is on the user's own server; they delete it there. The app keeps no copy beyond the phone's SMS store.
- **Account creation:** none.
