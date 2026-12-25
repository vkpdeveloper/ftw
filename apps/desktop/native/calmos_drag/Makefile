# The addon that drags phone files out to Finder before they are on this Mac.
# `make mac` builds it into build/mac; CI builds and tests it
# (.github/workflows/desktop-native.yml, job mac) and the macOS package step copies
# build/mac into the app's Resources/native/calmos_drag. Without it CalmOS
# fetches files first and drags them after.
CFLAGS ?= -O2
MAC_ARCHS ?= -arch arm64 -arch x86_64
MAC_FLAGS = $(CFLAGS) $(MAC_ARCHS) -mmacosx-version-min=12.0 -fobjc-arc -fvisibility=hidden -Wall -Wextra -Wno-unused-parameter
# Either can load the addon to test it.
JS ?= $(shell command -v node || command -v bun)
FRAMEWORKS = -framework AppKit -framework UniformTypeIdentifiers

mac: build/mac/calmos_drag.node

# Electron has the Node-API functions, so they are looked up when it loads this.
build/mac/calmos_drag.node: calmos_drag.m promises.m promises.h node_api_min.h
	@mkdir -p build/mac
	$(CC) $(MAC_FLAGS) -bundle -undefined dynamic_lookup -o $@ calmos_drag.m promises.m $(FRAMEWORKS)
	codesign --force --sign - $@

build/test_promises: test_promises.m promises.m promises.h
	@mkdir -p build
	$(CC) $(MAC_FLAGS) -o $@ test_promises.m promises.m $(FRAMEWORKS)

test: mac build/test_promises
	$(JS) -e 'const a = require("./build/mac/calmos_drag.node"); if (typeof a.start !== "function" || typeof a.done !== "function" || a.start(Buffer.alloc(8), [], Buffer.alloc(0), () => {}, () => {}) !== false) process.exit(1)'
	build/test_promises

clean:
	rm -rf build

.PHONY: mac test clean
