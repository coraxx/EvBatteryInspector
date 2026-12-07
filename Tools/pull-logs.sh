#!/bin/zsh
# Copies the app's OBD logs and recordings from the paired iPhone into Logs/ (cable or same Wi-Fi).
set -e
cd "$(dirname "$0")/.."
DEVICE=$(xcrun devicectl list devices 2>/dev/null | awk '/physical/ && /iPhone/ && /available|connected/ {for(i=1;i<=NF;i++) if ($i ~ /^[0-9A-F]{8}-[0-9A-F]{16}$/) {print $i; exit}}')
[ -n "$DEVICE" ] || { echo "Kein erreichbares iPhone gefunden."; exit 1; }
TMP=$(mktemp -d)
xcrun devicectl device copy from --device "$DEVICE" --domain-type appDataContainer \
  --domain-identifier net.coraxx.EVBatteryInspector --source Documents --destination "$TMP" >/dev/null
mkdir -p Logs
find "$TMP" -name 'obd-log-*.txt' -exec cp -p {} Logs/ \;
mkdir -p Logs/Aufnahmen
find "$TMP" -name 'rec-*' -exec cp -p {} Logs/Aufnahmen/ \;
rm -rf "$TMP"
ls -lt Logs | head -6
