#!/bin/sh
# Demo data for store screenshots, on a throwaway read-only emulator only (never a real phone: its SMS are private).
# Needs: the emulator running (emulator -avd UnitedAuthenticator_API36 -read-only -no-snapshot-save) and a local
# demo website on port 8120 with SMS_TEND_DEVICE_TOKEN=demo-token-for-screenshots-0123456789abcdef.
set -e
E=${E:-emulator-5554}
APK=${APK:-$(dirname "$0")/../app/build/outputs/apk/debug/app-debug.apk}
P=com.example.smstend
a() { adb -s "$E" "$@"; }

a wait-for-device
until [ "$(a shell getprop sys.boot_completed | tr -d '\r')" = 1 ]; do sleep 2; done
a install -r "$APK"
for p in READ_SMS RECEIVE_SMS SEND_SMS RECEIVE_MMS READ_CONTACTS WRITE_CONTACTS POST_NOTIFICATIONS READ_PHONE_STATE CAMERA; do
  a shell pm grant $P android.permission.$p 2>/dev/null || true
done
a shell cmd role add-role-holder android.app.role.SMS $P
a reverse tcp:8120 tcp:8120

# Sync settings: the local demo website
a shell run-as $P mkdir -p shared_prefs
a shell "run-as $P sh -c 'cat > shared_prefs/sync.xml'" <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="serverUrl">http://127.0.0.1:8120</string>
    <string name="token">demo-token-for-screenshots-0123456789abcdef</string>
    <boolean name="uploadConsent" value="true" />
    <boolean name="liveSync" value="true" />
    <boolean name="sendReplies" value="true" />
</map>
XML

# Made-up contacts
contact() {
  a shell content insert --uri content://com.android.contacts/raw_contacts --bind account_type:n: --bind account_name:n:
  id=$(a shell content query --uri content://com.android.contacts/raw_contacts --projection _id | tail -1 | sed 's/.*_id=\([0-9]*\).*/\1/')
  a shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$id \
    --bind mimetype:s:vnd.android.cursor.item/name --bind "data1:s:$(echo "$1" | sed "s/ /\\\\ /g")"
  a shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:$id \
    --bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:$2 --bind data2:i:2
}
contact "Emma Wilson" 15550142
contact "Leo Park" 15550199

# Status bar: 9:41, full signal
a shell settings put global sysui_demo_allowed 1
a shell am broadcast -a com.android.systemui.demo -e command enter
a shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 0941
a shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false
a shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false
a shell am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4 -e fully true
a shell am broadcast -a com.android.systemui.demo -e command network -e mobile show -e datatype none -e level 4 -e fully true

a shell am start -n $P/.MainActivity
sleep 3
sms() { a emu sms send "$1" "$2"; sleep 2; }
sms 30411 "Parcel 4417: your delivery arrives today between 2 and 4 pm."
sms 15550199 "Landed! See you at arrivals in 20 min"
sms 72265 "[Northwind Bank] Your verification code is 482913. Do not share it."
sms 72265 "[Northwind Bank] Card ending 0382: payment of USD 24.90 at Corner Cafe approved."
sms 15550142 "Dinner at 7 tonight? I'll book the table"
echo "Demo ready. Write notes on the demo website now: they arrive as messages from Me within ~45 s."
