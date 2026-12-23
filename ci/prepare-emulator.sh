#!/usr/bin/env bash
#
# Waits for a booted emulator, checks it is the device this repository's Tier 2 gate is written
# against, and gives it the one thing `FirstRunJourneyTest` needs but cannot do for itself:
# `adb reverse tcp:4533 tcp:4533`, so `http://localhost:4533` inside the emulator reaches the
# Navidrome container on the host (ci/navidrome.compose.yml).
#
# Run this before *every* device-tier run -- not once per boot. It is idempotent, it takes about a
# second, it installs nothing and restarts nothing, so it needs no device lock. The reason it is not
# "once per boot" is that a boot can happen without anyone seeing it: Android restarted inside the
# still-running qemu on 2026-09-05 (`/proc/uptime` back to 143 s, host `last reboot` unmoved) and
# took the forward with it, while `adb devices`, `sys.boot_completed` and the container's own health
# check all still read normal. See CLAUDE.md, "A reboot *inside* the emulator silently drops
# `adb reverse`".
#
# What a missing forward looks like, measured rather than assumed: the guest gets connection
# *refused*, not a timeout --
#
#   java.net.ConnectException: Failed to connect to localhost/127.0.0.1:4533
#
# -- immediately, on every request, while `curl http://localhost:4533/ping` on the host answers 200.
# `.github/workflows/e2e.yml` runs this too, so CI and local runs face the same device state.
#
# --- The emulator this expects to be talking to ------------------------------------------------
#
# Launch flags matter here, and two of them are not optional. Locally:
#
#   $ANDROID_HOME/emulator/emulator -avd muplay37 \
#       -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot \
#       -feature Minigbm -prop qemu.hardware.gralloc=minigbm
#
# `.github/workflows/e2e.yml` passes the same list as `emulator-options`. The last two switch the
# guest from the goldfish ("ranchu") gralloc implementation to minigbm, and without them this
# emulator + system-image pair cannot run an instrumented UI test at all:
#
#   Abort message: 'Assertion failed: !rcEnc->featureInfo()->hasReadColorBufferDma'
#     #03 GoldfishMapper::readFromHost(cb_handle_t const&) const
#     #05 android::Gralloc5Mapper::lock(...)
#     #09 android::RegionSamplingThread::threadMain()          <- SurfaceFlinger, ~every 40s
#     ... or, from system_server, TaskSnapshotPersister        <- at every activity teardown
#
# Emulator 37.1.11's host renderer advertises `ANDROID_EMU_read_color_buffer_dma` (the string is
# in its own `lib64/libgfxstream_backend.so`), unconditionally -- disabling `GLDMA`/`GLDMA2` does
# not withdraw it. `mapper.ranchu.so` in the system image named below -- whose own
# `source.properties` asks for `emulator#36.5.11`, an *older* emulator than the SDK ships --
# asserts that capability is *absent* on its CPU-read path, so every `GraphicBuffer::lock` of a
# host colour buffer aborts the calling process. SurfaceFlinger's luma sampling hits it on a
# timer; system_server's task-snapshot persister hits it every time an activity is torn down,
# which is once per instrumented test. Both take system_server down with them and the run dies
# with "INSTRUMENTATION_ABORTED: System has crashed."
#
# The system image ships `mapper.minigbm.so` alongside `mapper.ranchu.so`; `ro.hardware.gralloc`
# picks between them, and `-prop qemu.hardware.gralloc=minigbm` sets it (`-prop` accepts `qemu.*`
# names only). `-feature Minigbm` tells the host renderer the guest is doing so. Measured on
# `muplay37`: 4 SurfaceFlinger aborts per 150s window and a system_server abort at every activity
# teardown without these flags; 0 aborts and both journeys green with them, on the SDK's own
# emulator 37.1.11. Confirmed independent of `-gpu` (swiftshader_indirect / guest / host all abort
# without them) and of `hw.gltransport` (pipe / asg / virtio-gpu all abort without them).
#
# Remove the two flags once the image and the emulator agree again on their own.
set -euo pipefail

readonly NAVIDROME_PORT=4533

# The AVD coordinates, and the only copy of them outside `.github/workflows/e2e.yml`'s own job
# `env:` block. `ConventionTest`'s "the emulator coordinates in e2e yml and prepare-emulator sh
# cannot drift apart" reads both files and fails the build if they disagree, and also asserts the
# workflow's `android-emulator-runner` inputs actually read that `env:` block rather than
# hardcoding a literal beside it -- the same kind of mechanism `LIVE_NAVIDROME_TEST_TASK_NAME`
# gets, rather than a comment asking for hand-sync.
#
# `37.0`, not `37`: `reactivecircus/android-emulator-runner` interpolates its `api-level` verbatim
# into `platforms;android-<level>` and `system-images;android-<level>;<target>;<arch>`, and there
# is no `android-37` package -- API 36 has a bare alias, API 37 does not (only 37.0, 37.1 and
# 37.2-beta*). `api-level: 37` shipped once and could not create an AVD at all.
readonly EMULATOR_API_LEVEL=37.0
readonly EMULATOR_TARGET=google_apis
readonly EMULATOR_ARCH=x86_64

# The AVD's hardware is a coordinate too, and it is the one that had never been stated. Tier 2 had
# run 99 times without a single success: with `avdmanager`'s default RAM the guest never finished
# booting (`adb: device offline` for the whole 600-second timeout, 99 times), and once it did boot
# with 4096 MB the default data partition filled part way through the twelve module suites and
# PackageInstaller refused the eleventh APK with "Requested internal only, but not enough space" --
# which Gradle reported as a failing *test* in a module that had run no tests.
#
# Both numbers are `muplay37`'s, the AVD this project is developed against. They are minima here
# rather than equalities: a bigger AVD is fine, and the development host's is bigger.
readonly EMULATOR_RAM_MB=4096
readonly EMULATOR_DATA_PARTITION=6000M

# And the screen. `avdmanager create avd` with no `--device` builds a 320x640 at 160dpi phone, and
# on that screen `:app` fails wholesale while every module suite around it passes: 26 journeys timed
# out on `Condition (the library screen to be reached)` in the run that found this, with
# `:core:database` at 221/221 and `:core:media` at 370/371 beside them. The nodes are all there and
# below the fold, which `assertIsDisplayed` reports as "is not displayed" -- true, and about the
# window rather than the app.
#
# The two numbers below are what `pixel_6` is, spelled out so this check names something a reader
# can verify against a device rather than a profile name it has to trust.
readonly EMULATOR_PROFILE=pixel_6
readonly EMULATOR_SCREEN=1080x2400
readonly EMULATOR_DENSITY=420

adb wait-for-device

# Never a fixed sleep: `adb wait-for-device` returns as soon as adbd answers, which is long before
# the framework is up.
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do
  sleep 2
done

# Fails the script rather than letting the journey report something misleading later.
fail() {
  echo "$1" >&2
  exit 1
}

prop() {
  adb shell getprop "$1" | tr -d '\r'
}

# `ro.build.version.sdk_full` carries the minor version ("37.0"), which is exactly the qualifier
# the SDK package name uses -- unlike `ro.build.version.sdk`, which reports a bare "37" and so
# cannot tell the two apart. `EMULATOR_TARGET` has no equivalent system property to check against,
# so it is held only by the ConventionTest drift assertion above, not here.
api_level="$(prop ro.build.version.sdk_full)"
[ "$api_level" = "$EMULATOR_API_LEVEL" ] ||
  fail "device reports API $api_level, expected $EMULATOR_API_LEVEL -- wrong system image"

abi="$(prop ro.product.cpu.abi)"
[ "$abi" = "$EMULATOR_ARCH" ] ||
  fail "device reports ABI $abi, expected $EMULATOR_ARCH -- wrong system image"

gralloc="$(prop ro.hardware.gralloc)"
[ "$gralloc" = "minigbm" ] ||
  fail "ro.hardware.gralloc is '$gralloc', expected 'minigbm' -- start the emulator with
  -feature Minigbm -prop qemu.hardware.gralloc=minigbm
See this script's header for why an instrumented UI test cannot survive without it."

# A guest reports slightly less RAM than the AVD was given -- the kernel takes its own reservation
# off the top before /proc/meminfo exists -- so this compares against 85% of the declared figure.
# The point is not the exact number: it is that an AVD built without `ram-size` is refused here, by
# name, instead of timing out at boot with nothing in the log that mentions memory.
mem_total_kb="$(adb shell cat /proc/meminfo | awk '/^MemTotal:/ { print $2 }' | tr -d '\r')"
min_mem_kb=$(( EMULATOR_RAM_MB * 1024 * 85 / 100 ))
[ "${mem_total_kb:-0}" -ge "$min_mem_kb" ] ||
  fail "device reports $(( ${mem_total_kb:-0} / 1024 )) MB of RAM, expected at least
  $(( min_mem_kb / 1024 )) MB (85% of the declared ${EMULATOR_RAM_MB} MB) -- start the emulator
from an AVD with hw.ramSize=$EMULATOR_RAM_MB. See this script's header: below that, this image
does not finish booting at all."

# Free space, not partition size, because free space is what the installs actually consume and it
# is what PackageInstaller refuses on. Twelve modules install a debug APK and an androidTest APK
# each, and the run that found this had ~8 MB left when it stopped. 2 GB is roughly three times
# the measured high-water mark, which leaves room for the media cache the audio suites fill.
data_free_kb="$(adb shell df /data | awk 'NR > 1 { print $4; exit }' | tr -d '\r')"
readonly MIN_DATA_FREE_MB=2048
[ "${data_free_kb:-0}" -ge $(( MIN_DATA_FREE_MB * 1024 )) ] ||
  fail "device has $(( ${data_free_kb:-0} / 1024 )) MB free on /data, expected at least
  $MIN_DATA_FREE_MB MB -- start the emulator from an AVD with
disk.dataPartition.size=$EMULATOR_DATA_PARTITION. Twelve module suites install two APKs each, and
the installer's own refusal arrives as a failing test in whichever module happens to be next."

# `wm size`/`wm density` report what the window manager is actually driving, which is the thing the
# journeys are written against -- not what the AVD was asked for. A profile that silently failed to
# apply and a profile nobody passed are indistinguishable any other way.
screen="$(adb shell wm size | awk -F': ' '/Physical size/ { print $2 }' | tr -d '\r')"
[ "$screen" = "$EMULATOR_SCREEN" ] ||
  fail "device screen is ${screen:-unknown}, expected $EMULATOR_SCREEN -- create the AVD with
  avdmanager create avd --device $EMULATOR_PROFILE
A smaller screen does not fail the app; it puts most of it below the fold, and every :app journey
then times out waiting for something that is on screen but not displayed."

density="$(adb shell wm density | awk -F': ' '/Physical density/ { print $2 }' | tr -d '\r')"
[ "$density" = "$EMULATOR_DENSITY" ] ||
  fail "device density is ${density:-unknown} dpi, expected $EMULATOR_DENSITY -- create the AVD
with --device $EMULATOR_PROFILE. The tap-target sweeps convert px to dp with this number."

# No "isn't responding" dialogs. The launcher and System UI hang now and then on a software-rendered
# emulator, the dialog about it takes the focus, and every Back press of every journey after that
# fails with Espresso's RootViewWithoutFocusException, which names the app's own window. With this
# setting Android restarts the hung app instead. The system reads it only when its configuration
# changes, which is what switching the night mode and back is for. It survives a reboot.
if [ "$(adb shell settings get global hide_error_dialogs | tr -d '\r')" != "1" ]; then
  adb shell settings put global hide_error_dialogs 1
  night="$(adb shell cmd uimode night | awk '{ print $NF }' | tr -d '\r')"
  if [ "$night" = "yes" ]; then other=no; else other=yes; fi
  adb shell cmd uimode night "$other" > /dev/null
  adb shell cmd uimode night "$night" > /dev/null
fi

adb reverse "tcp:$NAVIDROME_PORT" "tcp:$NAVIDROME_PORT"

echo "emulator ready: android-$api_level $EMULATOR_TARGET $abi, gralloc=$gralloc," \
     "$screen at ${density}dpi, $(( mem_total_kb / 1024 )) MB RAM," \
     "$(( data_free_kb / 1024 )) MB free on /data," \
     "tcp:$NAVIDROME_PORT reversed to the host"
adb reverse --list
