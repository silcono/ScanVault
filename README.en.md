# ScanVault

[Deutsch](README.md) · **English**

Document scanner for Android: scan, run OCR offline, name files automatically, save them as searchable PDFs and reliably deliver them to **Paperless-ngx** and/or a **NAS** (SMB, SFTP, FTPS, FTP).

ScanVault is *local-first*: no account, no cloud, no ads, no tracking. Documents only ever leave your phone towards your own servers.

Version 0.1.8 · package `de.scanvault` · Android 8.0+ (API 26) · **user interface in German only** (for now)

<p>
  <img src="docs/screenshots/start.png" width="180" alt="Home screen">
  <img src="docs/screenshots/editor.png" width="180" alt="Edit document">
  <img src="docs/screenshots/erkennung.png" width="180" alt="Detected fields">
  <img src="docs/screenshots/dokumente.png" width="180" alt="Document list">
  <img src="docs/screenshots/einstellungen.png" width="180" alt="Settings">
</p>

## Why?

Paper mail usually ends up as a photo somewhere in your gallery. ScanVault turns it into a clean, searchable PDF with a meaningful name (e.g. `2026-12-15_Musterfirma_Rechnung.pdf`) in one step and pushes it into your archive automatically. When you are away from home, the upload waits in a queue until the server is reachable again.

## Features

| Area | Details |
|---|---|
| Scanning | ML Kit Document Scanner: edge detection, auto capture, perspective correction. Single page, multi-page, batch scanning. Import images and PDFs, share to the app. |
| Editing | Rotate, crop (4 corners), filters (original, colour, greyscale, black & white), brightness/contrast, shadow reduction, reorder/split pages. Non-destructive. |
| OCR | On device, offline. Detects date, sender, document type (11 classes), invoice/customer/contract/order number and amount. Uncertain values are flagged; nothing is made up. Tuned for German documents. |
| File names | Template with placeholders `{Datum} {Absender} {Typ} {Rechnungsnr} {Nr} {Jahr} {Monat} …`, never overwrites (`_2`, `_3`). |
| PDF | Invisible OCR text layer (searchable, copyable), three quality levels. |
| Paperless-ngx | Multiple profiles, connection test, tags, correspondents, document types, storage paths, custom fields. Success only after the Paperless task is confirmed. API v9 and v10. |
| NAS | SMB 2/3, SFTP (password/key, host key verification), FTPS, FTP. Templated subfolders, consume-folder mode. |
| Queue | Survives app kills and reboots, checks real server reachability, network rules (home network, VPN, mobile data, charging only), duplicate detection. |
| Rules | Set targets and tags automatically by type, sender or keyword. |
| Security | Tokens and passwords encrypted in the Android Keystore (AES-256-GCM), biometric app lock, no cloud backup, certificate pinning for self-signed certificates. |

What has been tested: [docs/TESTBERICHT.md](docs/TESTBERICHT.md) · Known limitations: [docs/EINSCHRAENKUNGEN.md](docs/EINSCHRAENKUNGEN.md) (both in German)

## Installation

ScanVault is not on the Play Store. Ready-made APKs are available under [Releases](../../releases).

| File | For |
|---|---|
| `ScanVault-<version>-arm64-v8a.apk` | almost all current phones (**recommended**) |
| `ScanVault-<version>-armeabi-v7a.apk` | older 32-bit devices |
| `ScanVault-<version>-universal.apk` | if unsure; runs everywhere (larger) |

1. Download the APK to your phone and tap it.
2. Android asks once whether the source (e.g. your browser or "Files") may install apps: allow it.
3. On the first scan, Google Play services downloads the scanner module (a few MB). After that everything works offline.

Updates: just install the new APK over the old one.

## Setup

1. **Add a target:** *Einstellungen → Paperless* or *NAS* → create a profile → *Verbindung testen* (test connection).
   Step-by-step guides (German): [Paperless](docs/PAPERLESS_EINRICHTUNG.md) · [NAS](docs/NAS_EINRICHTUNG.md)
2. **Choose a default target**, optionally add **rules** (e.g. "type = invoice → Paperless, tag *Rechnung*").
3. **Set the network rule:** e.g. home network only, or via VPN as well.
4. **Scan:** tap *Scannen* on the home screen, check the result, *Speichern & hochladen* (save & upload).

## Building

Requirement: [Android Studio](https://developer.android.com/studio) (includes JDK and Android SDK).

```bash
git clone <repo-url> ScanVault
cd ScanVault
export JAVA_HOME="/path/to/Android Studio/jbr"   # Windows: $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
./gradlew testDebugUnitTest      # tests
./gradlew assembleDebug          # debug APKs (package de.scanvault.debug)
./gradlew assembleRelease        # release APKs
```

On Windows use `.\gradlew.bat`. Output: `app/build/outputs/apk/<debug|release>/`.

### Your own release signature

Without a signing config, release APKs are unsigned. To sign them, create your own key:

```bash
keytool -genkeypair -v -keystore scanvault-release.jks -alias scanvault -keyalg RSA -keysize 4096 -validity 10000
```

and add a `keystore.properties` next to it:

```
storeFile=scanvault-release.jks
storePassword=…
keyAlias=scanvault
keyPassword=…
```

Both files are excluded via `.gitignore`. **Back them up:** without the same key you cannot update an installed app.

## Structure

Details in [ARCHITECTURE.md](ARCHITECTURE.md), roadmap in [ROADMAP.md](ROADMAP.md) (German).

```
app/src/main/java/de/scanvault/
  core/        pure Kotlin logic: text analysis, naming, rules, sync policy (unit-tested)
  data/        Room database, settings, file storage
  security/    Keystore encryption, TLS pinning
  scan/ ocr/ pdf/   image processing, ML Kit OCR, PDF with text layer
  transfer/    Paperless client (OkHttp), NAS clients (smbj, JSch, commons-net)
  sync/        upload queue (state machine), WorkManager
  ui/          Jetpack Compose
```

Stack: Kotlin, Jetpack Compose, Room, WorkManager, ML Kit, PdfBox-Android, OkHttp.

## License

[MIT](LICENSE) © 2026 grafs. Use at your own risk, without warranty.
