#!/usr/bin/env bash
# Only for disposable Android emulators running the hosted UI jobs.
set -euo pipefail

focus_log=$1
adb=(adb)
if [[ -n ${2:-} ]]; then
  adb+=(-s "$2")
fi

date -u +%FT%TZ > "$focus_log"
timeout 5s "${adb[@]}" shell dumpsys window |
  awk '/mCurrentFocus=|mFocusedApp=|mShowingLockscreen=/' >> "$focus_log"
if grep 'mCurrentFocus=' "$focus_log" | grep -F 'Application Not Responding: com.google.android.apps.nexuslauncher}' >/dev/null; then
  printf '%s\n' 'Clearing the focused Pixel Launcher ANR' >> "$focus_log"
  timeout 10s "${adb[@]}" shell am force-stop com.google.android.apps.nexuslauncher
fi
