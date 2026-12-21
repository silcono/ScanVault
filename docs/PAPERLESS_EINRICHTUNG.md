# Paperless-ngx einrichten

## 1. API-Token in Paperless erzeugen

1. Paperless im Browser öffnen und anmelden.
2. Oben rechts auf den Benutzernamen → **Mein Profil**.
3. Bei **API-Auth-Token** auf das Erneuern-Symbol klicken und den Token kopieren.

Tipp: einen eigenen Paperless-Benutzer nur für ScanVault anlegen, mit Rechten nur zum Hinzufügen und Ansehen von Dokumenten sowie zum Ansehen von Tags, Korrespondenten, Dokumententypen, Speicherpfaden und benutzerdefinierten Feldern. Läuft der Token in falsche Hände, ist der Schaden dann begrenzt.

## 2. Profil in ScanVault anlegen

**Einstellungen → Paperless-Profile → Profil hinzufügen**

| Feld | Beispiel | Hinweis |
|---|---|---|
| Profilname | Paperless Zuhause | frei wählbar |
| HTTPS verwenden | aus | nur ausschalten, wenn Paperless im Heimnetz ohne TLS läuft. Die App warnt dann. |
| Server | `192.168.1.10` | IP oder Hostname, **ohne** `http://` |
| Port | `8000` | leer = 443 (HTTPS) bzw. 80 (HTTP) |
| Unterpfad | leer | nur, wenn Paperless hinter einem Reverse-Proxy unter z. B. `/paperless` läuft |
| API-Token | (aus Schritt 1) | wird sofort mit dem Android Keystore verschlüsselt. Danach ist das Feld leer: „gespeichert – leer lassen für unverändert“. |
| Standardverhalten | App-Vorschlag | siehe unten |
| Standardziel | an | Ziel für alle Dokumente, für die keine Regel greift |

Dann **Speichern & testen**. Bei Erfolg zeigt die App Server- und API-Version und lädt Tags, Korrespondenten, Dokumententypen, Speicherpfade und Felder in den Offline-Cache. Den Cache später mit **Metadaten aktualisieren** auffrischen, wenn in Paperless neue Tags o. Ä. angelegt wurden.

### Selbstsigniertes Zertifikat

Verwendet der Server ein Zertifikat, dem Android nicht vertraut, zeigt der Test den **SHA-256-Fingerabdruck**. Mit dem Zertifikat des Servers vergleichen, z. B.:

```powershell
openssl s_client -connect 192.168.1.10:443 -servername paperless </dev/null 2>$null | openssl x509 -noout -fingerprint -sha256
```

Nur bei Übereinstimmung **Vertrauen & speichern**. Die App vertraut dann genau diesem Zertifikat, keinem anderen. Wird das Zertifikat erneuert, erscheint die Abfrage erneut. Zertifikatsprüfungen werden nie pauschal abgeschaltet.

## 3. Modi: AUTO und App-Vorschlag

| Modus | Was übertragen wird |
|---|---|
| **Paperless klassifiziert automatisch** (AUTO) | nur Datei und Titel. Paperless ordnet über seine eigenen Regeln und den Lernalgorithmus zu. |
| **App-Vorschlag / manuelle Metadaten** | zusätzlich Datum, Korrespondent, Dokumententyp, Speicherpfad, Tags, benutzerdefinierte Felder, wie im Editor angezeigt bzw. korrigiert |

Der Modus ist der Standard des Profils und lässt sich im Editor pro Dokument ändern.

Namen (Tags, Korrespondent …) werden beim Upload gegen den Cache aufgelöst. **Unbekannte Namen legt die App nicht neu an.** Sie werden weggelassen, der Job zeigt „Hinweis: in Paperless nicht gefunden: …“. Neue Tags also zuerst in Paperless anlegen, dann **Metadaten aktualisieren**.

## 4. Was beim Upload passiert

1. Prüfen, ob der Server tatsächlich antwortet (nicht nur „WLAN verbunden“).
2. `POST /api/documents/post_document/` mit dem PDF. Paperless antwortet mit einer **Task-ID**.
3. Status „Wird von Paperless verarbeitet“. Die App fragt `GET /api/tasks/?task_id=…` ab.
4. Erst wenn der Task `SUCCESS` meldet, gilt das Dokument als **Erfolgreich archiviert**, mit Dokument-ID und Link „In Paperless öffnen“.
5. Meldet Paperless ein Duplikat, wird **nicht** erneut hochgeladen. Der Job geht auf „Manuelle Prüfung“ mit Verweis auf das vorhandene Dokument.

Bricht die Verbindung ab, **nachdem** Daten gesendet wurden, ist unklar, ob Paperless die Datei erhalten hat. Die App lädt dann nicht blind erneut hoch, sondern prüft in dieser Reihenfolge:

1. die Task-ID, falls schon bekannt
2. die Prüfsumme (`/api/documents/?checksum__iexact=<MD5>`)
3. die Task-Liste nach Dateiname

Nur wenn alle drei sicher „nicht vorhanden“ ergeben, wird erneut gesendet. Sonst geht der Job auf **Manuelle Prüfung**.

## 5. Über Consume-Ordner statt API

Alternativ kann ein **NAS-Profil** direkt in den `consume`-Ordner von Paperless schreiben (Schalter „Paperless-Consume-Ordner“). Die Datei wird zuerst als `.name.pdf.part` geschrieben und erst nach vollständiger Übertragung umbenannt, damit Paperless keine halben Dateien einliest. Nachteil: Die App bekommt keine Bestätigung von Paperless, nur „Datei liegt vollständig im Ordner“. Metadaten werden dabei nicht übertragen. Siehe [NAS_EINRICHTUNG.md](NAS_EINRICHTUNG.md).

## Fehlerbilder

| Meldung | Ursache / Lösung |
|---|---|
| `HTTP 401` / `403` | Token falsch oder Benutzer ohne Rechte |
| Paperless nicht erreichbar | falsche IP/Port, Handy nicht im Heimnetz, Netzwerkregel blockiert (Uploads → Netzwerkhinweis) |
| `Bad Request (400)` im Browser, App ok | `PAPERLESS_ALLOWED_HOSTS` / `CSRF_TRUSTED_ORIGINS` betreffen den Browser, nicht die API mit Token |
| Zertifikat nicht vertrauenswürdig | Fingerabdruck prüfen und im Profil bestätigen (siehe oben) |
