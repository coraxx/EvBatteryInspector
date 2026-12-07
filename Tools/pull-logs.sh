#!/bin/zsh
# Copies the app's OBD logs and recordings from the paired iPhone (cable or same Wi-Fi).
#
# The raw files contain the full VIN, so they go to a private folder outside this repository
# (EVBI_RAW_LOGS, default ~/EvBatteryInspector-raw-logs). Only an anonymised copy is written
# into Logs/ here, through Tools/anonymize-logs.py.
set -e
cd "$(dirname "$0")/.."
REPO=$PWD
RAW="${EVBI_RAW_LOGS:-$HOME/EvBatteryInspector-raw-logs}"
mkdir -p "$RAW/Aufnahmen"
RAW=$(cd "$RAW" && pwd)
case "$RAW/" in
  "$REPO"/*) echo "EVBI_RAW_LOGS must be outside the repository."; exit 1 ;;
esac

DEVICE=$(xcrun devicectl list devices 2>/dev/null | awk '/physical/ && /iPhone/ && /available|connected/ {for(i=1;i<=NF;i++) if ($i ~ /^[0-9A-F]{8}-[0-9A-F]{16}$/) {print $i; exit}}')
[ -n "$DEVICE" ] || { echo "No reachable iPhone found."; exit 1; }
TMP=$(mktemp -d)
xcrun devicectl device copy from --device "$DEVICE" --domain-type appDataContainer \
  --domain-identifier net.coraxx.EVBatteryInspector --source Documents --destination "$TMP" >/dev/null
find "$TMP" -name 'obd-log-*.txt' -exec cp -p {} "$RAW/" \;
find "$TMP" -name 'rec-*' -exec cp -p {} "$RAW/Aufnahmen/" \;
rm -rf "$TMP"
echo "Raw logs: $RAW"

python3 -I Tools/anonymize-logs.py "$RAW" Logs
ls -lt Logs | head -6
