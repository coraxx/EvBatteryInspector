#!/bin/zsh
# Plays the logs in Logs/ and Tools/replay/ back through the vehicle files, without a car.
#   Tools/replay/run.sh          checks that the vehicle files still produce Tools/replay/expected.jsonl
#   Tools/replay/run.sh expect   rewrites expected.jsonl after an intended change (review the diff!)
# The Android unit tests check the same expected.jsonl, so both apps read cars the same way.
set -e
cd "$(dirname "$0")/../.."
MODE=${1:-check}
SRC=iOS/EVBatteryInspector
BIN=${TMPDIR:-/tmp}/evbi-replay
swiftc -O -swift-version 5 -o $BIN Tools/replay/main.swift $SRC/OBD/ELMClient.swift \
  $SRC/Model/BatterySnapshot.swift $SRC/Vehicles/VehicleProfile.swift $SRC/Vehicles/VehicleDefinition.swift \
  $SRC/Vehicles/TeslaProfile.swift $SRC/OBD/SimulatedTransport.swift $SRC/Localization/L.swift 2>&1 | grep -v "warning" || true
[ -x $BIN ] || exit 1
LOGS=(Logs/obd-log-*.txt Tools/replay/obd-log-*.txt)
case $MODE in
  expect) $BIN expect vehicles $LOGS -AppleLocale de_DE > Tools/replay/expected.jsonl
          echo "$(wc -l < Tools/replay/expected.jsonl | tr -d ' ') readings written to Tools/replay/expected.jsonl" ;;
  check)  if $BIN expect vehicles $LOGS -AppleLocale de_DE | diff Tools/replay/expected.jsonl - > ${TMPDIR:-/tmp}/evbi-replay.diff; then
            echo "OK: the vehicle files reproduce Tools/replay/expected.jsonl."
          else
            echo "Readings differ from Tools/replay/expected.jsonl:"; head -20 ${TMPDIR:-/tmp}/evbi-replay.diff; exit 1
          fi ;;
esac
