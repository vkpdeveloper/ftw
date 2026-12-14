# The CalmOS Phone Mic audio driver and its feed helper. `make mac` builds both
# into build/mac; CI builds them (.github/workflows/desktop.yml, job native) and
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
# Another device the other way round (computer audio out to the phone) is a
# second bundle built from the same source with its own names and factory
# UUID: add a DRIVER_OUT block like DRIVER_MIC below.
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

BUNDLE = build/mac/CalmOSPhoneMic.driver

mac: $(BUNDLE)/Contents/MacOS/CalmOSPhoneMic build/mac/calmos-mic-feed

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

clean:
	rm -rf build

.PHONY: mac clean
