#!/bin/zsh
# Plays the logs in Logs/, Tools/replay/ and the sample logs in vehicles/ back through the vehicle
# files, without a car.
#   Tools/replay/run.sh          checks that the vehicle files still produce Tools/replay/expected.jsonl
#   Tools/replay/run.sh expect   rewrites expected.jsonl after an intended change (review the diff!)
# The Android unit tests check the same expected.jsonl, so both apps read cars the same way.
# It also writes the car report from Tools/replay/report-fixture.json and compares it with
# report-expected.md; Android checks the same file, so both apps send identical reports.
# From the recordings it checks the charges (charge-expected.txt) and the distance, acceleration
# and altitude climb of each drive (drive-expected.txt), which Android must find identically.
# The arrival forecast for a made-up route (forecast/route-fixture.json) and the points and segments of
# a made-up route line (forecast/route-geometry.json) must match forecast-expected.txt.
# The battery check of made-up cars (check/cases.json) must match check-expected.txt.
set -e
cd "$(dirname "$0")/../.."
MODE=${1:-check}
SRC=iOS/EVBatteryInspector
BIN=${TMPDIR:-/tmp}/evbi-replay
# A binary left from an earlier run must not hide a compile error.
rm -f $BIN
swiftc -O -swift-version 5 -o $BIN Tools/replay/main.swift $SRC/OBD/ELMClient.swift \
  $SRC/Model/BatterySnapshot.swift $SRC/Vehicles/VehicleProfile.swift $SRC/Vehicles/VehicleDefinition.swift \
  $SRC/Vehicles/TeslaProfile.swift $SRC/OBD/SimulatedTransport.swift $SRC/Localization/L.swift \
  $SRC/Model/ReportText.swift $SRC/Model/Recording.swift $SRC/Model/ChargeAnalysis.swift \
  $SRC/Model/ArrivalForecast.swift $SRC/Model/Garage.swift $SRC/Model/BatteryCheck.swift 2>&1 | grep -v "warning" || true
[ -x $BIN ] || exit 1
LOGS=(Logs/obd-log-*.txt Tools/replay/obd-log-*.txt vehicles/obd-log-*.txt)
# Recordings for the charge analysis: the real ones and two made-up ones (Tools/replay/charge/).
RECS=(Logs/Aufnahmen/*.meta.json Tools/replay/charge/*.meta.json)
FORECAST=Tools/replay/forecast/route-fixture.json
GEOMETRY=Tools/replay/forecast/route-geometry.json
POSITIONS=Tools/replay/location/positions.jsonl
CHECKS=Tools/replay/check/cases.json
case $MODE in
  expect) $BIN expect vehicles $LOGS -AppleLocale de_DE > Tools/replay/expected.jsonl
          echo "$(wc -l < Tools/replay/expected.jsonl | tr -d ' ') readings written to Tools/replay/expected.jsonl"
          $BIN report Tools/replay/report-fixture.json > Tools/replay/report-expected.md
          $BIN report Tools/replay/report-fixture.json 3000 | shasum -a 256 | cut -c1-64 > Tools/replay/report-expected-long.sha256
          $BIN report Tools/replay/report-fixture-other.json > Tools/replay/report-expected-other.md
          echo "Report texts written to Tools/replay/report-expected*.md (and the long one's hash)"
          $BIN charge $RECS > Tools/replay/charge-expected.txt
          echo "$(grep -vc 'none$' Tools/replay/charge-expected.txt) charges written to Tools/replay/charge-expected.txt"
          $BIN drive $RECS > Tools/replay/drive-expected.txt
          echo "$(wc -l < Tools/replay/drive-expected.txt | tr -d ' ') drives written to Tools/replay/drive-expected.txt"
          { $BIN forecast vehicles $FORECAST; $BIN route $GEOMETRY; } > Tools/replay/forecast-expected.txt
          $BIN positions $POSITIONS > Tools/replay/location-expected.txt
          $BIN check $CHECKS > Tools/replay/check-expected.txt
          echo "$(wc -l < Tools/replay/check-expected.txt | tr -d ' ') battery checks written to Tools/replay/check-expected.txt"
          echo "$(wc -l < Tools/replay/forecast-expected.txt | tr -d ' ') forecasts written to Tools/replay/forecast-expected.txt" ;;
  check)  if $BIN expect vehicles $LOGS -AppleLocale de_DE | diff Tools/replay/expected.jsonl - > ${TMPDIR:-/tmp}/evbi-replay.diff; then
            echo "OK: the vehicle files reproduce Tools/replay/expected.jsonl."
          else
            echo "Readings differ from Tools/replay/expected.jsonl:"; head -20 ${TMPDIR:-/tmp}/evbi-replay.diff; exit 1
          fi
          if $BIN report Tools/replay/report-fixture.json | diff Tools/replay/report-expected.md - > ${TMPDIR:-/tmp}/evbi-report.diff; then
            echo "OK: the report text matches Tools/replay/report-expected.md."
          else
            echo "Report text differs from Tools/replay/report-expected.md:"; head -20 ${TMPDIR:-/tmp}/evbi-report.diff; exit 1
          fi
          if $BIN report Tools/replay/report-fixture-other.json | diff Tools/replay/report-expected-other.md - > ${TMPDIR:-/tmp}/evbi-report.diff; then
            echo "OK: the report for an unlisted car matches Tools/replay/report-expected-other.md."
          else
            echo "Report text differs from Tools/replay/report-expected-other.md:"; head -20 ${TMPDIR:-/tmp}/evbi-report.diff; exit 1
          fi
          if [ "$($BIN report Tools/replay/report-fixture.json 3000 | shasum -a 256 | cut -c1-64)" = "$(cat Tools/replay/report-expected-long.sha256)" ]; then
            echo "OK: the shortened long report matches Tools/replay/report-expected-long.sha256."
          else
            echo "The long report (raw lines x3000) differs from Tools/replay/report-expected-long.sha256"; exit 1
          fi
          if $BIN charge $RECS | diff Tools/replay/charge-expected.txt - > ${TMPDIR:-/tmp}/evbi-charge.diff; then
            echo "OK: the charges found in the recordings match Tools/replay/charge-expected.txt."
          else
            echo "Charges differ from Tools/replay/charge-expected.txt:"; head -20 ${TMPDIR:-/tmp}/evbi-charge.diff; exit 1
          fi
          if $BIN drive $RECS | diff Tools/replay/drive-expected.txt - > ${TMPDIR:-/tmp}/evbi-drive.diff; then
            echo "OK: distance, acceleration and climb match Tools/replay/drive-expected.txt."
          else
            echo "Drives differ from Tools/replay/drive-expected.txt:"; head -20 ${TMPDIR:-/tmp}/evbi-drive.diff; exit 1
          fi
          if { $BIN forecast vehicles $FORECAST; $BIN route $GEOMETRY; } | diff Tools/replay/forecast-expected.txt - > ${TMPDIR:-/tmp}/evbi-forecast.diff; then
            echo "OK: the arrival forecast matches Tools/replay/forecast-expected.txt."
          else
            echo "Forecast differs from Tools/replay/forecast-expected.txt:"; head -20 ${TMPDIR:-/tmp}/evbi-forecast.diff; exit 1
          fi
          if $BIN positions $POSITIONS | diff Tools/replay/location-expected.txt - > ${TMPDIR:-/tmp}/evbi-location.diff; then
            echo "OK: positions and sharing without them match Tools/replay/location-expected.txt."
          else
            echo "Positions differ from Tools/replay/location-expected.txt:"; head -20 ${TMPDIR:-/tmp}/evbi-location.diff; exit 1
          fi
          if $BIN check $CHECKS | diff Tools/replay/check-expected.txt - > ${TMPDIR:-/tmp}/evbi-check.diff; then
            echo "OK: the battery check matches Tools/replay/check-expected.txt."
          else
            echo "Battery check differs from Tools/replay/check-expected.txt:"; head -20 ${TMPDIR:-/tmp}/evbi-check.diff; exit 1
          fi
          python3 Tools/readme-badges.py --check || exit 1 ;;
esac
