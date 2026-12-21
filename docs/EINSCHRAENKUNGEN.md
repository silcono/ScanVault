# Bekannte Einschränkungen (Version 0.1.7)

Ehrliche Liste dessen, was fehlt, nur teilweise funktioniert oder bewusst anders gelöst ist. Was davon auf echter Hardware noch zu prüfen ist, steht in [TESTBERICHT.md](TESTBERICHT.md), Abschnitt 3.

## Nicht umgesetzt

| Punkt | Stand | Begründung / Ausweg |
|---|---|---|
| **PDF/A** | nicht umgesetzt | PDF/A-konforme Ausgabe (eingebettete Schriften, ICC-Profil, XMP, Validierung) ist mit pdfbox-android nicht verlässlich zu erreichen. Die Vorgabe lautete „nur wenn zuverlässig möglich“. Paperless erzeugt beim Einlesen selbst eine PDF/A-Archivversion. |
| **Zusätzliche Verschlüsselung der Dokumente** | nicht umgesetzt | Dokumente liegen im privaten App-Speicher (Android-Dateiverschlüsselung, kein Zugriff anderer Apps, vom Backup ausgeschlossen). Eine eigene Schicht ist für eine spätere Version geplant (ROADMAP). |
| **Heimnetz-Erkennung per SSID** | nicht umgesetzt | SSID auslesen braucht ab Android 10 die Standortberechtigung. Stattdessen gilt als „Heimnetz“: WLAN/LAN ohne VPN **und** der Zielserver antwortet unter seiner Adresse. Für eine private IP (192.168.x.x) ist das praktisch gleichwertig. |
| **Mehrsprachigkeit** | vorbereitet, nicht umgesetzt | Die Oberfläche ist deutsch. Die meisten Texte stehen noch direkt im Compose-Code, nicht in `strings.xml`. Eine angefangene englische Übersetzung liegt in `docs/i18n/`. |
| **Unbekannte Paperless-Namen anlegen** | bewusst nicht | Tags/Korrespondenten, die es in Paperless nicht gibt, werden weggelassen (mit Hinweis), nicht automatisch angelegt. Das verhindert Tippfehler-Tags. |
| **CameraX-Scanner** als Alternative zum ML-Kit-Scanner | nicht umgesetzt | ML Kit liefert Randerkennung, Auto-Auslösung und Perspektivkorrektur in guter Qualität. Eine eigene Kamera wäre nur für Geräte ohne Play-Dienste nötig. |
| **Compose-UI-Tests / instrumentierte Tests** | nicht vorhanden | Oberfläche manuell im Emulator geprüft (siehe Testbericht). |

## Funktioniert mit Einschränkungen

| Punkt | Einschränkung |
|---|---|
| Scanner | benötigt **Google Play-Dienste**. Das Modul wird beim ersten Scan einmalig geladen (Internet nötig), danach offline. Ohne Play-Dienste (z. B. GrapheneOS ohne sandboxed Play) bleiben nur Import und Teilen. |
| Importierte PDFs | werden **gerastert** (jede Seite als Bild) und neu per OCR erfasst. Eine vorhandene Textebene und Vektorinhalte gehen dabei verloren, die Datei kann größer werden. |
| FTPS | nur explizites FTPS (AUTH TLS). Server, die **TLS-Session-Reuse** auf dem Datenkanal erzwingen, funktionieren nicht (Einschränkung von Apache commons-net). Dann SFTP verwenden. |
| SMB | kein SMB 1, keine DFS-Weiterleitungen, kein Kerberos (nur NTLM mit Benutzer/Passwort) |
| Hintergrund-Sync | Android startet periodische Arbeit frühestens alle **15 Minuten**, Hersteller-Akkusparmodi können das weiter verzögern. Beim App-Start, beim Öffnen der App und nach jedem Speichern wird sofort geprüft. Ein angestoßener Sync ohne passendes Netz startet automatisch, sobald eines verfügbar ist. Einen eigenen Listener für „zurück im Heim-WLAN“ gibt es nicht, deshalb kann es nach der Heimkehr bis zum nächsten periodischen Lauf (≤ 15 min, plus Backoff des Jobs) dauern. „Jetzt synchronisieren“ geht jederzeit. |
| Paperless-Prüfsummensuche | Die Rückfallprüfung nach Verbindungsabbruch nutzt `/api/documents/?checksum__iexact=…`. Gegen ein echtes Paperless nicht verifiziert. Schlägt sie fehl, landet der Job sicherheitshalber auf „Manuelle Prüfung“, nie bei einem Doppel-Upload. |
| Benutzerdefinierte Felder | werden als `custom_fields`-Objekt `{id: wert}` gesendet (Paperless ≥ 2.x). Ältere Versionen ignorieren sie. Nicht gegen echtes Paperless getestet. |
| Duplikaterkennung | lokal über Hash der Original-Seitenbilder bzw. der PDF. Dasselbe Papier **neu fotografiert** ergibt andere Bilder und wird nicht als Duplikat erkannt. Paperless erkennt nur byte-gleiche PDFs. |
| OCR | nur lateinische Schrift. Handschrift kaum. Nachkorrektur nur für Zahlen (O/l → 0/1) und IBAN-Prüfsumme (DE, AT); markierte unsichere Stellen beruhen auf der Konfidenz von ML Kit. Klassifikation und Absendererkennung sind regelbasiert (Schlüsselwörter, bekannte Firmen, Briefkopf), keine KI. Unsichere Werte sind markiert und sollten geprüft werden. |
| Betrag | Bei mehreren Beträgen wird der mit „Gesamt/Summe/zu zahlen“ bevorzugt, sonst der größte. Er ist dann als „unsicher“ markiert. |
| Release-Build | ohne R8/Minify (Reflection in PdfBox, smbj, JSch, BouncyCastle). Die APK ist deshalb groß: arm64 ≈ 38 MB, Universal ≈ 84 MB. |

## Bewusste Sicherheitsentscheidungen

- Zertifikatsprüfung wird **nie** abgeschaltet. Selbstsignierte Zertifikate nur per bestätigtem SHA-256-Pin.
- SFTP verbindet nur mit bestätigtem Host-Schlüssel. Ein geänderter Schlüssel wird abgewiesen.
- HTTP und FTP sind möglich, aber mit deutlicher Warnung. `network_security_config` erlaubt Klartext nur, weil Heimnetz-Server oft kein TLS haben.
- `allowBackup=false`: App-Daten landen nicht im Google-Backup. Folge: Bei Gerätewechsel Einstellungen per Export übertragen und Zugangsdaten neu eingeben.
- Export enthält **keine** Tokens, Passwörter, Schlüssel oder Zertifikats-Pins.
