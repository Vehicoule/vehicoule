#!/bin/sh
# Start time, smoothness and memory of the release app, on one phone: `sh scripts/measure.sh <serial>`,
# then open a page and scroll by hand when it says so. It ends with the checks and the measures the app makes itself, which play a few songs.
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
# The code that the profiles name, compiled as a store does it: installed by cable, it would only be after some nights.
echo "Profile, 1 or 2 when it is there: $(phone am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE \
  -n $app/androidx.profileinstaller.ProfileInstallReceiver | sed -n 's/.*result=//p')"
echo "Compiled: $(phone cmd package compile -f -m speed-profile $app | tr -d '\r' | tail -1)"
# Only a new start runs that code.
phone am force-stop $app
phone am start -W -n $app/.android.MainActivity >/dev/null

echo "Open the page to measure, then press Enter here"
read -r _
frames=$(mktemp)
trap 'rm -f "$frames"' EXIT
echo "Scroll for $seconds seconds"
phone dumpsys gfxinfo $app reset >/dev/null
# The phone only remembers the last 120 frames: one second. Reading them stops the app for a moment, so not more often.
phone "end=\$((\$(date +%s) + $seconds)); while [ \$(date +%s) -lt \$end ]; do sleep 0.7; from=\$EPOCHREALTIME; dumpsys gfxinfo $app framestats; echo \"Reading: \$from \$EPOCHREALTIME\"; done" |
  tr -d '\r' | grep -E '^(Uptime:|Reading:|Flags,|[0-9]+,([0-9-]+,){10})' >"$frames" || true
awk -F, '
  # The smallest time that this share of the frames respects, to a tenth of a millisecond.
  function at(name, share,  time, seen) {
    for (time = 0; seen < count * share; time++) seen += times[name, time]
    return (time - 1) / 10
  }
  function add(name, time) { times[name, time < 0 ? 0 : int(time * 10 + 0.5)]++ }
  function say(name, label) { printf "%-26s half %5.1f ms, 99 %% %5.1f ms\n", label, at(name, .5), at(name, .99) }
  function ms(from, to) { return ($col[to] - $col[from]) / 1e6 }
  # When each reading started, on the clock of the frames.
  /^Uptime:/ { split($0, word, " "); read[++reads] = word[2] * 1e6; next }
  /^Reading:/ { split($0, word, " "); took[reads] = (word[3] - word[2]) * 1e9; next }
  # Their order changes from one Android to the next, so read the names.
  /^Flags,/ { for (i = 1; i <= NF; i++) col[$i] = i; next }
  # 1: the window changed. 8: nothing was drawn. The others count, also 32, which
  # Android does not explain: a Xiaomi gives it to most frames of a list that moves.
  $1 % 2 == 0 && int($1 / 8) % 2 == 0 && $col["FrameCompleted"] > $col["SyncQueued"] {
    # Read again while it was still being drawn, a frame comes twice: its last line is the whole one.
    # Two windows can share the rest, never the moment when they were handed over.
    line[$col["SyncQueued"]] = $0
  }
  END {
    for (id in line) {
      $0 = line[id]
      ours = 0
      for (i = 1; i <= reads; i++)
        if ($col["IntendedVsync"] < read[i] + took[i] && $col["FrameCompleted"] > read[i] - 2e6) ours = 1
      if (ours) { stopped++; continue }
      count++
      all = ms("IntendedVsync", "FrameCompleted")
      late = ms("IntendedVsync", "HandleInputStart")
      held = ms("SyncQueued", "SyncStart") + $col["DequeueBufferDuration"] / 1e6
      ui = ms("HandleInputStart", "SyncQueued")
      # 2: an animation that the drawing thread runs alone. Nothing of it is for the UI thread.
      if (int($1 / 2) % 2 == 1) { late += ui; ui = 0 }
      if (all < 2) fast++
      add("all", all); add("late", late); add("held", held); add("ui", ui)
      add("work", all - late - held); add("draw", all - late - held - ui)
    }
    if (count < 100) { print "Only " count + 0 " frames: scroll more"; exit 1 }
    printf "%d frames, and %d left out: this script was reading them\n", count, stopped + 0
    say("all", "Whole frame:")
    # Counted before rounding: 2.04 ms is over.
    printf "  under 2 ms: %.2f %% (budget 99 %%)\n", 100 * fast / count
    say("late", "  waiting to start:")
    say("held", "  waiting for its turn:")
    say("work", "  work:")
    say("ui", "    of the UI thread:")
    say("draw", "    of drawing, with GPU:")
  }' "$frames"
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
