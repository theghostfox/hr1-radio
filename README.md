# hr1 Radio (Android)

Eine minimalistische Ein-Zweck-Radio-App für Android (Kotlin, Jetpack Compose & AndroidX Media3).
Ein einziger großer Knopf startet und stoppt den offiziellen Livestream von **hr1** – inklusive stabiler Hintergrundwiedergabe bei ausgeschaltetem Bildschirm.

## Funktionen
- **Ein einziger großer Start/Stopp-Knopf** mit haptischem Feedback, Doppelklick-Schutz und klarer Statusanzeige
- **Hintergrundwiedergabe (`MediaSessionService`)** mit Sperrbildschirm- und Bluetooth-Steuerung
- **Automatischer Audio-Fokus** (pausiert bei eingehenden Anrufen oder beim Abziehen von Kopfhörern)
- **Automatische Wiederverbindung**: wartet bei Funklöchern bis zu 9 Minuten auf die Rückkehr des Netzes und versucht zuerst wieder den besten Stream, erst danach die Fallbacks (`high` → `128` → `low`)
- **Immer live**: Nach einer längeren Pause geht es mit dem aktuellen Programm weiter, nicht mit dem alten Puffer
- **Play-Taste am Bluetooth-Gerät** startet das Radio auch nach einem Stopp wieder
- **Sleep-Timer** (15 bis 90 Minuten) mit sanftem Ausblenden, sichtbar während das Radio läuft
- **Fertige GitHub Actions Pipeline** zum automatischen Bauen der installierbaren `.apk`

## Lokal bauen (Android Studio)
1. Projektordner in **Android Studio** öffnen.
2. Warten, bis Gradle die Abhängigkeiten heruntergeladen hat.
3. Über **Build → Build Bundle(s) / APK(s) → Build APK(s)** die APK erzeugen oder direkt per USB/ADB auf dem Smartphone starten.
