#!/bin/sh
# Start time, smoothness and memory of the release app, on one phone: `sh scripts/measure.sh <serial>`,
# then scroll by hand until it says so. It ends with the checks and the measures the app makes itself, which play a few songs.
set -eu
serial=${1:?give the serial shown by adb devices}
seconds=${2:-20}
app=org.vehicoule
phone() { adb -s "$serial" shell "$@"; }

model=$(phone getprop ro.product.model)
case $model in
  25113PN0EG | sdk_*) echo "$model, Android $(phone getprop ro.build.version.release)" ;;
  *) echo "$model is not the phone of the budgets, nor an emulator" && exit 1 ;;
esac

starts=""
for _ in 1 2 3 4 5; do
  phone am force-stop $app
  sleep 1
  starts="$starts $(phone am start -W -n $app/.android.MainActivity | sed -n 's/^TotalTime: //p')"
done
echo "Start, app closed before: $starts ms"
sleep 2
phone dumpsys gfxinfo $app reset >/dev/null
frames=$(mktemp)
trap 'rm -f "$frames"' EXIT
echo "Scroll for $seconds seconds"
end=$(($(date +%s) + seconds))
# The phone only remembers the last 120 frames.
while [ "$(date +%s)" -lt "$end" ]; do
  phone dumpsys gfxinfo $app framestats | grep -E '^[0-9]+,([0-9-]+,){10}' >>"$frames" || true
done
# Flags, FrameTimelineVsyncId, IntendedVsync, Vsync, ... : their order changes, so read the names.
names=$(phone dumpsys gfxinfo $app framestats | grep -m1 '^Flags,')
sort -u "$frames" | awk -F, -v names="$names" '
  # The smallest time that this share of the frames respects.
  function at(list, count, share,  rank) { rank = int(count * share); return list[rank < count * share ? rank + 1 : rank] }
  function sorted(list, count,  i, j, x) {
    for (i = 2; i <= count; i++) {
      x = list[i]
      for (j = i - 1; j > 0 && list[j] > x; j--) list[j + 1] = list[j]
      list[j + 1] = x
    }
  }
  BEGIN { n = split(names, name, ","); for (i = 1; i <= n; i++) col[name[i]] = i }
  # Read again while it was still being drawn, a frame comes twice: its last line is the whole one.
  # 1: the window changed. 8: nothing was drawn. The others count, also 32, which
  # Android does not explain: a Xiaomi gives it to most frames of a list that moves.
  $1 % 2 == 0 && int($1 / 8) % 2 == 0 && $col["FrameCompleted"] > $col["SyncQueued"] {
    id = $col["FrameTimelineVsyncId"]
    if (!(id in place)) place[id] = ++count
    line = place[id]
    ui[line] = ($col["SyncQueued"] - $col["HandleInputStart"]) / 1e6
    all[line] = ($col["FrameCompleted"] - $col["IntendedVsync"]) / 1e6
  }
  END {
    if (count < 100) { print "Only " count + 0 " frames: scroll more"; exit 1 }
    sorted(ui, count); sorted(all, count)
    printf "%d frames\n", count
    printf "UI thread:   half %.1f ms, 99 %% %.1f ms (budget 2)\n", at(ui, count, .5), at(ui, count, .99)
    printf "Whole frame: half %.1f ms, 99 %% %.1f ms (budget 8.3)\n", at(all, count, .5), at(all, count, .99)
  }'
phone dumpsys meminfo $app | awk '$1 == "TOTAL" { printf "Memory: %d MB\n", $2 / 1024; exit }'

# The log of the phone keeps the earlier runs too: each line starts with the number of its run.
result=0
for what in check speed; do
  echo "Inside the app: $what. Leave the app open."
  run=$(date +%s)$what
  said() { phone logcat -d -v raw -s VehicouleCheck:I | tr -d '\r' | sed -n "s/^$run //p"; }
  phone am broadcast -n $app/.android.CheckReceiver -a "$what" --es run "$run" >/dev/null
  tries=0
  until said | grep -q '^Done: '; do
    tries=$((tries + 1))
    [ $tries -lt 180 ] || { echo "No answer: is this the release app, and is it open?"; exit 1; }
    # The screen stays on: Android stops an app that nobody sees.
    phone input keyevent KEYCODE_WAKEUP
    sleep 1
  done
  said
  said | grep -q '^Done: passed' || result=1
done
exit $result
