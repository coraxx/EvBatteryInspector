#!/bin/zsh
# Plays the logs in Logs/, Tools/replay/ and the sample logs in vehicles/ back through the vehicle
# files, without a car.
#   Tools/replay/run.sh          checks that the vehicle files still produce Tools/replay/expected.jsonl
#   Tools/replay/run.sh expect   rewrites expected.jsonl after an intended change (review the diff!)
# The Android unit tests check the same expected.jsonl, so both apps read cars the same way.
# It also writes the car report from Tools/replay/report-fixture.json and compares it with
# report-expected.md; Android checks the same file, so both apps send identical reports.
set -e
cd "$(dirname "$0")/../.."
MODE=${1:-check}
SRC=iOS/EVBatteryInspector
BIN=${TMPDIR:-/tmp}/evbi-replay
swiftc -O -swift-version 5 -o $BIN Tools/replay/main.swift $SRC/OBD/ELMClient.swift \
  $SRC/Model/BatterySnapshot.swift $SRC/Vehicles/VehicleProfile.swift $SRC/Vehicles/VehicleDefinition.swift \
  $SRC/Vehicles/TeslaProfile.swift $SRC/OBD/SimulatedTransport.swift $SRC/Localization/L.swift \
  $SRC/Model/ReportText.swift 2>&1 | grep -v "warning" || true
[ -x $BIN ] || exit 1
LOGS=(Logs/obd-log-*.txt Tools/replay/obd-log-*.txt vehicles/obd-log-*.txt)
case $MODE in
  expect) $BIN expect vehicles $LOGS -AppleLocale de_DE > Tools/replay/expected.jsonl
          echo "$(wc -l < Tools/replay/expected.jsonl | tr -d ' ') readings written to Tools/replay/expected.jsonl"
          $BIN report Tools/replay/report-fixture.json > Tools/replay/report-expected.md
          $BIN report Tools/replay/report-fixture.json 3000 | shasum -a 256 | cut -c1-64 > Tools/replay/report-expected-long.sha256
          $BIN report Tools/replay/report-fixture-other.json > Tools/replay/report-expected-other.md
          echo "Report texts written to Tools/replay/report-expected*.md (and the long one's hash)" ;;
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
          python3 Tools/readme-badges.py --check || exit 1 ;;
esac
