SDK ?= $(or $(ANDROID_HOME),$(HOME)/Library/Android/sdk)
ADB ?= $(SDK)/platform-tools/adb
EMULATOR ?= $(SDK)/emulator/emulator
# Emulator to boot when no device is connected:  make dev-android AVD=<name>   (list: make avds)
AVD ?= $(firstword $(shell $(EMULATOR) -list-avds 2>/dev/null))
APP_ID := com.example.smstend

.PHONY: help dev dev-lan dev-android avds sms-test

help:
	@printf '%s\n' 'make dev           Run the website at http://127.0.0.1:8120 (website/Makefile).'
	@printf '%s\n' 'make dev-lan       Run the website reachable from phones on the LAN.'
	@printf '%s\n' 'make dev-android   Boot an emulator if none is connected, install the app, grant SMS permissions, open it.'
	@printf '%s\n' 'make sms-test      Send a test SMS to the running emulator.'
	@printf '%s\n' 'make avds          List the emulators you can pass as AVD=<name>.'
	@printf '%s\n' 'With several devices connected, pick one with ANDROID_SERIAL=<serial> (see: adb devices).'

dev:
	$(MAKE) -C website dev

dev-lan:
	$(MAKE) -C website dev-lan

avds:
	@$(EMULATOR) -list-avds

dev-android:
	@if [ -z "$$ANDROID_SERIAL" ] && [ "$$($(ADB) devices | awk 'NR>1 && $$2=="device"' | wc -l | tr -d ' ')" = 0 ]; then \
		[ -n "$(AVD)" ] || { echo 'No device connected and no emulator found. Create one in Android Studio.'; exit 1; }; \
		echo 'Starting emulator $(AVD)...'; \
		nohup $(EMULATOR) -avd $(AVD) -no-snapshot-save >/dev/null 2>&1 & \
	fi
	$(ADB) wait-for-device
	@echo 'Waiting for Android to finish booting...'
	@until [ "$$($(ADB) shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do sleep 2; done
	cd android && ./gradlew installDebug
	$(ADB) shell pm grant $(APP_ID) android.permission.READ_SMS
	$(ADB) shell pm grant $(APP_ID) android.permission.RECEIVE_SMS
	$(ADB) shell pm grant $(APP_ID) android.permission.SEND_SMS
	-$(ADB) shell pm grant $(APP_ID) android.permission.POST_NOTIFICATIONS
	-$(ADB) shell pm grant $(APP_ID) android.permission.READ_CONTACTS
	-$(ADB) shell pm grant $(APP_ID) android.permission.WRITE_CONTACTS
	$(ADB) reverse tcp:8120 tcp:8120
	$(ADB) shell am start -n $(APP_ID)/.MainActivity
	@echo 'App opened. adb reverse forwards the phone'\''s 127.0.0.1:8120 to this computer, so the website URL in the app is http://127.0.0.1:8120. Enter the device token from website/.env.'

sms-test:
	$(ADB) emu sms send 5550100 "Test SMS from make sms-test at $$(date +%H:%M:%S)"
