# NAS einrichten (SMB, SFTP, FTPS, FTP)

**Einstellungen → NAS-Profile → Profil hinzufügen.** Es sind beliebig viele Profile möglich, z. B. eines für das Archiv und eines für den Paperless-Consume-Ordner.

Empfehlung nach Sicherheit: **SFTP** ≈ **SMB 3 mit Verschlüsselung** > **FTPS** > SMB 2 > FTP.

Für alle Protokolle gilt:
- Eigener NAS-Benutzer nur für ScanVault, mit Schreibrecht **nur** auf den Zielordner.
- Passwort und SSH-Schlüssel werden mit dem Android Keystore verschlüsselt gespeichert und nie exportiert.
- **Speichern & testen** verbindet, prüft den Zielordner und schreibt eine kleine Testdatei, die sofort wieder gelöscht wird. So ist das Schreibrecht wirklich geprüft.

## Gemeinsame Felder

| Feld | Bedeutung |
|---|---|
| Server / Port | IP oder Hostname der NAS. Der Port wird beim Protokollwechsel vorbelegt (SMB 445, SFTP 22, FTP/FTPS 21). |
| Zielverzeichnis | Basisordner, relativ zur Freigabe bzw. zum Home-/FTP-Wurzelverzeichnis, z. B. `Dokumente/Scans` |
| Dynamischer Unterordner | optional, z. B. `{Typordner}/{Jahr}` → `Dokumente/Scans/Rechnungen/2026`. Platzhalter: `{Typordner}` `{Typ}` `{Jahr}` `{Monat}` `{Absender}`. Fehlende Ordner werden angelegt. |
| Paperless-Consume-Ordner | Datei zuerst als versteckte `.name.pdf.part`, nach vollständiger Übertragung und Größenprüfung umbenennen |
| Standardziel | Ziel für Dokumente ohne passende Regel |

Gleichnamige Dateien werden **nie überschrieben**. Existiert der Name schon, hängt die App `_2`, `_3` … an.

## SMB (Windows-Freigabe, Synology, UGREEN, QNAP …)

| Feld | Beispiel |
|---|---|
| Protokoll | SMB 2/3 |
| Server | `192.168.1.10` |
| Benutzer | `scanvault` oder `ARBEITSGRUPPE\scanvault` |
| Freigabename | `Dokumente` (nur der Name der Freigabe, ohne Pfad) |
| Zielverzeichnis | `Scans` |
| SMB-3-Verschlüsselung erzwingen | an, wenn die NAS SMB 3 kann (empfohlen) |

Die App verhandelt SMB 3.1.1 bis 2.0.2. **SMB 1 wird nicht unterstützt** (unsicher). Auf der NAS ggf. „Minimale SMB-Version: SMB2“ einstellen.

## SFTP

| Feld | Beispiel |
|---|---|
| Protokoll | SFTP |
| Port | 22 (bei UGOS/Synology ggf. anders) |
| Benutzer / Passwort | NAS-Benutzer |
| Privater SSH-Schlüssel | optional: Inhalt der Datei `id_ed25519` (OpenSSH- oder PEM-Format). Das Passwortfeld dient dann als Passphrase. |
| Zielverzeichnis | relativ zum Home des Benutzers oder absolut, z. B. `/volume1/Dokumente/Scans` |

**Host-Schlüssel:** Beim ersten Test zeigt die App den Fingerabdruck des Servers (`SHA256:…`). Auf der NAS vergleichen:

```
ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub
```

Nur bei Übereinstimmung bestätigen. Ändert sich der Schlüssel später, verweigert die App die Verbindung (Schutz vor Man-in-the-Middle).

## FTPS

Explizites FTPS (`AUTH TLS` auf Port 21). Steuer- und Datenkanal werden verschlüsselt (`PROT P`), Passiv-Modus. Selbstsignierte Zertifikate werden wie bei Paperless per SHA-256-Fingerabdruck bestätigt.

Bekannte Hürde: Manche Server (vsftpd mit `require_ssl_reuse=YES`, FileZilla Server) verlangen, dass der Datenkanal die TLS-Sitzung des Steuerkanals wiederverwendet. Das unterstützt die verwendete Bibliothek (Apache commons-net) nicht. Symptom: Verbindungstest ok, aber Upload scheitert beim Datentransfer. Lösung: Sitzungswiederverwendung auf dem Server abschalten oder SFTP verwenden.

## FTP (unverschlüsselt)

Funktioniert, aber Passwort und Dokumente gehen im Klartext durchs Netz. Die App warnt im Profil. Nur im eigenen, vertrauenswürdigen Heimnetz verwenden, besser SFTP.

## Paperless-Consume-Ordner über NAS

1. Den `consume`-Ordner des Paperless-Containers per SMB oder SFTP erreichbar machen (z. B. als Unterordner einer Freigabe gemountet).
2. Im NAS-Profil Zielverzeichnis = dieser Ordner, Schalter **Paperless-Consume-Ordner** an, kein dynamischer Unterordner (Paperless liest Unterordner nur mit `PAPERLESS_CONSUMER_RECURSIVE=true`).
3. Optional in Paperless `PAPERLESS_CONSUMER_IGNORE_PATTERNS` prüfen: Die `.part`-Dateien beginnen mit einem Punkt und werden standardmäßig ignoriert.

## Erreichbarkeit von unterwegs

Die NAS muss **nicht** aus dem Internet erreichbar sein. Uploads warten in der Warteschlange, bis das Handy wieder im Heimnetz ist. Wer unterwegs hochladen will, nutzt ein VPN nach Hause (WireGuard, Tailscale, FRITZ!Box-VPN) und schaltet unter **Einstellungen → Netzwerkregeln** „Über VPN synchronisieren“ (und ggf. „Mobile Daten erlauben“) ein.
