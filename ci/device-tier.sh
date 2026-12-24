#!/usr/bin/env bash
# The whole instrumented tier, on an emulator this script starts, restarts and stops.
#
#   ci/device-tier.sh                   every module that has a src/androidTest
#   ci/device-tier.sh :app :core:media  only these
#   ci/device-tier.sh --list            print the modules and stop
#
# For CI, inside the container `ci/Dockerfile.device` builds. On the development host use the shared
# emulator through `ci/device-lock.sh` instead: this script stops the emulator it finds.
#
# ## Why the emulator is restarted
#
# qemu does not give back what it has used. For a 4 GB guest it grows past 16 GB within one full
# run, which is what killed this job on GitHub's 15 GB runners twenty minutes in, naming no cause.
# So the big suites are split into shards, and an emulator above $MAX_QEMU_MB is replaced before the
# next one starts. Gradle's daemons are stopped after the build for the same reason.
#
# ## What a red means
#
# Every suite runs, also after a failure, and the failed tests are listed at the end. If the
# *emulator* is gone after a suite, nothing was measured: that suite runs once more on a new one,
# and the output says so.
set -euo pipefail
cd "$(dirname "$0")/.."

readonly AVD=nitrosonic-ci
readonly MAX_QEMU_MB=5000
readonly BOOT_SECONDS=300

modules() {
  find . \( -name build -o -name '.*' ! -name . \) -prune -o -type d -path '*/src/androidTest' -print |
    sed -e 's|^\./||' -e 's|/src/androidTest$||' -e 's|/|:|g' -e 's|^|:|' | sort
}

# So that qemu stays under about 9 GB in each: at 10 it met the 13 GB limit of the container.
shards() {
  case "$1" in
    :app) echo 5 ;;
    :feature:player) echo 4 ;;
    :feature:book | :feature:library) echo 3 ;;
    :core:media | :feature:requests) echo 2 ;;
    *) echo 1 ;;
  esac
}

[ "${1:-}" != --list ] || { modules; exit 0; }
if [ "$#" -gt 0 ]; then selected=("$@"); else mapfile -t selected < <(modules); fi
[ "${#selected[@]}" -gt 0 ] || { echo "found no module with a src/androidTest" >&2; exit 1; }

coordinate() { sed -n "s/^readonly $1=//p" ci/prepare-emulator.sh; }

work="$(mktemp -d)"
export ANDROID_AVD_HOME="${ANDROID_AVD_HOME:-$work/avd}"
mkdir -p "$ANDROID_AVD_HOME"

qemu_mb() { ps -eo rss=,comm= | awk '$2 ~ /^qemu-system/ { s += $1 } END { printf "%d", s / 1024 }'; }

stop_emulator() {
  adb emu kill > /dev/null 2>&1 || true
  for _ in $(seq 1 15); do [ "$(qemu_mb)" -gt 0 ] || return 0; sleep 1; done
  pkill -9 -x 'qemu-system-x86' || true
  sleep 1
}
trap 'stop_emulator; rm -rf "$work"' EXIT

create_avd() {
  echo no | avdmanager create avd --force --name "$AVD" --device "$(coordinate EMULATOR_PROFILE)" \
    --package "system-images;android-$(coordinate EMULATOR_API_LEVEL);$(coordinate EMULATOR_TARGET);$(coordinate EMULATOR_ARCH)" \
    > "$work/avd.log" 2>&1 || { cat "$work/avd.log" >&2; exit 1; }
  # Appended, and the last one wins: left to the defaults this image does not finish booting, and
  # the installs fill its data partition. See `ci/prepare-emulator.sh`, which checks both.
  {
    echo "hw.ramSize=$(coordinate EMULATOR_RAM_MB)"
    echo "disk.dataPartition.size=$(coordinate EMULATOR_DATA_PARTITION)"
  } >> "$ANDROID_AVD_HOME/$AVD.avd/config.ini"
}

booted() { [ "$(timeout 5 adb shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = 1 ]; }

start_emulator() {
  local try deadline
  for try in 1 2 3; do
    # The Minigbm pair is required: without it every activity teardown aborts the system server.
    # `ci/prepare-emulator.sh` has the evidence and checks that it took.
    setsid emulator -avd "$AVD" -no-window -no-audio -no-boot-anim -no-snapshot \
      -camera-back none -camera-front none -gpu swiftshader_indirect \
      -feature Minigbm -prop qemu.hardware.gralloc=minigbm > "$work/emulator.log" 2>&1 < /dev/null &
    deadline=$((SECONDS + BOOT_SECONDS))
    until booted; do
      [ "$SECONDS" -lt "$deadline" ] || break
      sleep 2
    done
    if booted; then
      # A launcher that hung during the boot would keep the window focus for the whole suite.
      for _ in 1 2 3 4; do
        sleep 5
        ! timeout 8 adb shell dumpsys window | grep -q 'mCurrentFocus.*Not Responding' ||
          adb shell am force-stop com.google.android.apps.nexuslauncher
      done
      # `|| exit`: `set -e` is off in here, because the caller reads this function's status.
      ./ci/prepare-emulator.sh || exit 1
      return 0
    fi
    echo "the emulator did not boot in ${BOOT_SECONDS}s (try $try of 3); the end of its log:" >&2
    tail -15 "$work/emulator.log" >&2
    stop_emulator
  done
  exit 1
}

# One shard. Its results are moved out, because the next run empties the output directories.
run_shard() {
  local module="$1" index="$2" count="$3" dir keep started status=0 arguments=()
  dir="${module#:}"; dir="${dir//://}"
  keep="$work/keep/$dir"; mkdir -p "$keep"
  [ "$count" -eq 1 ] || arguments=(
    "-Pandroid.testInstrumentationRunnerArguments.numShards=$count"
    "-Pandroid.testInstrumentationRunnerArguments.shardIndex=$index"
  )
  if [ "$(qemu_mb)" -eq 0 ] || [ "$(qemu_mb)" -gt "$MAX_QEMU_MB" ]; then stop_emulator; start_emulator; fi
  adb logcat -c || true
  started=$SECONDS
  rm -rf "$dir/build/outputs/androidTest-results/connected" "$dir/build/outputs/code_coverage"
  timeout 1500 ./gradlew --max-workers=2 "$module:connectedDebugAndroidTest" "${arguments[@]}" \
    > "$work/run.log" 2>&1 || status=$?
  echo "$module $((index + 1))/$count: exit $status, $((SECONDS - started))s, qemu $(qemu_mb) MB"
  if [ "$status" -ne 0 ]; then
    if [ "$(qemu_mb)" -eq 0 ] || ! booted; then return 75; fi
    grep -vE '^> Task|^$' "$work/run.log" | tail -40
    adb logcat -d > "$keep/logcat-$index.txt" || true
  fi
  find "$dir/build/outputs/androidTest-results/connected" -name 'TEST-*.xml' -exec cp {} "$keep/TEST-shard$index.xml" \; || true
  find "$dir/build/outputs/code_coverage" -name '*.ec' -exec cp {} "$keep/shard$index.ec" \; || true
  return "$status"
}

echo "== building ${selected[*]}"
# Several dex merges at once do not fit the 2 GB of `gradle.properties`, and nothing else runs yet.
./gradlew -Dorg.gradle.jvmargs="-Xmx4g -XX:MaxMetaspaceSize=1g" "${selected[@]/%/:assembleDebugAndroidTest}" :app:assembleDebug
./gradlew --stop > /dev/null

create_avd
failed=()
for module in "${selected[@]}"; do
  count="$(shards "$module")"
  for ((index = 0; index < count; index++)); do
    status=0
    run_shard "$module" "$index" "$count" || status=$?
    if [ "$status" -eq 75 ]; then
      echo "the emulator died under $module $((index + 1))/$count, so nothing was measured; once more"
      tail -5 "$work/emulator.log"
      status=0
      run_shard "$module" "$index" "$count" || status=$?
    fi
    [ "$status" -eq 0 ] || failed+=("$module $((index + 1))/$count")
  done
done

# Back where the coverage tasks and the artifact upload look for them.
for module in "${selected[@]}"; do
  dir="${module#:}"; dir="${dir//://}"
  results="$dir/build/outputs/androidTest-results/connected/debug"
  coverage="$dir/build/outputs/code_coverage/debugAndroidTest/connected/shards"
  mkdir -p "$results" "$coverage"
  find "$work/keep/$dir" \( -name '*.xml' -o -name '*.txt' \) -exec cp {} "$results/" \;
  find "$work/keep/$dir" -name '*.ec' -exec cp {} "$coverage/" \;
done

python3 -I - "$work/keep" "${selected[@]}" <<'P'
import pathlib, sys, xml.etree.ElementTree as ET
keep, bad = pathlib.Path(sys.argv[1]), 0
for module in sys.argv[2:]:
    total = failures = 0
    for report in sorted((keep / module[1:].replace(":", "/")).glob("*.xml")):
        for case in ET.parse(report).iter("testcase"):
            total += 1
            problem = case.find("failure")
            if problem is None:
                problem = case.find("error")
            if problem is not None:
                failures += 1
                print("FAILED", case.get("classname").split(".")[-1] + "." + case.get("name"))
                print("   ", (problem.text or "no message").strip()[:600].replace("\n", "\n    "))
    print(f"{module}: {total} tests, {failures} failed")
    # A module that ran nothing must not look like one that passed.
    bad += failures > 0 or total == 0
sys.exit(1 if bad else 0)
P
[ "${#failed[@]}" -eq 0 ] || { echo "red: ${failed[*]}" >&2; exit 1; }
