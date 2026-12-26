#!/bin/sh
# Run from the repository root after the matching opt-in build. See phase0-results.md.
set -eu
mode=${1:-}
serial=${2:-}
case "$mode" in host|runtime) ;; *) echo "usage: sh tools/extension-phase0/run-device.sh host|runtime emulator-N" >&2; exit 2;; esac
case "$serial" in emulator-*) ;; *) echo "需要指定阶段 0 专用模拟器" >&2; exit 2;; esac
device_adb() { adb -s "$serial" "$@"; }
api=$(device_adb shell getprop ro.build.version.sdk | tr -d '\r')
avd=$(device_adb emu avd name | head -n 1 | tr -d '\r')
[ "$avd" = "Evolia_Phase0_$api" ] || { echo "拒绝覆盖非专用模拟器 $avd" >&2; exit 2; }
abi=$(device_adb shell getprop ro.product.cpu.abi | tr -d '\r')
manifest=app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
set -- app/build/outputs/apk/debug/*_"$abi"-debug.apk
[ "$#" -eq 1 ] && [ -f "$1" ] && [ -f "$test_apk" ] && [ -f "$manifest" ] || exit 2
if grep -q 'phase0.IsolatedProbeService' "$manifest"; then
    [ "$mode" = runtime ] || exit 2
else
    [ "$mode" = host ] || exit 2
fi

base=local-dev/reports/extension-phase0
mkdir -p "$base"
out=$(mktemp -d "$base/$mode-$api-XXXXXX")
echo "$out"
printf 'avd=%s api=%s abi=%s mode=%s\n' "$avd" "$api" "$abi" "$mode" > "$out/device.txt"
device_adb install -r -t "$1"
device_adb install -r -t "$test_apk"
package=ailand.lastchat.rikkafork.cocolal.debug
runner=$package.test/androidx.test.runner.AndroidJUnitRunner
probe=me.rerere.rikkahub.phase0
failed=0
run_probe() {
    log="$out/$1.txt"
    class=$2
    shift 2
    device_adb shell am instrument -w -r -e class "$class" "$@" "$runner" > "$log"
    if grep -q '^OK (' "$log" && ! grep -Eq 'INSTRUMENTATION_STATUS_CODE: -[234]|INSTRUMENTATION_FAILED' "$log"; then
        echo "PASS $log"
    else
        echo "CHECK $log"
        failed=1
    fi
}

if [ "$mode" = host ]; then
    run_probe webp me.rerere.rikkahub.data.ai.tools.WebpImportInstrumentedTest
    run_probe protocol "$probe.ProtocolReplayTest"
    if grep -q '^OK (4 tests)' "$out/protocol.txt"; then
        for fmt in CHAT RESPONSES CLAUDE GOOGLE; do
            device_adb exec-out run-as "$package" cat "cache/phase0/$fmt.json" > "$out/$fmt.json"
        done
    else
        failed=1
    fi
    run_probe recovery "$probe.InstallRecoveryTest"
else
    run_probe runtime "$probe.RuntimeTest"
    # Each invocation restarts the instrumented process. Only compare within a single directory.
    tag=$(date +%s)_$$
    run_probe fast-a "$probe.WebRuntimeTest" -e partition "fast_$tag"
    if grep -q 'multiProfile=true' "$out/fast-a.txt"; then
        run_probe fast-b "$probe.WebRuntimeTest" -e partition "fast_$tag"
        run_probe fast-cleanup "$probe.WebCleanupTest" -e partition "fast_$tag"
        for round in a b; do
            run_probe "origin-$round" "$probe.WebRuntimeTest" -e partition "origin_$tag" -e perRunOrigin true
        done
        run_probe origin-cleanup "$probe.WebCleanupTest" -e partition "origin_$tag"
        run_probe linger "$probe.WebRuntimeTest" -e partition "long_$tag" -e linger true
        run_probe linger-cleanup "$probe.WebCleanupTest" -e partition "long_$tag"
    fi
fi
# AndroidJUnitRunner can return shell success for failing assertions.
exit "$failed"
