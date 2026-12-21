# Testbericht ScanVault 0.1.8

Stand: 18.12.2026 · Build: Gradle 9.9.4, AGP 9.5.3, Kotlin 2.5.0, JDK 25 (Android Studio JBR)

Legende: ✅ getestet und bestanden · 🟡 nur teilweise / simuliert getestet · ⬜ nicht getestet, **auf echter Hardware nötig**

## 1. Automatisierte Tests (`gradlew testDebugUnitTest`)

**62 Tests, 0 Fehler.** Laufen auf der JVM (Robolectric für Room/Android-APIs, MockWebServer als Paperless-Ersatz).

| Testklasse | Tests | Prüft |
|---|---:|---|
| `TextAnalyzerTest` | 9 | Datum (DE/EN, Ortsdatum, ignoriert „Versicherungsbeginn“ u. Ä.), Beträge (1.234,56 / 1,234.56 / „Gesamtbetrag“ hat Vorrang), Rechnungs-/Kunden-/Vertrags-/Bestellnummer, Absender, Klassifikation aller Typen, „nichts erfinden“ bei leerem Text |
| `FileNamerTest` | 8 | Platzhalter, fehlende Werte, Umlaute/Transliteration, unzulässige Zeichen, Längenbegrenzung, eindeutige Namen `_2`, `_3` |
| `RuleEngineTest` | 2 | UND/ODER-Bedingungen, Zusammenführen mehrerer Regeln |
| `SyncPolicyTest` | 7 | Heimnetz/jedes WLAN/VPN/mobil/Laden/nur manuell, Backoff (1 min verdoppelnd, max. 6 h) |
| `SyncEngineTest` | 18 | gesamte Warteschlange gegen Mock-Paperless und Fake-NAS: Erfolg mit Task-Prüfung, Server nicht erreichbar → wartet, 401 → Manuelle Prüfung, Task FAILURE, Duplikat-Meldung, **Verbindungsabbruch während des Uploads → kein Blind-Upload, Prüfung über Task-ID → MD5-Prüfsumme → Task-Liste**, Wiederaufnahme nach Prozess-Kill (Status UPLOADING), keine parallelen Uploads desselben Jobs, mehrere Ziele je Dokument einzeln, lokale Dateien erst nach Bestätigung **aller** Ziele löschen, Netzwerkregeln |
| `PdfBuilderTest` | 1 | PDF enthält auslesbare Textebene (inkl. ä ö ü ß €), Hoch- und Querformat |
| `PaperlessTaskParseTest` | 5 | Task-Format API v9 und v10 (`result_data`, `related_document_ids`, `input_data.filename`); v10-Duplikat mit Status `success` wird **nicht** als archiviert gewertet; gestoppter Import = Fehler |
| `SenderDetectorTest` | 3 | Frankiervermerk „Deutsche Post / Entgelt bezahlt / DV xx.xx“ wird nicht als Absender erkannt; Deutsche Rentenversicherung erkannt; echte Post-/DHL-Briefe weiterhin erkannt |
| `TabNavigationTest` | 3 | Tableiste: „Start“ führt nach „Alle“ auf der Startseite zurück zur Startseite; Wechsel zwischen allen Tabs |
| `NasUploaderTest` | 6 | `.part`-Datei, dann Umbenennen; Ziel vor Upload gespeichert; nie überschreiben; unvollständige Übertragung erkannt; Wiederaufnahme ohne zweiten Upload; absolute Pfade (SFTP) |

## 2. Ende-zu-Ende-Test im Emulator

Umgebung: Android-Emulator „Medium Phone“, **Android 17 (API 37), x86_64, mit Google Play**. Paperless wurde durch einen lokalen Mock-Server ersetzt (`/api/`, Metadaten-Endpunkte, `post_document`, `tasks`, Token-Prüfung, Keep-Alive-Verhalten wie ein einfacher HTTP/1.0-Server). Testdokument: generierte Rechnung (A4, 200 dpi).

| # | Ablauf | Ergebnis |
|---|---|---|
| E1 | App-Start (Debug und **signierte Release-APK**) | ✅ kein Absturz, Startseite, Navigation |
| E2 | Import über Dateiauswahl | ✅ |
| E3 | Offline-OCR und Analyse auf dem Gerät | ✅ Datum 2026-12-15, Absender „Musterfirma Elektro“, Typ Rechnung (97 %), RE-2026-0815, Kd-Nr. 47110, Best.-Nr. B-99812, Betrag 139,90 € (als „unsicher“ markiert, da mehrere Beträge) |
| E4 | Dateiname aus Vorlage | ✅ `2026-12-15_Musterfirma-Elektro_Rechnung.pdf`, Folgedokumente `_2`, `_3` … |
| E5 | Paperless-Profil anlegen, Token speichern, Verbindungstest | ✅ „Verbunden. API-Version 9“, Token-Feld danach leer (Keystore) |
| E6 | Metadaten-Cache | ✅ 2 Tags, 1 Korrespondent, 1 Typ, 1 Feld |
| E7 | Upload mit Metadaten-Zuordnung | ✅ `post_document` mit `title`, `created`, `correspondent=3`, `document_type=4`, danach Task-Abfrage → **Erfolgreich archiviert** |
| E8 | Textebene der hochgeladenen PDF | ✅ 27 Zeilen, Render-Modus 3 (unsichtbar), WinAnsi-Bytes für ß/ü/€ korrekt |
| E9 | **Offline-Warteschlange:** Server aus → hochladen → „Wartet auf Verbindung“ → **App-Prozess hart beendet** → Server an → App öffnen | ✅ Job überlebt, wird automatisch übertragen und als archiviert bestätigt |
| E10 | Duplikat: dasselbe Bild erneut importieren | ✅ (nach Fix, s. u.) „Mögliches Duplikat … (Dokument #5)“ |
| E11 | DB-Migration v1 → v2 bei Update über bestehende Installation | ✅ keine Datenverluste, kein Absturz |
| E12 | Teilen einer nicht lesbaren Datei an die App | ✅ (nach Fix) Meldung statt Absturz |

### Im E2E-Test gefundene und behobene Fehler

| Fehler | Ursache | Behebung |
|---|---|---|
| Absturz beim Teilen einer Datei ohne Leserecht | `SecurityException` nicht abgefangen, halbes Dokument blieb zurück | Import überspringt unlesbare Dateien mit Meldung, halb angelegte Dokumente werden entfernt |
| Metadaten-Abruf brach nach dem 1. Request ab („unexpected end of stream“) | `retryOnConnectionFailure(false)` galt für alle Requests. Schließt der Server eine Keep-Alive-Verbindung, scheiterte der nächste Request. | Lesende Requests mit Wiederholung, Uploads ohne Wiederholung **und** immer über eine frische Verbindung |
| Upload blieb auf „Paperless nicht erreichbar“ | dieselbe Ursache in der Erreichbarkeitsprüfung | wie oben |
| Duplikate wurden nie erkannt | Vergleich über den PDF-Hash, der wegen Zeitstempel/Metadaten bei jeder Erzeugung anders ist | zusätzlicher Hash über die Original-Seitenbilder (`sourceSha256`, DB v2 mit Auto-Migration) |
| Fehler beim Metadaten-Abruf unsichtbar | Meldung wurde sofort überschrieben | Fehler bleibt sichtbar und wird (ohne Geheimnisse) geloggt |
| Navigation englisch, Inhalte deutsch (englisches Gerät) | nur 7 Texte lagen übersetzt vor | englische Ressourcen vorerst entfernt, App durchgehend deutsch |
| Absolute SFTP-Zielpfade wurden relativ (`/volume1/…` → `~/volume1/…`) | `joinPath` entfernte den führenden `/` | führender `/` bleibt erhalten, SMB/FTP normalisieren selbst |

### Abgleich mit dem echten Paperless (18.12.2026, ohne Token)

Paperless-Server im Heimnetz vom PC aus erreichbar, Schema `/api/schema/` gelesen: **API-Version 10**. Alle Endpunkte der App existieren (`post_document`, `tasks` mit `task_id`-Filter, `documents` mit `checksum__iexact`, Metadatenlisten).

**Gefundener Fehler (vor 0.1.1):** Ab API v10 hat sich das Task-Format geändert. Die App las nur das alte Format, weil der Mock-Server v9 meldete. Folgen gegen ein Paperless mit API v10 wären gewesen:
- Dokument-ID nach dem Archivieren fehlte (kein Link zu Paperless);
- Fehlermeldungen kamen nicht an;
- ein von Paperless abgelehntes **Duplikat** wird in v10 als Ergebnis mit Status `success` gemeldet → die App hätte es als „archiviert“ gezählt;
- Rückfallsuche über den Dateinamen fand nie etwas.

Behoben in 0.1.1: Parser für beide Formate (`parseTask`), 5 neue Tests. **Nicht** geprüft: echter Upload mit Token (Token gibt nur der Nutzer selbst in der App ein).

**Gefundener Fehler (Handy-Test 0.1.1):** Verbindungstest meldete „HTTP 406 Not Acceptable“. Ursache: `/api/` leitet bei diesem Paperless auf die HTML-API-Doku (`/api/schema/view/`) um, die keinen JSON-Accept-Header bedient. Behoben in 0.1.2: Verbindungstest und Erreichbarkeitsprüfung nutzen `/api/ui_settings/`.

**Handy-Test 0.1.2 (Nutzer, 18.12.2026):** Verbindung und Upload zum echten Paperless ✅ – Dokument kam an. Gefunden und in 0.1.3 behoben:
- Nach „Speichern & hochladen“ keine sichtbare Reaktion → jetzt Meldung „Dokument wird hochgeladen …“ und Rücksprung zur Startseite; Button während des Speicherns gesperrt (kein doppeltes Einreihen).
- Behördenbrief als „Deutsche Post“ erkannt (Frankiervermerk über dem Adressfeld) → Frankierzeilen werden ignoriert, weitere Behörden ergänzt.

**Handy-Test 0.1.3 (Nutzer, 18.12.2026):** ✅ Upload zu Paperless über HTTP im Heimnetz, Meldung + Rücksprung nach dem Speichern, Absender des Behördenbriefs richtig erkannt, Standardziel vorausgewählt. Keine weiteren Fehler aufgefallen. Weiter offen: SMB/SFTP/FTPS, HTTPS/Pinning, Netzwechsel/VPN, Neustart mit wartenden Uploads, Biometrie.

**Rückmeldung Stapelscan (Nutzer, 18.12.2026):** Nach jedem Dokument erschien die Vorschau des ML-Kit-Scanners (nicht abschaltbar). Geändert:
- 0.1.4: Stapelmodus übersteht Activity-Neuaufbau (`rememberSaveable`); Biometrie-Sperre liegt als Überlagerung über der App statt sie zu ersetzen (laufende Scans gehen nicht verloren).
- 0.1.5 („jede Seite ein eigenes Dokument“) war ein Missverständnis und ist in 0.1.6 zurückgenommen; 0.1.6 entspricht 0.1.4.

**Fehler Tableiste (Nutzer, 18.12.2026), behoben in 0.1.7:** Nach „Alle“ unter „Zuletzt gescannt“ ließ sich über den Tab „Start“ nicht zurückwechseln – `navigate(HOME)` mit `restoreState` stellte den gesicherten Stapel „Dokumente“ wieder her. Jetzt springt „Start“ per `popBackStack` zur Wurzel; „Alle“ und die Upload-Kachel nutzen dieselbe Tab-Navigation. Mit `TabNavigationTest` nachgestellt (vorher rot, jetzt grün). Am Handy bestätigt (Nutzer, 18.12.2026).

## 3. Nicht automatisiert getestet: auf echter Hardware nötig

Diese Funktionen sind implementiert und kompilieren, wurden aber **nicht** gegen echte Gegenstellen bzw. auf einem echten Gerät geprüft. Sie gelten erst nach diesen Tests als fertig.

| # | Test | Warum offen |
|---|---|---|
| H1 | **Kamera-Scan** mit ML Kit Scanner (Randerkennung, Auto-Auslösung, Mehrseiten, Stapelscan-Schleife) | Emulator hat keine echte Kamera · **18.12.: ✅ Kamera-Scan am Handy bestanden (Nutzerangabe)** |
| H2 | Zuschneiden, Filter, Helligkeit/Kontrast, Schatten an echten Fotos (schräg, Schatten, Thermopapier) | nur mit generiertem, sauberem Bild getestet |
| H3 | OCR-Qualität an echten Belegen: Kassenbon, Kontoauszug, Behördenbrief, englische Rechnung, mehrseitig | Analyse-Logik ist unit-getestet, OCR nur am sauberen Testbild |
| H4 | **Echtes Paperless-ngx**: Upload, Task, Link „In Paperless öffnen“, Tags, Speicherpfad, **benutzerdefinierte Felder** (Format je nach Paperless-Version), `checksum__iexact`-Filter, Duplikat-Meldung von Paperless | nur Mock-Server · **18.12.: 🟡 am Handy bestanden: Verbindung, Upload, Task-Bestätigung (API v10). Offen: Tags, Speicherpfad, Custom Fields, Duplikat-Meldung** |
| H5 | Paperless über **HTTPS mit selbstsigniertem Zertifikat** (Fingerabdruck-Dialog, Pinning, Zertifikatswechsel) | Logik unit-getestet, kein echter TLS-Server |
| H6 | **SMB** gegen die NAS (SMB 3.1.1, Verschlüsselung erzwungen, Ordneranlage, Umbenennen) | keine SMB-Gegenstelle im Test |
| H7 | **SFTP** (Passwort, Ed25519-Schlüssel mit Passphrase, Host-Key-Dialog, Key-Wechsel → Abweisung) | keine SSH-Gegenstelle im Test |
| H8 | **FTPS** und **FTP** (Passiv-Modus, `PROT P`, Server mit TLS-Session-Reuse) | keine FTP-Gegenstelle im Test |
| H9 | Consume-Ordner: Paperless ignoriert `.part` und übernimmt die Datei nach dem Umbenennen | – |
| H10 | **Netzwerkwechsel:** Heim-WLAN ↔ fremdes WLAN ↔ mobil ↔ VPN (WireGuard/Tailscale), Flugmodus während des Uploads, Upload großer Datei (> 20 MB) mit Abbruch mittendrin | Emulator-Netz ist fest · **18.12.: 🟡 am Handy bestanden: WLAN ↔ Mobilfunk, VPN. Offen: fremdes WLAN, Flugmodus während Upload, große Datei mit Abbruch** |
| H11 | **Neustart des Telefons** mit wartenden Jobs; WorkManager-Ausführung im Hintergrund (Doze, Akku-Optimierung des Herstellers) | – · **18.12.: ✅ Neustart des Telefons am Handy bestanden** |
| H12 | Biometrische Sperre (Fingerabdruck/Gesicht/PIN), Wiedersperren nach 30 s im Hintergrund | Emulator ohne eingerichtete Biometrie |
| H13 | Benachrichtigungen (Fortschritt, Erfolg, Fehler, Tippen öffnet Uploads) | – · **18.12.: ✅ am Handy bestanden** |
| H14 | Teilen **aus** anderen Apps (Galerie, Mail-Anhang, Banking-PDF) und **an** andere Apps | Teilen an die App nur mit Fehlerfall geprüft |
| H15 | Settings-Export/-Import zwischen zwei Geräten | – |
| H16 | Dunkles Design, große Schrift, kleine Displays, Tablet | nur hell, Standardgröße, 1080×2400 geprüft · **18.12.: 🟡 dunkles Design und Umschalten hell/dunkel am Handy bestanden. Offen: große Schrift, kleine Displays, Tablet** |
| H17 | Speicherverhalten bei vielen Dokumenten (> 500), Aufbewahrungsfrist/Löschen | – |
| H18 | ARM-Gerät (arm64-APK); getestet wurde nur x86_64 im Emulator | – · **18.12.: ✅ arm64-APK läuft auf dem Handy** |

## 4. So werden die Tests wiederholt

```powershell
cd ScanVault
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat testDebugUnitTest
# Bericht: app\build\reports\tests\testDebugUnitTest\index.html
```
