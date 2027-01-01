# Niro Control: `make` builds and tests everything; `make rpm` (Fedora) or `make deb` (Ubuntu/Debian) makes the package; `make install` installs it.
.PHONY: all build test test-android apk test-shell test-installed test-dbus lint deb rpm install activate clean catalog deps

# Which package format this machine uses: rpm on Fedora and friends, deb on Debian and Ubuntu.
PKG := $(shell command -v dpkg-deb >/dev/null 2>&1 && echo deb || echo rpm)

all: test

build:
	npm run --silent build
	cargo build --release -p island-daemon -p niro-phone -p niro-relay -p niro-run

test:
	npm test
	cargo test -p island-core -p island-daemon -p niro-flow -p niro-phone -p niro-relay -p niro-run
	# without glslc or Vulkan, the processor-only build, as packaging/build.sh does
	cargo test -p island-whisper $$({ command -v glslc >/dev/null && pkg-config --exists vulkan; } || echo --no-default-features)
	$(MAKE) --no-print-directory test-android

# The phone app's tests and lint. Without the Android SDK they are left out, with a word about it; Gradle takes JDK 17 to 24.
test-android:
	@sdk="$${ANDROID_HOME:-$$HOME/Android/Sdk}"; \
	if [ ! -d "$$sdk" ] && [ ! -f android/local.properties ]; then echo "no Android SDK: the phone app was NOT tested"; exit 0; fi; \
	for jdk in "$$JAVA_HOME" "$$HOME/.jdks/temurin-21"; do [ -n "$$jdk" ] && [ -d "$$jdk" ] && export JAVA_HOME="$$jdk" && break; done; \
	[ -d "$$sdk" ] && export ANDROID_HOME="$$sdk"; \
	cd android && ./gradlew --console=plain $(or $(TASKS),testDebugUnitTest lintDebug)

# The phone app as released, signed with NIRO_KEYSTORE (docs/MAINTAINING.md).
apk:
	@[ -f "$$NIRO_KEYSTORE" ] || { echo "NIRO_KEYSTORE: the phone app's signing key"; exit 1; }
	NIRO_KEYSTORE="$$(realpath "$$NIRO_KEYSTORE")" $(MAKE) --no-print-directory test-android TASKS=assembleRelease
	mkdir -p out && cp android/app/build/outputs/apk/release/app-release.apk out/Niro-Control.apk

test-shell:           # a headless GNOME Shell against this checkout (needs the daemon built); no installed package required
	tests/shell/run-staged.sh

test-dbus:            # the island's D-Bus calls against the real daemon (needs it built)
	python3 scripts/check-dbus-interfaces.py

test-installed:       # the same against the installed package in /usr
	tests/shell/gtk3Probe.sh
	tests/shell/niroSync.sh
	tests/shell/appearance.sh
	tests/shell/headless.sh

lint:
	npm run --silent lint

catalog:
	python3 scripts/control-panel-items.py

deb:
	./packaging/build.sh

rpm:
	./packaging/build-rpm.sh

deps:                 # the build tools and libraries, from the distribution's own repositories
	./scripts/install-build-deps.sh

install: $(PKG)
ifeq ($(PKG),rpm)
	sudo dnf install -y $$(ls -t out/niro-control-*.rpm | head -1)
else
	sudo dpkg -i $$(ls -t out/niro-control_*.deb | head -1)
endif

activate:             # check Niro in this session; if the shell has not loaded it yet, log out and verify after the login
	./scripts/niro-doctor --relogin

clean:
	rm -rf out target shell/*/build shell/dock/dist control/build
