#!/bin/sh
# Only for dedicated, disposable ARM64 emulators. Reboots the selected test emulator once.
set -eu
serial=${1:?pass the dedicated emulator serial}
case "$serial" in emulator-[0-9]*) ;; *) exit 2 ;; esac
device() { adb -s "$serial" "$@"; }
api=$(device shell getprop ro.build.version.sdk | tr -d '\r')
case "$api" in 28|36) ;; *) exit 2 ;; esac
check_device() {
  test "$(device emu avd name | head -1 | tr -d '\r')" = "Evolia_Runtime_$api"
}
check_device
token=$(device shell cat /proc/sys/kernel/random/uuid | tr -d '\r')
test "${#token}" = 36
pkg=ailand.lastchat.rikkafork.cocolal.debug
runner=$pkg.test/androidx.test.runner.AndroidJUnitRunner
fixture=me.rerere.rikkahub.data.extensions.WorkspaceRestartTest
for step in stop-prepared stop-intent stop-files stop-metadata verify; do
  check_device
  if [ "$step" = verify ]; then
    before=$(device shell cat /proc/sys/kernel/random/boot_id)
    device reboot
    device wait-for-device
    for attempt in $(seq 1 120); do
      [ "$(device shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break
      sleep 1
    done
    check_device
    test "$(device shell getprop sys.boot_completed | tr -d '\r')" = 1
    after=$(device shell cat /proc/sys/kernel/random/boot_id)
    test -n "$after" && test "$before" != "$after"
    echo "API $api reboot verified"
  fi
  output=$(device shell am instrument -w -r -e class "$fixture" -e workspaceFixture "$token" \
    -e workspaceStep "$step" "$runner" 2>&1) || { echo "$output"; exit 1; }
  echo "$output"
  if [ "$step" = verify ]; then
    echo "$output" | grep -Fq 'OK (1 test)'
    echo "$output" | grep -q 'INSTRUMENTATION_STATUS_CODE: 0'
  else
    echo "$output" | grep -Eq 'Process crashed|Process died|INSTRUMENTATION_FAILED'
    test "$(device shell run-as "$pkg" cat "no_backup/restart-fixture-$token/checkpoint" | tr -d '\r')" = "$step"
  fi
  echo "API $api $step verified"
done
