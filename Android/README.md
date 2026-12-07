# EV Battery Inspector – Android

Native Android-Version (Kotlin, Jetpack Compose) der iOS-App in `../iOS`. Gleiche Fahrzeugprofile,
gleiche Bildschirme (ohne CarPlay), gleiche Datei-Formate für Protokolle, Aufnahmen und den Verlauf.

## Bauen

Android Studio: den Ordner `Android/` öffnen und auf Run drücken.

Kommandozeile:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew assembleRelease
```

Die APK liegt dann unter `app/build/outputs/apk/release/`, benannt nach Version und Build,
z. B. `EVBatteryInspector-2026.12.0-32-release.apk`. Lokal ist sie mit dem Debug-Schlüssel signiert
und kann zum Testen verschickt und installiert werden (auf dem Handy „Installation aus unbekannten
Quellen“ für die App erlauben, mit der die Datei geöffnet wird). Updates müssen vom selben Mac
gebaut sein, sonst lehnt Android sie wegen der anderen Signatur ab.

Die APKs auf GitHub sind mit dem Release-Schlüssel signiert: Ein Versions-Tag baut sie in
GitHub Actions (`.github/workflows/android-release.yml`), siehe [RELEASING.md](../RELEASING.md).
Wer vorher eine selbst gebaute APK hatte, muss sie einmal deinstallieren.

## Unterschiede zu iOS

- Bluetooth klassisch (SPP): OBDLink MX+ und normale ELM327-Dongles. Sie werden in den
  Android-Bluetooth-Einstellungen gekoppelt und im Tab „Verbindung“ ausgewählt. Kein MFi nötig.
- Bluetooth LE: OBDLink CX, Veepeak BLE, vLinker und ähnliche. Nicht koppeln, sondern im Tab
  „Verbindung“ unter Adapter „Bluetooth LE“ wählen und suchen. Bisher nur im Emulator geprüft,
  noch nicht mit echtem Dongle.
- Tesla-Profil: braucht einen OBDLink (STN-Chip), weil es mit STM/STFAP mithört.
- Hintergrund: Während einer Sitzung läuft ein Vordergrund-Dienst mit Benachrichtigung, damit die
  Aufnahme bei gesperrtem Bildschirm weiterläuft. Antwortet das Auto im Hintergrund 2 Minuten nicht,
  endet die Sitzung wie auf iOS.
- Dateien: Protokolle, `Aufnahmen/` und `Fahrzeuge/` liegen unter
  `Android/data/net.coraxx.evbatteryinspector/files`. Abholen per USB:
  `adb pull /sdcard/Android/data/net.coraxx.evbatteryinspector/files ./Logs/android`
- Android Auto statt CarPlay (`car/`): dieselben Tabs Laden, Akku, Zellen und Verbindung, Kategorie
  POI. Mit einer APK von GitHub zeigt Android Auto die App erst nach „Unbekannte Quellen“ in den
  Android-Auto-Entwicklereinstellungen (Anleitung im README im Hauptordner).

## Testen ohne Auto

```bash
adb shell am start -n net.coraxx.evbatteryinspector/.ui.MainActivity --ez demo true --es profile ec3
```

Profile: `ec3`, `meb`, `ecmp`, `tesla`.

## Fahrzeugprofile

Die Fahrzeuge stehen als JSON in `../vehicles/` und werden als Assets eingebunden; beide Apps lesen
dieselben Dateien. `vehicles/VehicleDefinition.kt` entspricht `VehicleDefinition.swift` auf iOS.

`./gradlew testDebugUnitTest` spielt die Logs aus `../Logs/` ab und prüft, dass Android genau
dieselben Werte liest wie iOS (`../Tools/replay/expected.jsonl`).
