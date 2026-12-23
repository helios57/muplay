#!/usr/bin/env bash
# Installs the Android SDK this project builds against into $ANDROID_HOME.
#
#   ci/install-android-sdk.sh              what a build needs
#   ci/install-android-sdk.sh --emulator   the same, plus the emulator and its system image
#
# The Forgejo runners' image has no Android SDK, unlike GitHub's. Which system image it is comes
# from `ci/prepare-emulator.sh`, the one place that names it.
set -euo pipefail

: "${ANDROID_HOME:?set ANDROID_HOME to the directory the SDK goes into}"
HERE="$(cd "$(dirname "$0")" && pwd)"

readonly CMDLINE_TOOLS=13114758
# 37.1.11, the build the Minigbm flag in `ci/device-tier.sh` was measured against. Not an SDK
# package: `sdkmanager` only offers the newest one.
readonly EMULATOR_BUILD=15917651

coordinate() { sed -n "s/^readonly $1=//p" "$HERE/prepare-emulator.sh"; }
API="$(coordinate EMULATOR_API_LEVEL)"
TARGET="$(coordinate EMULATOR_TARGET)"
ARCH="$(coordinate EMULATOR_ARCH)"
[ -n "$API" ] && [ -n "$TARGET" ] && [ -n "$ARCH" ] || {
  echo "ci/prepare-emulator.sh no longer declares the emulator's coordinates" >&2; exit 1; }

fetch() { curl -fsSL --retry 5 --retry-all-errors "$1" -o "$2"; }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$ANDROID_HOME/cmdline-tools"

if [ ! -x "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]; then
  fetch "https://dl.google.com/android/repository/commandlinetools-linux-${CMDLINE_TOOLS}_latest.zip" "$tmp/tools.zip"
  unzip -q "$tmp/tools.zip" -d "$tmp"
  mv "$tmp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
fi
sdkmanager="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"

# `yes` is ended by SIGPIPE, which `pipefail` would report as a failure of the licence step.
(yes || true) | "$sdkmanager" --licenses > "$tmp/licenses.log" 2>&1 || { tail -5 "$tmp/licenses.log" >&2; exit 1; }
packages=("platform-tools" "platforms;android-$API" "build-tools;36.0.0")
[ "${1:-}" != --emulator ] || packages+=("system-images;android-$API;$TARGET;$ARCH")
"$sdkmanager" "${packages[@]}" > "$tmp/install.log" 2>&1 || { tail -20 "$tmp/install.log" >&2; exit 1; }

if [ "${1:-}" = --emulator ]; then
  # The system image pulls in the newest emulator as a dependency. The pinned one replaces it,
  # but its zip has no package.xml, and without one avdmanager says the emulator is not installed.
  cp "$ANDROID_HOME/emulator/package.xml" "$tmp/package.xml"
  rm -rf "$ANDROID_HOME/emulator"
  fetch "https://dl.google.com/android/repository/emulator-linux_x64-$EMULATOR_BUILD.zip" "$tmp/emulator.zip"
  unzip -q "$tmp/emulator.zip" -d "$ANDROID_HOME"
  cp "$tmp/package.xml" "$ANDROID_HOME/emulator/package.xml"
fi
echo "installed in $ANDROID_HOME: ${packages[*]}"
