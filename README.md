# ScanVault

**Deutsch** · [English](README.en.md)

Dokumentenscanner für Android: scannen, offline per OCR auswerten, automatisch benennen, als durchsuchbare PDF ablegen und zuverlässig an **Paperless-ngx** und/oder eine **NAS** (SMB, SFTP, FTPS, FTP) übertragen.

ScanVault arbeitet *local-first*: kein Konto, keine Cloud, keine Werbung, kein Tracking. Dokumente verlassen das Handy nur in Richtung deiner eigenen Server.

Version 0.1.8 · Paket `de.scanvault` · Android 8.0+ (API 26) · Oberfläche auf Deutsch

<p>
  <img src="docs/screenshots/start.png" width="180" alt="Startseite">
  <img src="docs/screenshots/editor.png" width="180" alt="Dokument bearbeiten">
  <img src="docs/screenshots/erkennung.png" width="180" alt="Erkannte Angaben">
  <img src="docs/screenshots/dokumente.png" width="180" alt="Dokumentliste">
  <img src="docs/screenshots/einstellungen.png" width="180" alt="Einstellungen">
</p>

## Wozu?

Papierpost landet meist als Foto irgendwo in der Galerie. ScanVault macht daraus in einem Schritt eine saubere, durchsuchbare PDF mit sinnvollem Namen (z. B. `2026-12-15_Musterfirma_Rechnung.pdf`) und schiebt sie automatisch in dein Archiv. Bist du nicht zu Hause, wartet der Upload in einer Warteschlange, bis der Server wieder erreichbar ist.

## Funktionen

| Bereich | Inhalt |
|---|---|
| Scannen | ML Kit Document Scanner: Randerkennung, Auto-Auslösung, Perspektivkorrektur. Einzelseite, mehrseitig, Stapelscan. Import von Bildern und PDFs, Teilen an die App. |
| Bearbeiten | Drehen, Zuschneiden (4 Eckpunkte), Filter (Original, Farbe, Graustufen, Schwarz-Weiß), Helligkeit/Kontrast, Schatten reduzieren, Seiten sortieren und aufteilen. Nicht destruktiv. |
| OCR | Offline auf dem Gerät. Erkennt Datum, Absender, Dokumenttyp (11 Klassen), Rechnungs-, Kunden-, Vertrags- und Bestellnummer, Betrag. Unsichere Werte werden markiert, nichts wird erfunden. |
| Dateinamen | Vorlage mit Platzhaltern `{Datum} {Absender} {Typ} {Rechnungsnr} {Nr} {Jahr} {Monat} …`, nie überschreiben (`_2`, `_3`). |
| PDF | Unsichtbare OCR-Textebene (durchsuchbar, kopierbar), drei Qualitätsstufen. |
| Paperless-ngx | Mehrere Profile, Verbindungstest, Tags, Korrespondenten, Typen, Speicherpfade, benutzerdefinierte Felder. Erfolg erst nach bestätigtem Paperless-Task. API v9 und v10. |
| NAS | SMB 2/3, SFTP (Passwort/Schlüssel, Host-Key-Prüfung), FTPS, FTP. Unterordner nach Vorlage, Consume-Ordner-Modus. |
| Warteschlange | Übersteht App-Ende und Neustart, prüft die echte Erreichbarkeit, Netzwerkregeln (Heimnetz, VPN, mobil, nur beim Laden), Duplikatprüfung. |
| Regeln | Nach Typ, Absender oder Schlüsselwort automatisch Ziele und Tags setzen. |
| Sicherheit | Tokens und Passwörter verschlüsselt im Android Keystore (AES-256-GCM), App-Sperre per Biometrie, kein Cloud-Backup, Zertifikats-Pinning für selbstsignierte Zertifikate. |

Was getestet ist: [docs/TESTBERICHT.md](docs/TESTBERICHT.md) · Was (noch) nicht geht: [docs/EINSCHRAENKUNGEN.md](docs/EINSCHRAENKUNGEN.md)

## Installation

ScanVault gibt es nicht im Play Store. Fertige APKs liegen unter [Releases](../../releases).

| Datei | Für |
|---|---|
| `ScanVault-<version>-arm64-v8a.apk` | fast alle aktuellen Smartphones (**empfohlen**) |
| `ScanVault-<version>-armeabi-v7a.apk` | ältere 32-Bit-Geräte |
| `ScanVault-<version>-universal.apk` | wenn du unsicher bist; läuft überall (größer) |

1. APK aufs Handy laden und antippen.
2. Android fragt einmalig, ob die Quelle (z. B. Browser oder „Dateien“) Apps installieren darf: erlauben.
3. Beim ersten Scan lädt Google Play-Dienste das Scanner-Modul (einige MB). Danach läuft alles offline.

Updates: neue APK einfach darüber installieren.

## Einrichtung

1. **Ziel anlegen:** *Einstellungen → Paperless* bzw. *NAS* → Profil anlegen → *Verbindung testen*.
   Schritt für Schritt: [Paperless einrichten](docs/PAPERLESS_EINRICHTUNG.md) · [NAS einrichten](docs/NAS_EINRICHTUNG.md)
2. **Standardziel wählen**, optional **Regeln** anlegen (z. B. „Typ = Rechnung → Paperless, Tag *Rechnung*“).
3. **Netzwerkregel festlegen:** z. B. nur im Heimnetz oder auch über VPN.
4. **Scannen:** auf der Startseite *Scannen* antippen, Ergebnis prüfen, *Speichern & hochladen*.

## Selbst bauen

Voraussetzung: [Android Studio](https://developer.android.com/studio) (enthält JDK und Android SDK).

```powershell
git clone <repo-url> ScanVault
cd ScanVault
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat testDebugUnitTest      # Tests
.\gradlew.bat assembleDebug          # Debug-APKs (Paket de.scanvault.debug)
.\gradlew.bat assembleRelease        # Release-APKs
```

Unter macOS/Linux `./gradlew` statt `.\gradlew.bat` und `JAVA_HOME` entsprechend setzen. Ausgabe: `app/build/outputs/apk/<debug|release>/`.

### Eigene Release-Signatur

Ohne Signaturdatei entstehen unsignierte Release-APKs. Für signierte Builds einen eigenen Schlüssel erzeugen:

```powershell
keytool -genkeypair -v -keystore scanvault-release.jks -alias scanvault -keyalg RSA -keysize 4096 -validity 10000
```

und daneben eine `keystore.properties` anlegen:

```
storeFile=scanvault-release.jks
storePassword=…
keyAlias=scanvault
keyPassword=…
```

Beide Dateien sind per `.gitignore` ausgeschlossen. **Gut sichern:** Ohne denselben Schlüssel lassen sich Updates nicht über eine installierte App spielen.

## Aufbau

Details in [ARCHITECTURE.md](ARCHITECTURE.md), Fahrplan in [ROADMAP.md](ROADMAP.md).

```
app/src/main/java/de/scanvault/
  core/        reine Kotlin-Logik: Textanalyse, Benennung, Regeln, Sync-Policy (unit-getestet)
  data/        Room-Datenbank, Einstellungen, Dateiablage
  security/    Keystore-Verschlüsselung, TLS-Pinning
  scan/ ocr/ pdf/   Bildverarbeitung, ML Kit OCR, PDF mit Textebene
  transfer/    Paperless-Client (OkHttp), NAS-Clients (smbj, JSch, commons-net)
  sync/        Warteschlange (Zustandsautomat), WorkManager
  ui/          Jetpack Compose
```

Technik: Kotlin, Jetpack Compose, Room, WorkManager, ML Kit, PdfBox-Android, OkHttp.

## Lizenz

[MIT](LICENSE) © 2026 grafs. Nutzung auf eigenes Risiko, ohne Gewähr.
