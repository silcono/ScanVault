# ScanVault – Architektur

Stand: 2026-12-18

## Ziele und Leitlinien

1. **Local-first.** Scannen, OCR, Benennung und PDF-Erzeugung laufen vollständig auf dem Gerät. Netzwerk wird nur für die Übertragung an die eigenen Ziele (Paperless-ngx, NAS) benutzt.
2. **Keine Datenverluste.** Jedes Dokument liegt zuerst lokal im App-Speicher. Die Upload-Warteschlange steht in Room (SQLite) und übersteht App-Ende, Prozess-Kill und Neustart. Lokale Dateien werden erst nach bestätigter Archivierung gelöscht.
3. **Keine Doppel-Uploads.** Unklare Ergebnisse werden geprüft (Paperless: Task-ID, MD5-Prüfsumme, Dateiname), statt blind zu wiederholen.
4. **Ehrlichkeit.** Unsichere OCR-Ergebnisse werden als unsicher markiert; fehlende Daten bleiben leer.

## Technologie

| Bereich | Wahl | Lizenz |
|---|---|---|
| Sprache/UI | Kotlin 2.5, Jetpack Compose (BOM 2026.12), Material 3 | Apache 2.0 |
| Build | Gradle 9.9 (Kotlin DSL), AGP 9.5, Version Catalog | Apache 2.0 |
| Persistenz | Room 2.8 (Dokumente, Seiten, Jobs, Profile, Regeln, Metadaten-Cache), DataStore (Einstellungen) | Apache 2.0 |
| Hintergrund | WorkManager 2.12 (`SyncWorker`, periodisch + sofort) | Apache 2.0 |
| Scanner | Google ML Kit Document Scanner (Play-Services, on-device) | ML Kit Terms |
| OCR | ML Kit Text Recognition (Latin, **gebündeltes Modell**, offline ab Installation) | ML Kit Terms |
| Barcodes | ML Kit Barcode Scanning (gebündelt) | ML Kit Terms |
| PDF | PdfBox-Android 2.0.27 (unsichtbare Textebene) | Apache 2.0 |
| HTTP | OkHttp 5 + kotlinx.serialization | Apache 2.0 |
| SMB | smbj 0.15 (SMB 2/3) | Apache 2.0 |
| SFTP | JSch (mwiede-Fork) | BSD |
| FTP/FTPS | Apache Commons Net 3.13 | Apache 2.0 |
| Biometrie | androidx.biometric | Apache 2.0 |

Bewusst **nicht** verwendet: Hilt/Dagger (manuelle DI über `AppContainer` reicht und hält den Build schlank), Retrofit (die Paperless-API ist klein; OkHttp direkt ist transparenter für Multipart, Versions-Header und Fehlerauswertung), Cloud-Dienste jeglicher Art.

## Schichten und Pakete

```
de.scanvault
├── ScanVaultApp / AppContainer      manuelle Dependency Injection
├── core/                            reine Kotlin-Logik, ohne Android-Abhängigkeiten, vollständig unit-getestet
│   ├── extraction/                  OCR-Textanalyse: Datum, Beträge, Nummern, Absender, Dokumententyp
│   ├── naming/                      Dateinamen-Vorlagen, Bereinigung, Kollisionsvermeidung, dynamische Pfade
│   ├── rules/                       Automatisierungsregeln (Bedingungen → Aktionen)
│   └── sync/                        Statusmodell, Backoff, Netzwerk-Policy-Entscheidung
├── data/
│   ├── db/                          Room: Entities, DAOs, Converter, Migrationen
│   ├── files/                       DocumentStorage: App-interner Speicher, SHA-256/MD5
│   ├── settings/                    DataStore-Einstellungen, Export/Import (ohne Geheimnisse)
│   └── repo/                        DocumentRepository, ProfileRepository, RuleRepository
├── security/                        SecretStore (Android Keystore, AES-256-GCM), TrustStore (Zertifikats-Pins)
├── scan/                            ML-Kit-Scanner-Anbindung, Import (Bilder/PDF), Bildfilter (nicht-destruktiv)
├── ocr/                             OcrEngine (ML Kit), BarcodeEngine
├── pdf/                             PdfBuilder (Bilder + unsichtbare OCR-Textebene, Qualitätsstufen)
├── transfer/
│   ├── paperless/                   PaperlessClient (REST), Metadaten-Sync, Task-Prüfung
│   ├── smb/ sftp/ ftp/              TransferClient-Implementierungen mit Temp-Datei + Umbenennen
│   └── TransferClient               gemeinsame Schnittstelle (test, upload, exists)
├── sync/                            SyncWorker, SyncScheduler, NetworkMonitor, Reachability, Notifications
└── ui/                              Compose: Theme, Navigation, Screens + ViewModels
```

`core` enthält keine Android-Imports. Diese Logik ist mit schnellen JVM-Unit-Tests abgedeckt.

## Datenmodell (Room)

- `documents` – id, Titel, Dateiname, Status, Typ, Absender, Dokumentdatum, Beträge/Nummern, OCR-Text, Konfidenz, SHA-256, MD5, `sourceSha256`, PDF-Pfad, Zeitstempel, `needsReview`. Schema-Version 2 (Auto-Migration 1→2, Schemas unter `app/schemas/`).
- `pages` – documentId, Position, Originalbild (unverändert), Filter, Rotation, Zuschnitt (4 Punkte, normiert), OCR-Text pro Seite, Barcodes.
- `upload_jobs` – documentId, Zieltyp (PAPERLESS/SMB/SFTP/FTPS/FTP), Profil-ID, Status, Versuche, `nextAttemptAt`, Fortschritt, Fehler, Paperless-Task-ID, Paperless-Dokument-ID, Remote-Pfad, `claimedAt`, Paperless-Metadaten (JSON).
- `paperless_profiles`, `nas_profiles` – Verbindungsdaten; **Geheimnisse liegen nicht im Klartext**, sondern als Keystore-verschlüsselter Blob.
- `paperless_meta` – lokaler Cache von Tags, Korrespondenten, Dokumententypen, Speicherpfaden und benutzerdefinierten Feldern je Profil.
- `rules` – Automatisierungsregeln als JSON-Definition.

## Upload-Zustandsautomat (pro Ziel)

```
LOCAL_SAVED ─(Ziel zugeordnet)→ WAITING_FOR_CONNECTION ─(Policy ok + Server erreichbar)→ READY
READY → UPLOADING → (Paperless) PROCESSING → ARCHIVED
                  → (NAS)       ARCHIVED (nach Größenprüfung + Umbenennen)
UPLOADING ─(Fehler, wiederholbar)→ FAILED (mit nextAttemptAt, exponentieller Backoff) → READY …
UPLOADING ─(Prozess-Kill / Timeout nach Senden)→ Prüfung → ARCHIVED | PROCESSING | READY | MANUAL_REVIEW
PROCESSING ─(Paperless meldet FAILURE)→ FAILED bzw. ARCHIVED (Duplikat bereits vorhanden → MANUAL_REVIEW)
FAILED ─(nicht wiederholbar: 401/403, ungültige Konfiguration)→ MANUAL_REVIEW
```

Der Dokumentstatus ist die Zusammenfassung aller Ziel-Jobs (schlechtester Zustand gewinnt).

### Schutz vor Doppel-Uploads

1. **Claiming:** Ein Job wird per `UPDATE … WHERE status IN (READY, FAILED) AND id = ?` atomar auf `UPLOADING` gesetzt. Nur wer die Zeile ändert, lädt hoch. `SyncWorker` läuft zusätzlich als *unique work*.
2. **Paperless, unklares Ergebnis** (Verbindungsabbruch nach dem Senden, Prozess-Kill während `UPLOADING`):
   1. Task-ID bekannt → `/api/tasks/?task_id=` abfragen.
   2. Sonst Dokument per MD5 (`/api/documents/?checksum__iexact=`) suchen – Paperless speichert die MD5 des Originals.
   3. Sonst Tasks nach Dateiname durchsuchen.
   4. Ergebnis eindeutig negativ (keine Spur auf dem Server) → neuer Versuch. Nicht eindeutig → `MANUAL_REVIEW`, Nutzer entscheidet („Erneut hochladen“ / „Als erledigt markieren“).
3. **NAS:** Upload in `.<name>.part`, danach Größenvergleich und Umbenennen. Existiert die Zieldatei bereits mit gleicher Größe aus *diesem* Job (Name im Job gespeichert), gilt der Upload als erledigt. Fremde Dateien mit gleichem Namen werden nie überschrieben, stattdessen `_2`, `_3` …
4. **Lokal:** SHA-256 jedes erzeugten PDFs **und** `sourceSha256` über die Original-Seitenbilder (der PDF-Hash allein reicht nicht, weil PDF-Metadaten/Zeitstempel ihn bei jeder Erzeugung ändern). Treffer → Hinweis „Mögliches Duplikat“ im Editor.

## Synchronisierung

- `SyncScheduler` reiht `SyncWorker` als *unique* One-Time-Work (sofort, z. B. nach Scan oder „Jetzt synchronisieren“) und als periodische Arbeit (15 min, Minimum von WorkManager) ein. WorkManager persistiert beides über Neustarts.
- WorkManager-Constraints spiegeln die Policy grob (Netz verbunden, ggf. nicht getaktet, ggf. Laden). Die feine Entscheidung trifft `SyncPolicyEvaluator` im Worker anhand der `NetworkCapabilities` (WLAN/Ethernet/VPN/Mobil).
- **Erreichbarkeit:** Vor jedem Ziel wird der Server tatsächlich geprüft (Paperless: `GET /api/` mit Token; NAS: TCP-Verbindung zum Port). Ein beliebiges WLAN reicht nicht.
- **„Nur Heimnetz“** = WLAN/Ethernet ohne VPN **und** Ziel unter seiner (lokalen) Adresse erreichbar. Eine SSID-Prüfung bräuchte die Standortberechtigung; sie ist bewusst nicht eingebaut (siehe Einschränkungen).
- Während des Uploads läuft der Worker als Foreground-Service (`dataSync`) mit Fortschrittsbenachrichtigung.
- Backoff pro Job: 1, 2, 4, 8 … min, gedeckelt bei 6 h. Unerreichbarkeit zählt nicht als Fehlversuch (Status `WAITING_FOR_CONNECTION`).

## Sicherheit

- Geheimnisse (API-Token, Passwörter, SFTP-Schlüssel) werden mit einem AES-256-GCM-Schlüssel aus dem Android Keystore verschlüsselt. Der Schlüssel verlässt den Keystore nie.
- `android:allowBackup="false"`, Daten nur in `filesDir` (App-privat).
- Keine pauschale Abschaltung der Zertifikatsprüfung. Für selbstsignierte Zertifikate: Der Nutzer sieht beim Verbindungstest den SHA-256-Fingerabdruck und kann genau dieses Zertifikat pro Profil vertrauen (Pinning). Gilt für HTTPS und FTPS. SFTP: Host-Key-Fingerabdruck wird beim ersten Test angezeigt und danach strikt geprüft.
- Klartext-HTTP nur, wenn der Nutzer es im Profil ausdrücklich wählt (Warnhinweis); `network_security_config` erlaubt Cleartext nur, weil private Adressen im Heimnetz oft kein TLS haben. FTP ohne TLS nur mit Warnung.
- Logs enthalten keine Dokumentinhalte, Token oder Passwörter (`SafeLog`).
- Optionale biometrische App-Sperre (BiometricPrompt, Fallback Geräte-PIN).

## OCR und Klassifizierung

1. ML Kit liefert Blöcke/Zeilen mit Bounding-Boxen pro Seite.
2. `TextAnalyzer` (core) extrahiert: Datum (deutsche/englische Formate, Monatsnamen; Kontextwörter wie „Rechnungsdatum“ werden bevorzugt), Beträge („Gesamtbetrag“, „Summe“, „zu zahlen“, „Total“), Rechnungs-, Kunden-, Vertrags-, Bestellnummer (Label-Regex), Absender (Liste bekannter Firmen + Rechtsformen GmbH/AG/SE/KG/e.V. im Briefkopf).
3. `DocumentClassifier` (core) bewertet Schlüsselwörter je Dokumententyp mit Gewichten; Ergebnis mit Konfidenz. Unter einer Schwelle → `SONSTIGES` + `needsReview`.
4. Alles Erkannte ist im Editor überschreibbar. Nicht Erkanntes bleibt leer.

## PDF

`PdfBuilder` rendert jede Seite aus Originalbild + Bearbeitungsparametern (Zuschnitt, Rotation, Filter), skaliert nach Qualitätsstufe und bettet sie als JPEG ein. Darüber liegt für jede OCR-Zeile unsichtbarer Text (Render-Modus 3) an der passenden Position und in passender Breite – das PDF ist damit durchsuchbar und Text markierbar. Original-Scans bleiben unverändert in `pages/`.

## Erweiterbarkeit

- Neue Ziele: `TransferClient` implementieren und im `TransferClientFactory` registrieren.
- Neue Dokumententypen: Enum `DocType` + Schlüsselwortliste im Klassifizierer.
- Sprachen: alle Texte in `res/values/strings.xml` (Deutsch als Standard), `values-en` vorbereitet.
- Bei Bedarf lässt sich `core` 1:1 in ein eigenes Gradle-Modul verschieben (keine Android-Abhängigkeiten).

## HTTP-Verbindungen zu Paperless

Lesende Requests (Test, Metadaten, Task-Abfrage, Erreichbarkeit) dürfen bei einer vom Server geschlossenen Keep-Alive-Verbindung von OkHttp wiederholt werden. Uploads laufen ohne automatische Wiederholung und immer über eine frische Verbindung (eigener Pool ohne Idle-Verbindungen). So führt eine veraltete Pool-Verbindung nie zu einem unklaren Upload-Ergebnis.
