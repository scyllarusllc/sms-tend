# SMS and Call Log permissions declaration (Play Console → App content → Sensitive permissions)

Policy: <https://support.google.com/googleplay/android-developer/answer/10208820> (checked 2026-11-27).

## What applies to SMS Tend

- Permissions in the merged manifest: `READ_SMS`, `RECEIVE_SMS`, `SEND_SMS`, `RECEIVE_MMS`, `RECEIVE_WAP_PUSH`. No Call Log permissions.
- **Core functionality to declare: Default SMS handler.** SMS Tend implements every part of the role: `SMS_DELIVER` (stores and
  notifies), `WAP_PUSH_DELIVER` (MMS: notification only, not supported yet), `RESPOND_VIA_MESSAGE`, and a compose screen for
  `sms:` / `smsto:` links.
- The "cross-device synchronization" exception does **not** apply: it is only for APKs published before 1 January 2019.

## Policy requirements and the current code (blocker)

| Requirement | Current app | Needed for Play |
|---|---|---|
| Become the default SMS handler **before** asking for SMS permissions | Asks for SMS permissions on first launch, before the role | Ask for the role first (`RoleManager.ROLE_SMS`); once granted, Android gives the SMS permissions with it |
| Stop using SMS permissions when no longer default | "Sync all", live sync and `SmsReceiver` keep working without the role | Without the role: no SMS reading, sending or forwarding; show only "Make SMS Tend your default SMS app" |
| Only use the data for the declared core functionality | Uploads only to the user's own website, which is the app's purpose | Keep; say so in the declaration and privacy policy |

## Declaration text (draft)

> SMS Tend is a default SMS app. It stores incoming SMS, shows notifications, lets the user read and reply in its own
> conversation screens, and keeps a website that the user hosts themselves in sync, so the user can read and answer the same
> messages from a computer. Messages are sent only to the address the user enters in the app. The app asks to become the
> default SMS app before it uses any SMS permission and stops using them when the user chooses another SMS app.

## Prominent disclosure (in the app since 26112802)

Before anything leaves the phone, the first Save or Sync all SMS shows "Send your messages to <host>?": what is uploaded
(numbers, text, time, read state, contact names), that it goes only to the address the user entered, that SMS Tend has
no server, ads or analytics of its own, and how to stop. "Agree and upload" stores `SyncSettings.uploadConsent`; "Not now"
uploads nothing. `SyncClient`, live sync, read sync and contact sync all refuse to run without it.

Video (if asked): first launch → role dialog → inbox → reply on the website → the phone sends it.
