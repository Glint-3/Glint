#!/usr/bin/env bash
# Glint tests on GitHub: runs inside the pretend-TV step of .github/workflows/3-night-tests.yml
# (once a night when the Test branch changed, or by hand).
#
#   bash qa/glint-on-emulator.sh screens   Home, Movies and Series with the remote keys, then the data
#                                          check (fd14, DATA-CHECK.md); red on a failed check
#   bash qa/glint-on-emulator.sh perf      speed, smoothness and memory (red on memory over 400 MB)
#   bash qa/glint-on-emulator.sh tablet    on a pretend tablet, with taps and swipes: full screen, rows that rest
#                                          whole, Live TV and the player under a finger, the tablet's words, and
#                                          that a TV gets none of it (scripts/uitest/glint_tablet_check.py)
#   bash qa/glint-on-emulator.sh long      hours of use: memory, speed and storage at the end against the
#                                          start (told, not red, until enough nights are known)
#
# Every mode is red when the app crashed, stopped answering ("App not responding", the stall gate),
# or was closed by the TV while it was on screen, and when a check did not run to its end.
#
# Both use the fake Xtream server's "big" playlist: 20,500 movies and 7,200 series, all made up
# (qa/server/big_playlist.py). Nothing real is involved: no account, no keys, no real titles.
# Results go to the run's Summary page; pictures, videos and logs to the job's files (qa-out).
set -u
MODE=${1:-screens}
OUT=qa-out
mkdir -p "$OUT"
PKG=com.osama.xtreamtv.glinttest
APK=app/build/outputs/apk/debug/app-debug.apk
SUMMARY=${GITHUB_STEP_SUMMARY:-$OUT/summary.md}
export GLINT_OUT="$OUT" GLINT_CHECK_SLOW=2 PYTHONIOENCODING=utf-8

adb wait-for-device
adb shell input keyevent KEYCODE_WAKEUP
adb shell settings put global stay_on_while_plugged_in 7
adb logcat -c
adb logcat -v threadtime > "$OUT/logcat.txt" 2>&1 &
LOGCAT_PID=$!

adb install -r -g "$APK"

# The big playlist, written straight into the app's settings (a debug build allows this).
PL='[{&quot;id&quot;:&quot;qa_big&quot;,&quot;name&quot;:&quot;Big TV&quot;,&quot;base&quot;:&quot;http://10.0.2.2:8080&quot;,&quot;user&quot;:&quot;big&quot;,&quot;pass&quot;:&quot;big&quot;}]'
printf "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n<string name=\"playlists\">%s</string>\n<string name=\"active\">qa_big</string>\n</map>\n" "$PL" > /tmp/xtream.xml
adb shell "run-as $PKG mkdir -p shared_prefs"
adb shell "run-as $PKG sh -c 'cat > shared_prefs/xtream.xml'" < /tmp/xtream.xml

# What the playlist holds (counted by the same code the server uses).
python3 qa/server/big_playlist.py > "$OUT/playlist_counts.json" || true

# One check: its output, a video of its first 3 minutes, its lines on the Summary page.
run_check() {
  local name=$1; shift
  adb shell screenrecord --bit-rate 900000 --size 960x540 --time-limit 180 "/sdcard/glint_$name.mp4" >/dev/null 2>&1 &
  local rec=$!
  local started=$(date +%s)
  "$@" 2>&1 | tee "$OUT/$name.txt"
  local code=${PIPESTATUS[0]}
  local minutes=$(( ($(date +%s) - started + 30) / 60 ))
  adb shell pkill -2 screenrecord >/dev/null 2>&1 || true
  wait "$rec" 2>/dev/null || true
  sleep 2
  adb pull "/sdcard/glint_$name.mp4" "$OUT/" >/dev/null 2>&1 || true
  adb shell rm -f "/sdcard/glint_$name.mp4" >/dev/null 2>&1 || true
  local passed failed warned
  passed=$(grep -c '^PASS ' "$OUT/$name.txt" || true)
  failed=$(grep -c '^FAIL ' "$OUT/$name.txt" || true)
  # The perf check reports WARN lines (and a speed table), not PASS/FAIL: those count as a run too.
  warned=$(grep -c '^WARN ' "$OUT/$name.txt" || true)
  echo "| $name | $passed | $failed | $minutes min |" >> "$OUT/table.md"
  if [ "$passed" = "0" ] && [ "$failed" = "0" ] && [ "$warned" = "0" ] && ! grep -q '^## ' "$OUT/$name.txt"; then
    echo "::error title=Glint $name test::did not run (exit code $code), see the job's log"
    echo "$name did not run" >> "$OUT/red.txt"
  else
    echo "::notice title=Glint $name test::$passed passed, $failed failed, $warned warnings"
  fi
  grep '^FAIL ' "$OUT/$name.txt" | head -40 | while IFS= read -r line; do
    echo "::error title=Glint $name test::$line"
  done
  # A failed check, or one that stopped before its end (a crash of the check itself), is red.
  if [ "$failed" != "0" ]; then echo "$name: $failed failed" >> "$OUT/red.txt"
  elif [ "$code" != "0" ]; then echo "$name stopped with exit code $code" >> "$OUT/red.txt"; fi
  return "$code"
}

# The first opening reads the whole playlist ("Getting Home ready"). The perf test measures it
# itself; the screens test waits for it here, then lets the pages be worked out behind Home.
first_start() {
  # (A tablet has no TV launcher.)
  local launcher=LEANBACK_LAUNCHER; [ "$MODE" = "tablet" ] && launcher=LAUNCHER
  adb shell monkey -p "$PKG" -c android.intent.category.$launcher 1 >/dev/null 2>&1
  for _ in $(seq 150); do
    if adb logcat -d -s GlintSpeed:I | grep -q ' home [0-9]'; then break; fi
    sleep 2
  done
  sleep 40
  adb exec-out screencap -p > "$OUT/home_first.png" || true
}

: > "$OUT/table.md"
: > "$OUT/red.txt"
if [ "$MODE" = "perf" ]; then
  run_check perf python3 scripts/uitest/glint_perf_check.py --first --night
elif [ "$MODE" = "tablet" ]; then
  first_start
  run_check tablet python3 scripts/uitest/glint_tablet_check.py
elif [ "$MODE" = "long" ]; then
  first_start
  run_check long python3 scripts/uitest/glint_long_run.py --minutes "${GLINT_LONG_MINUTES:-150}"
else
  first_start
  run_check home python3 scripts/uitest/glint_home_check.py
  run_check movies python3 scripts/uitest/glint_pages_check.py movies
  run_check series python3 scripts/uitest/glint_pages_check.py series
  # The short walks (r7): Live TV, Search, Settings open, move and come back to Home.
  run_check live python3 scripts/uitest/glint_more_check.py live
  run_check search python3 scripts/uitest/glint_more_check.py search
  run_check settings python3 scripts/uitest/glint_more_check.py settings
  # The data check (fd14): what is wrong in the library, in counts, after the walks have filled it.
  run_check data python3 scripts/uitest/glint_data_check.py
fi
adb exec-out screencap -p > "$OUT/end.png" || true
# The leak finder (debug builds, DebugChecks): the screens the walks closed must be gone from memory.
if [ "$MODE" != "perf" ]; then
  adb shell am broadcast -a glint.test.LEAKS -p "$PKG" >/dev/null 2>&1 || true
  for _ in $(seq 90); do
    if grep -q "GlintLeak.*done:" "$OUT/logcat.txt"; then break; fi
    sleep 2
  done
fi
kill "$LOGCAT_PID" 2>/dev/null || true

# Only this app's crashes count (the emulator's own apps crash now and then too).
CRASHES=$(grep -A2 "FATAL EXCEPTION" "$OUT/logcat.txt" | grep -c "Process: $PKG" || true)
# The stall gate: the app stopped answering for seconds (the freeze on the owner's TV, 29 Nov). What
# the app's threads were doing then is kept with the job's files (logcat and the traces).
ANRS=$(grep -c "ANR in $PKG" "$OUT/logcat.txt" || true)
# Closed by the TV (usually for memory) while it was the app on screen; the checks' own closing
# of the app ("Killing ...: stop") does not say this.
LOST=$(grep -E "Process $PKG \(pid [0-9]+\) has died: *(fg|fore) *TOP" "$OUT/logcat.txt" | wc -l | tr -d ' ')
# A listening log that stopped would make all three counts 0 without meaning it.
if ! [ -s "$OUT/logcat.txt" ]; then echo "the TV's log was not recorded" >> "$OUT/red.txt"; fi
if [ "$CRASHES" != "0" ]; then echo "$CRASHES crashes" >> "$OUT/red.txt"; fi
if [ "$ANRS" != "0" ]; then
  echo "$ANRS times not responding (a freeze)" >> "$OUT/red.txt"
  grep -A4 "ANR in $PKG" "$OUT/logcat.txt" | head -40 > "$OUT/freezes.txt"
  adb bugreport "$OUT/bugreport.zip" >/dev/null 2>&1 || true
  echo "::error title=Glint $MODE test::the app froze $ANRS times: $(grep -m1 -A4 "ANR in $PKG" "$OUT/logcat.txt" | tr '\n' ' ' | cut -c1-300)"
fi
if [ "$LOST" != "0" ]; then
  echo "closed by the TV $LOST times while on screen" >> "$OUT/red.txt"
  echo "::error title=Glint $MODE test::closed by the TV $LOST times while on screen"
fi
# Told, not red yet (owner, 2 Dec: first the list, then a limit): leaks, slow work on the screen's thread, stalls.
grep -h "GlintLeak" "$OUT/logcat.txt" | sed 's/^.*GlintLeak *: //' | sort -u > "$OUT/leaks.txt" || true
grep -h "GlintStrict" "$OUT/logcat.txt" | sed 's/^.*GlintStrict *: //' | sort | uniq -c | sort -rn > "$OUT/strict.txt" || true
grep -h "GlintStall" "$OUT/logcat.txt" | sed 's/^.*GlintStall *: //' > "$OUT/stalls.txt" || true
if [ "$MODE" != "perf" ] && ! grep -q "^done:" "$OUT/leaks.txt"; then
  echo "::warning title=Glint $MODE test::the leak finder did not finish"
fi
{
  if [ -s "$OUT/red.txt" ]; then
    echo "### Red: what needs fixing"
    sed 's/^/- /' "$OUT/red.txt"
    echo ""
  fi
  if [ "$MODE" = "long" ]; then
    cat "$OUT/long.md" 2>/dev/null || echo "The long run did not write its numbers. See the job's log."
    echo ""
    echo "Crashes: $CRASHES · App not responding: $ANRS · Closed by the TV while on screen: $LOST"
  elif [ "$MODE" = "perf" ]; then
    cat "$OUT/perf.md" 2>/dev/null || echo "The speed test did not write its numbers. See the job's log."
    echo ""
    echo "Crashes: $CRASHES · App not responding: $ANRS · Closed by the TV while on screen: $LOST"
  else
    echo "## Glint Home, Movies and Series (emulator, 20,500 movies and 7,200 series, all made up)"
    echo ""
    echo "| Check | Passed | Failed | Time |"
    echo "|---|---|---|---|"
    cat "$OUT/table.md"
    echo ""
    echo "Crashes: $CRASHES · App not responding: $ANRS · Closed by the TV while on screen: $LOST"
    echo ""
    cat "$OUT/data.md" 2>/dev/null || echo "The data check did not write its table. See data.txt in the job's files."
    for name in home movies series data; do
      if grep -q '^FAIL ' "$OUT/$name.txt" 2>/dev/null; then
        echo ""
        echo "### $name: what failed"
        echo '```'
        grep '^FAIL ' "$OUT/$name.txt" | head -40
        echo '```'
      fi
    done
    echo ""
    echo "<details><summary>Every line</summary>"
    echo ""
    echo '```'
    cat "$OUT"/home.txt "$OUT"/movies.txt "$OUT"/series.txt "$OUT"/data.txt 2>/dev/null | grep -E '^(PASS|FAIL|WARN|   |\|)' || true
    echo '```'
    echo "</details>"
  fi
  echo ""
  echo "### Told, not red yet"
  echo "- Leaks: $(grep -c '^leak of' "$OUT/leaks.txt" || true) ($(grep '^done:' "$OUT/leaks.txt" | tail -1))"
  echo "- Places with slow work on the screen's thread: $(wc -l < "$OUT/strict.txt")"
  echo "- Screen thread busy over 1 s: $(wc -l < "$OUT/stalls.txt") times"
  echo '<details><summary>Which</summary>'
  echo ""
  echo '```'
  grep '^leak of' "$OUT/leaks.txt" | cut -c1-400 || true
  head -60 "$OUT/strict.txt" | cut -c1-300
  echo '```'
  echo '</details>'
} >> "$SUMMARY"
if [ "$CRASHES" != "0" ]; then
  echo "::error title=Glint $MODE test::$CRASHES crashes: $(grep -m1 -A3 'FATAL EXCEPTION' "$OUT/logcat.txt" | tr '\n' ' ' | cut -c1-300)"
fi

# Red when anything above was written down.
if [ -s "$OUT/red.txt" ]; then
  echo "Red:"; cat "$OUT/red.txt"
  exit 1
fi
exit 0
