# SMS Tend · Google Play

Everything for the Play Store listing and review of the Android app. Play Console: Scyllarus, LLC
(developer account 7592276983468365088), app **SMS Tend: SMS on your website**, package **`com.smstend.app`**,
app id 4975784092967506088, created 2026-11-27 as a free app, English (US).

## What is here

| Path | What | In Play Console |
|---|---|---|
| `listing/en-US/`, `listing/zh-CN/` | title (≤30), short (≤80) and full (≤4000) description, release notes | Grow users → Store listings → Default store listing (en-US text **saved as draft**; add zh-CN as a translation) |
| `graphics/icon-512.png` | 512×512 icon of the version on Play now (dark bubble) | App icon (upload by hand) |
| `graphics/next/icon-512.png`, `graphics/next/icon.svg` | **Next version's icon** (mint bubble, dark tick; already in `res/drawable/ic_launcher.xml`) | Upload with the next release; then use `next/icon.svg` as the website favicon |
| `graphics/feature-graphic-1024x500.png` | feature graphic with the real inbox | Feature graphic (upload by hand) |
| `graphics/screenshots/phone/1-4*.png` | 1080×2400 phone screenshots of the release build: Messages, a conversation, Sync, Phone | Phone screenshots (upload by hand) |
| `policy/sms-permissions-declaration.md` | SMS permission declaration (default SMS handler) | App content → Sensitive permissions |
| `policy/foreground-service.md` | `remoteMessaging` declaration and the video to record | App content → Foreground service permissions |
| `policy/data-safety.md` | Data safety answers from the code | App content → Data safety |
| `policy/app-content.md` | ads, app access, rating, audience, category, in-app products | App content |
| `policy/privacy-policy.md` | privacy policy text | must be published at a public URL first |

Screenshots use only demo data: a throwaway read-only emulator (`UnitedAuthenticator_API36 -read-only`, so that AVD is
unchanged), two made-up contacts and SMS sent with `adb emu sms send`, status bar in demo mode (9:41). Never take store
screenshots on a real phone: its SMS are private.

## SMS Tend Pro (subscription)

- Product id **`pro_monthly`**, base plan **`monthly`** (auto-renewing, 1 month, **US$1.99**), offer **`trial-7d`**
  (free trial, 7 days, new customers). Code: `app/src/main/java/com/example/smstend/Pro.kt` (Play Billing 8.0.0).
- Pro: live sync, website replies, website reads applied to the phone, names added to contacts. Free: the SMS app,
  Sync all SMS, new SMS forwarded. Debug builds count as Pro.
- Created in Play Console 2026-11-27 (Monetize with Play → Products → Subscriptions), base plan and offer Active.
- Test with license testers on the internal testing track (purchases there are not charged).

## Blockers before a review submission

1. ~~Upload key and signed bundle~~ **done 2026-11-27.** Upload key `~/github/keys/SmsTend/upload-keystore.jks`
   (alias `upload`, RSA 4096, valid to 2054; password in `upload-keystore.password`, certificate `upload_certificate.pem`,
   all mode 600, outside this repository). Upload certificate SHA-256
   `EB:22:61:39:A4:3B:1B:7C:2B:D0:38:B4:B7:53:45:49:79:7A:EE:3A:C4:30:9B:A2:F4:AA:72:8A:FE:13:68:39`.
   Gradle signs release builds when `android/keystore.properties` (git-ignored; paths only) exists:
   `./gradlew :app:bundleRelease` → copy to `android/dist/sms-tend-<version>-<code>.aab`. First bundle:
   `dist/sms-tend-2026.11.27-26112701.aab` (com.smstend.app, signature verified, includes the BILLING permission).
   Use Play App Signing (Google keeps the app signing key; this is only the upload key). Back the key folder up:
   losing it means asking Google for an upload key reset.
2. ~~Upload to internal testing and create the subscription~~ **done 2026-11-27.** Bundle `26112701 (2026.11.27)`
   is in the app bundle library and in internal testing release **"2026.11.27 (26112701)"**, saved as a **draft**
   (release notes en-US and zh-CN; not rolled out, no testers chosen yet). Subscription **`pro_monthly` "SMS Tend Pro"**
   (4 benefits) with base plan **`monthly`** (auto-renewing, US$1.99, local prices for 175 countries/regions, 7-day grace
   period, automatic account hold) and offer **`trial-7d`** (7-day free trial, new customers who never had
   `pro_monthly`), both **Active**. Next: add license testers and testers, roll out the internal release, buy Pro on a test
   device (license testers are not charged) and check the Sync tab shows the price and turns Pro on.
3. ~~Privacy policy URL~~ **done 2026-11-28**: https://scyllar.us/sms-tend/privacy/ (`scyllarus` repo, pushed), entered
   in App content → Privacy policy.
4. ~~https only in release~~ **done**: release `usesCleartextTraffic=false`, debug overlay allows http; the Sync tab
   refuses non-https addresses in release. Bundle to upload: `dist/sms-tend-2026.11.28-26112802.aab` (https only, demo Pro
   unlock, upload disclosure; 26112801 is in Play and on the production draft, 26112701 allowed http).
5. **Sign in details for reviewers**: demo website **live** at https://smstend.com (server `tw1.scyllar.us`, code in
   `/root/github/sms-tend`, systemd `sms-tend` on 127.0.0.1:8120, Caddy site `smstend.com`; 79 made-up messages from
   555-01xx numbers and short codes). Login `reviewer@smstend.com`; password and device token only in
   `~/github/keys/SmsTend/demo-reviewer.env`. Reviewers cannot buy subscriptions or use trials, so a phone whose upload to
   exactly `https://smstend.com` is accepted counts as Pro (`SyncSettings.demoVerified`, reset when the address or token
   changes); self-hosted websites never unlock it. Play's dialog is filled except the password and the token placeholder.
6. ~~Foreground service video~~ **done 2026-11-28**: `video/foreground-service-demo.mp4` (emulator, demo data), Unlisted on the
   Scyllarus LLC channel: https://youtube.com/shorts/E4xXq0EGhTs, entered in the foreground service declaration.
   Production draft 26112802, 178 countries, SMS permissions declaration saved: Publishing overview shows 11 changes
   ready to send for review (managed publishing off, so approval publishes right away).
7. Play Console App content, done 2026-11-27: Ads (none), Advertising ID (no), Government (no), Financial features
   (none), Health (none), Data safety (draft: SMS or MMS required + Contacts optional, collected, not shared, encrypted
   in transit, no accounts), category Communication, contact hey@scyllar.us / https://scyllar.us.
   Done 2026-11-28: sign in details, target audience (18+), Data safety saved, content rating (IARC: Communication,
   in-app purchases; ESRB Everyone, PEGI parental guidance, USK 16+, IARC 12+). App content is all caught up.
   Still open:
   store graphics upload, SMS permissions and foreground service declarations (appear with the production release).
8. **Trader status** for Scyllarus, LLC (Play Console banner, due February 2027).

## Review status (2026-11-29)

Resubmitted as one review: release **26112901** (email/password sign-in in the app), listing repositioned
messaging-first ("SMS Tend: Private SMS & Web"; texts in `listing/`), reviewer sign-in details now include the
password and need no token (Sync tab: https://smstend.com, reviewer@smstend.com, password), SMS declaration notes
updated. The first submission (26112802) was withdrawn: its sign-in details had no password and still said
PASTE_TOKEN_HERE. Managed publishing is off, so approval publishes to 178 countries/regions at once.

Publishing: the organization account does not need the 12-tester / 14-day closed test; production can be used directly
once the setup tasks above are complete.

Done for policy already (in code, 2026-11-27): SMS Tend asks to become the default SMS app **before** any SMS use and
does not ask for SMS permissions itself (the role grants them); without the role it neither reads, sends nor forwards SMS
(`SmsReceiver` removed). Verified on an Android 16 emulator: fresh install shows only "Make SMS Tend your SMS app"; after
the system role dialog, SMS, contacts and notification permissions are all `GRANTED_BY_ROLE`.
