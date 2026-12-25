# The CalmOS Phone Mic and CalmOS Phone audio drivers and their helpers. `make mac` builds them
# into build/mac; CI builds them (.github/workflows/desktop-native.yml, job mac) and
# the macOS package step copies build/mac and the scripts into the app's
# Resources/native/calmos_mic. Nothing here installs anything: install-mac.sh
# does, run as root by CalmOS after the person says yes in macOS's prompt.
#
# The driver is BlackHole (blackhole/, GPL-3.0, unchanged) built with CalmOS's
# names: one visible input-only device, "CalmOS Phone Mic", and one hidden
# output-only device, "CalmOS Phone Mic Feed", that share BlackHole's ring
# buffer. calmos-mic-feed plays the phone's audio into the hidden one; every
# app records it from the visible one.
#
# The other way round, computer sound out to the phone's earbuds, is a second
# bundle from the same source with its own names and factory UUID (DRIVER_OUT
# below): one visible output-only device, "CalmOS Phone", that apps and the
# Sound menu play into, and one hidden input-only device, "CalmOS Phone Tap",
# that calmos-phone-tap records from and hands to CalmOS for the phone.
CFLAGS ?= -O2
MAC_ARCHS ?= -arch arm64 -arch x86_64
MAC_FLAGS = $(CFLAGS) $(MAC_ARCHS) -mmacosx-version-min=12.0
WARN = -Wall -Wextra -Wno-unused-parameter

DRIVER_MIC = \
	-DkDriver_Name='"CalmOSPhoneMic"' \
	-DkPlugIn_BundleID='"com.vkpdeveloper.calmos.phonemic"' \
	-DkPlugIn_Icon='"CalmOSPhoneMic.icns"' \
	-DkHas_Driver_Name_Format=false \
	-DkDevice_Name='"CalmOS Phone Mic"' \
	-DkDevice2_Name='"CalmOS Phone Mic Feed"' \
	-DkManufacturer_Name='"CalmOS"' \
	-DkDevice_IsHidden=false \
	-DkDevice_HasInput=true \
	-DkDevice_HasOutput=false \
	-DkDevice2_IsHidden=true \
	-DkDevice2_HasInput=false \
	-DkDevice2_HasOutput=true \
	-DkNumber_Of_Channels=2 \
	-DkCanBeDefaultDevice=true \
	-DkCanBeDefaultSystemDevice=false \
	-DkSampleRates=48000

DRIVER_OUT = \
	-DkDriver_Name='"CalmOSPhone"' \
	-DkPlugIn_BundleID='"com.vkpdeveloper.calmos.phone"' \
	-DkPlugIn_Icon='"CalmOSPhone.icns"' \
	-DkHas_Driver_Name_Format=false \
	-DkDevice_Name='"CalmOS Phone"' \
	-DkDevice2_Name='"CalmOS Phone Tap"' \
	-DkManufacturer_Name='"CalmOS"' \
	-DkDevice_IsHidden=false \
	-DkDevice_HasInput=false \
	-DkDevice_HasOutput=true \
	-DkDevice2_IsHidden=true \
	-DkDevice2_HasInput=true \
	-DkDevice2_HasOutput=false \
	-DkNumber_Of_Channels=2 \
	-DkCanBeDefaultDevice=true \
	-DkCanBeDefaultSystemDevice=true \
	-DkSampleRates=48000

BUNDLE = build/mac/CalmOSPhoneMic.driver
OUT_BUNDLE = build/mac/CalmOSPhone.driver

mac: $(BUNDLE)/Contents/MacOS/CalmOSPhoneMic build/mac/calmos-mic-feed $(OUT_BUNDLE)/Contents/MacOS/CalmOSPhone build/mac/calmos-phone-tap

$(BUNDLE)/Contents/MacOS/CalmOSPhoneMic: blackhole/BlackHole.c Info.plist
	@mkdir -p $(BUNDLE)/Contents/MacOS $(BUNDLE)/Contents/Resources
	cp Info.plist $(BUNDLE)/Contents/Info.plist
	$(CC) $(MAC_FLAGS) $(DRIVER_MIC) -bundle -o $@ blackhole/BlackHole.c \
		-framework CoreAudio -framework CoreFoundation -framework Accelerate
	# Ad hoc: the same as building BlackHole from source. See README.md for what macOS asks of a driver.
	codesign --force --sign - $(BUNDLE)

build/mac/calmos-mic-feed: calmos_mic_feed.c
	@mkdir -p build/mac
	$(CC) $(MAC_FLAGS) $(WARN) -o $@ calmos_mic_feed.c -framework CoreAudio -framework CoreFoundation
	codesign --force --sign - $@

$(OUT_BUNDLE)/Contents/MacOS/CalmOSPhone: blackhole/BlackHole.c InfoPhone.plist
	@mkdir -p $(OUT_BUNDLE)/Contents/MacOS $(OUT_BUNDLE)/Contents/Resources
	cp InfoPhone.plist $(OUT_BUNDLE)/Contents/Info.plist
	$(CC) $(MAC_FLAGS) $(DRIVER_OUT) -bundle -o $@ blackhole/BlackHole.c \
		-framework CoreAudio -framework CoreFoundation -framework Accelerate
	codesign --force --sign - $(OUT_BUNDLE)

build/mac/calmos-phone-tap: calmos_phone_tap.c
	@mkdir -p build/mac
	$(CC) $(MAC_FLAGS) $(WARN) -o $@ calmos_phone_tap.c -framework CoreAudio -framework CoreFoundation -lpthread
	codesign --force --sign - $@

clean:
	rm -rf build

.PHONY: mac clean
