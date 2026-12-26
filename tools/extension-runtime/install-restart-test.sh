#!/bin/sh
# Each opt-in run owns a random test database. Never point this script at a personal device.
set -eu
serial=${1:?pass a dedicated emulator serial}
case "$serial" in emulator-[0-9]*) ;; *) exit 2 ;; esac
device() { adb -s "$serial" "$@"; }
api=$(device shell getprop ro.build.version.sdk | tr -d '\r')
case "$api" in 28|36) ;; *) exit 2 ;; esac
pkg=ailand.lastchat.rikkafork.cocolal.debug
runner=$pkg.test/androidx.test.runner.AndroidJUnitRunner
fixture=me.rerere.rikkahub.data.extensions.ExtensionInstallRestartTest
for step in prepared journal backup switch transaction committed cleanup; do
  token=$(device shell cat /proc/sys/kernel/random/uuid | tr -d '\r')
  test "${#token}" = 36
  for verify in false true; do
    test "$(device emu avd name | head -1 | tr -d '\r')" = "Evolia_Runtime_$api"
    output=$(device shell am instrument -w -r -e class "$fixture" -e installStep "$step" \
      -e installFixture "$token" -e installVerify "$verify" "$runner" 2>&1) || { echo "$output"; exit 1; }
    echo "$output"
    if [ "$verify" = false ]; then
      echo "$output" | grep -Eq 'Process crashed|Process died|INSTRUMENTATION_FAILED'
      test "$(device shell run-as "$pkg" cat "no_backup/install-fixture-$token/checkpoint" | tr -d '\r')" = "$step"
    else
      echo "$output" | grep -Fq 'OK (1 test)'
      echo "$output" | grep -q 'INSTRUMENTATION_STATUS_CODE: 0'
      echo "API $api $step recovered"
    fi
  done
done
