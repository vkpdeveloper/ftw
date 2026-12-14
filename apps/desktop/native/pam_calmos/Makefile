# pam_calmos, calmos-keys and (macOS) the CalmOSAuth authorization plugin. `make linux` or `make mac` builds; `make test` runs
# the tests on either. CI builds both (.github/workflows/desktop.yml, job native);
# the macOS package step copies build/mac into the app's Resources/native.
CFLAGS ?= -O2
WARN = -Wall -Wextra -Werror -Wno-unused-parameter
CORE = calmos_core.c calmos_verify.c
SOCK = calmos_sock.c
HEADERS = calmos_core.h calmos_verify.h calmos_sock.h

linux: build/linux/pam_calmos.so

build/linux/pam_calmos.so: pam_calmos.c $(CORE) $(SOCK) $(HEADERS)
	@mkdir -p build/linux
	$(CC) $(CFLAGS) $(WARN) -fPIC -shared -o $@ pam_calmos.c $(CORE) $(SOCK) -lpam -lcrypto

# Universal (Apple Silicon and Intel, as the app ships both), ad hoc signed:
# enough for sudo to load a module from /usr/local/lib/pam, as pam_watchid does.
MAC_ARCHS ?= -arch arm64 -arch x86_64
MAC_FLAGS = $(CFLAGS) $(WARN) $(MAC_ARCHS) -mmacosx-version-min=12.0

mac: build/mac/pam_calmos.so.2 build/mac/calmos-keys build/mac/CalmOSAuth.bundle/Contents/MacOS/CalmOSAuth

build/mac/pam_calmos.so.2: pam_calmos.c $(CORE) $(SOCK) $(HEADERS)
	@mkdir -p build/mac
	$(CC) $(MAC_FLAGS) -bundle -o $@ pam_calmos.c $(CORE) $(SOCK) -lpam -framework Security -framework CoreFoundation
	codesign --force -s - $@

# The authorization plugin, as the bundle authd loads from
# /Library/Security/SecurityAgentPlugins. Ad hoc signed: Apple's plugin hosts
# load third-party bundles without a Developer ID (install-mac-auth.sh proves
# it with a self-test right before it changes any real one).
build/mac/CalmOSAuth.bundle/Contents/MacOS/CalmOSAuth: calmos_auth.c $(CORE) $(SOCK) $(HEADERS) CalmOSAuth-Info.plist
	@mkdir -p build/mac/CalmOSAuth.bundle/Contents/MacOS
	cp CalmOSAuth-Info.plist build/mac/CalmOSAuth.bundle/Contents/Info.plist
	$(CC) $(MAC_FLAGS) -bundle -o $@ calmos_auth.c $(CORE) $(SOCK) -framework Security -framework CoreFoundation
	codesign --force -s - build/mac/CalmOSAuth.bundle

build/mac/calmos-keys: calmos_keys.c
	@mkdir -p build/mac
	$(CC) $(MAC_FLAGS) -o $@ calmos_keys.c -framework ApplicationServices
	codesign --force -s - $@

ifeq ($(shell uname),Darwin)
TEST_LIBS = -framework Security -framework CoreFoundation
else
TEST_LIBS = -lcrypto
endif

build/test/test_core: test_core.c $(CORE) calmos_core.h calmos_verify.h
	@mkdir -p build/test
	$(CC) $(CFLAGS) $(WARN) -o $@ test_core.c $(CORE) $(TEST_LIBS)

test: build/test/test_core
	./build/test/test_core
	./test.sh ./build/test/test_core

clean:
	rm -rf build

.PHONY: linux mac test clean
