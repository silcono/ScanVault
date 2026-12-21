# ScanVault – Roadmap

Legende: ✅ implementiert und automatisiert getestet · 🟢 implementiert, Prüfung auf echtem Gerät/NAS nötig · 🟡 teilweise · ⬜ offen

Der jeweils aktuelle Stand steht in `docs/TESTBERICHT.md` und `docs/EINSCHRAENKUNGEN.md`.

## Meilenstein 1 – Scanner und lokale Dokumentenverwaltung
Stand 0.1.0: 🟢 Import ✅ im Emulator; Kamera-Scan und Bildfilter nur auf echtem Gerät prüfbar

- Scannen über ML Kit Document Scanner (Einzel, Mehrseiten, Stapel, Randerkennung, Auto-Auslösung, Perspektive, Zuschnitt, Drehen, Schatten-/Fleckenentfernung, Blitz, Galerie-Import)
- Import von Bildern und PDFs (auch über Teilen-Menü)
- Room-Datenbank, App-interner Speicher, Seiten umsortieren/hinzufügen/ersetzen/löschen
- Nicht-destruktive Bearbeitung (Filter, Helligkeit, Kontrast, Rotation, Zuschnitt)

## Meilenstein 2 – OCR, Benennung, PDF
Stand 0.1.0: ✅ Analyse, Benennung, Textebene (Unit-Tests + Emulator); OCR-Qualität an echten Belegen 🟢

- ML Kit OCR (gebündeltes Latin-Modell, offline)
- 0.1.9: eigenes OCR-Bild (Graustufen, Autokontrast, Schärfen, 3000 px), Wortboxen mit Konfidenz, Nachkorrektur O/l→0/1 in Zahlen, IBAN-Prüfsumme, unsichere Stellen im Editor markiert, „Text neu erkennen“
- Extraktion: Datum, Absender, Typ, Rechnungs-/Kunden-/Vertrags-/Bestellnummer, Betrag
- Regelbasierter Klassifizierer mit Konfidenz
- Dateinamen-Vorlagen mit Platzhaltern, Bereinigung, Kollisionsschutz
- Durchsuchbares PDF mit unsichtbarer Textebene, Qualitätsstufen, ein PDF oder je Seite ein PDF

## Meilenstein 3 – Paperless-ngx
Stand 0.1.0: ✅ gegen Mock-Server (Unit + Emulator); echtes Paperless, HTTPS/Pinning, Custom Fields 🟢

- Profile (URL, Port, HTTP/HTTPS, Token), Verbindungstest, API-Version
- Metadaten-Cache (Tags, Korrespondenten, Dokumententypen, Speicherpfade, Custom Fields)
- Upload über `/api/documents/post_document/`, Task-Prüfung, Dokument-ID, Link zur Weboberfläche
- Modus „Paperless klassifiziert“ / „App-Vorschlag“

## Meilenstein 4 – Offline-Warteschlange
Stand 0.1.0: ✅ Unit-Tests + Emulator (Prozess-Kill); Netzwechsel/VPN/Neustart 🟢

- Persistente Jobs pro Ziel, Statusmodell, Claiming, Backoff
- WorkManager (sofort + periodisch), Foreground-Fortschritt
- Netzwerk-Policy (Heimnetz, WLAN, VPN, Mobil, Laden, manuell) + echte Erreichbarkeitsprüfung
- Unklare Ergebnisse → Prüfung (Task, MD5, Dateiname) → ggf. manuelle Klärung
- Aufräumen erst nach bestätigter Archivierung

## Meilenstein 5 – NAS
Stand 0.1.0: 🟢 Uploader-Logik ✅ unit-getestet; SMB/SFTP/FTPS/FTP gegen echte NAS offen

- SMB 2/3 (smbj), SFTP (JSch), FTPS/FTP (Commons Net)
- Temp-Datei + Umbenennen, dynamische Pfade, Consume-Ordner

## Meilenstein 6 – Automatisierungsregeln
Stand 0.1.0: ✅ Regel-Engine unit-getestet; Editor-UI 🟢

- Bedingungen: Typ, Absender, Schlüsselwort · Aktionen: Ziele, Tags, Paperless-Typ, NAS-Pfad

## Meilenstein 7 – Design, Sicherheit, Komfort
Stand 0.1.0: 🟢 implementiert; Biometrie, Benachrichtigungen, Dunkelmodus auf Gerät prüfen; Mehrsprachigkeit 🟡

- Material 3, Grün-Akzent, Hell/Dunkel/System
- Keystore-Geheimnisse, Zertifikats-Pinning, biometrische Sperre
- Barcode/QR, Benachrichtigungen, Speicheranzeige, Aufbewahrungsdauer, Einstellungs-Export

## Meilenstein 8 – Tests und APK
Stand 0.1.0: ✅ 51 Unit-/Integrationstests, E2E im Emulator, signierte Release-APKs; Compose-UI-Tests ⬜

- Unit-Tests (core), Mock-Server-Tests (Paperless), Room-/Queue-Tests, APK-Build

## Später (nicht im ersten Wurf)
- Englische Oberfläche (Texte aus Compose-Code nach `strings.xml` verschieben, Entwurf in `docs/i18n/`)
- Netzwerk-Listener „zurück im Heim-WLAN“ für sofortigen Sync
- Compose-UI-Tests und instrumentierte Tests (Room-Migration)
- Zusätzliche Verschlüsselung lokal gespeicherter Dokumente (über die Android-Dateiverschlüsselung hinaus)
- PDF/A-Ausgabe mit Validierung (veraPDF)
- SSID-basierte Heimnetz-Erkennung (braucht Standortberechtigung)
- Eigener CameraX-Scanner als Alternative zu ML Kit (für Geräte ohne Play-Services)
