# pam_calmos and calmos-keys. `make linux` or `make mac` builds; `make test` runs
# the tests on either. CI builds both (.github/workflows/desktop.yml, job native);
# the macOS package step copies build/mac into the app's Resources/native.
CFLAGS ?= -O2
WARN = -Wall -Wextra -Werror -Wno-unused-parameter
CORE = calmos_core.c calmos_verify.c

linux: build/linux/pam_calmos.so

build/linux/pam_calmos.so: pam_calmos.c $(CORE) calmos_core.h calmos_verify.h
	@mkdir -p build/linux
	$(CC) $(CFLAGS) $(WARN) -fPIC -shared -o $@ pam_calmos.c $(CORE) -lpam -lcrypto

# Universal (Apple Silicon and Intel, as the app ships both), ad hoc signed:
# enough for sudo to load a module from /usr/local/lib/pam, as pam_watchid does.
MAC_ARCHS ?= -arch arm64 -arch x86_64
MAC_FLAGS = $(CFLAGS) $(WARN) $(MAC_ARCHS) -mmacosx-version-min=12.0

mac: build/mac/pam_calmos.so.2 build/mac/calmos-keys

build/mac/pam_calmos.so.2: pam_calmos.c $(CORE) calmos_core.h calmos_verify.h
	@mkdir -p build/mac
	$(CC) $(MAC_FLAGS) -bundle -o $@ pam_calmos.c $(CORE) -lpam -framework Security -framework CoreFoundation
	codesign --force -s - $@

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
