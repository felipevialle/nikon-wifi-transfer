# DSLR Transfer for Nikon

Open-source Android app that downloads photos and videos from a DSLR over the camera's own Wi-Fi.
Built for and tested with a **Nikon D5300**. It should also work with other cameras that speak PTP/IP:
Nikon bodies with built-in Wi-Fi or a WU-1a/WU-1b adapter and, in principle, other brands that use PTP/IP.

> It started as a replacement for qDslrDashboard, which no longer gets updates. It does one job:
> pick files on the memory card and bring them to the phone, without keeping the app open.

## Features

- **Joins the camera Wi-Fi** from inside the app (Android system prompt), without losing mobile data.
- **Shows thumbnails** of photos (JPG and RAW/NEF) and videos (MOV), grouped by day, with filters.
- **Multi-select**: tap to mark items, tap the circle next to a date to select the whole day, or use
  "Select all" / "Only not downloaded".
- **Background downloads**: they keep going with the screen locked, with the app closed and while you use
  other apps. Progress is shown in a notification with a Cancel button.
- **Recovers from drops**: if the Wi-Fi flickers, the app reconnects and resumes the file where it stopped.
- Marks what was **already downloaded** and saves to the gallery: photos in `Pictures/DSLR Transfer`,
  videos in `Movies/DSLR Transfer`.
- **English and Brazilian Portuguese**: switch with the translate icon in the top bar, or follow the
  system language (on Android 13+ also under *Settings → Apps → DSLR Transfer for Nikon → Language*).

## Requirements

- Android 10 (API 29) or newer.
- A camera with PTP/IP Wi-Fi (Nikon D5300, D3300 + WU-1a, D750, D7200, etc.).

## Usage

1. On the camera: **MENU → Setup (wrench icon) → Wi-Fi → Network connection → Enable**.
2. Open the app and tap **Connect to camera**. Android lists the networks whose name starts with
   `Nikon_WU2` (on the D5300 it looks like `Nikon_WU2_0090B5…`); pick the camera's network.
   The prefix can be changed on the home screen if your camera uses a different name.
   - If the camera network has a password, fill in the password field.
   - Alternative: join the network from the Android Wi-Fi settings and tap **I already joined the camera Wi-Fi**.
3. Select photos/videos and tap **Download**. You can lock the screen.

### Tips for long downloads

- Start with a charged camera battery: Wi-Fi drains it quickly.
- On the camera, raise the **Auto off timers** (Setup → Auto off timers).
- On phones that kill background apps (Samsung, Xiaomi, Motorola…), tap **Allow** on the
  "Long downloads with the screen locked" card to exempt the app from battery optimization.
- Close other apps connected to the camera (WMU, SnapBridge, qDslrDashboard): the camera accepts
  one client at a time.

## Installation

### Download the APK (easiest)

1. On the phone, open the [Releases](https://github.com/felipevialle/nikon-wifi-transfer/releases/latest)
   page and download the `.apk` file.
2. Tap the downloaded file and allow installing from unknown sources when Android asks.

The app is not on the Play Store. Release APKs are always signed with the same key, so new versions
install over the previous one.

### Build from source

```bash
git clone https://github.com/felipevialle/nikon-wifi-transfer.git
```

#### Android Studio

Open the project folder in a recent Android Studio, wait for the Gradle sync and press **Run**.

#### Command line

Requires JDK 17+ and the Android SDK (with `ANDROID_HOME` set, or a `local.properties` with `sdk.dir=...`).

```bash
./gradlew :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. To install it on a phone connected
over USB (with USB debugging on):

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

#### Signed release APK

The release build reads the signing key from a `keystore.properties` file in the project root (ignored by git):

```properties
storeFile=/path/to/release.jks
storePassword=...
keyAlias=release
keyPassword=...
```

or from the environment variables `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` and
`RELEASE_KEY_PASSWORD`. Without them, `./gradlew :app:assembleRelease` produces an unsigned APK.

### Tests

```bash
./gradlew :ptpip:test :app:testDebugUnitTest
```

The protocol tests run against a simulated PTP/IP camera (`FakePtpIpCamera`) that reproduces the handshake,
the session, object listing, thumbnails and chunked downloads.

## How it works

The camera creates a Wi-Fi access point and exposes the **PTP/IP** protocol (CIPA DC-005) on TCP port 15740
at `192.168.1.1` (the app detects the address from the network's DHCP server).

```
phone ──Wi-Fi──▶ camera (192.168.1.1:15740)
   command channel: OpenSession, GetObjectHandles, GetObjectInfo, GetThumb, GetPartialObject
   event channel:   camera events and keep-alive probes
```

- **Network without internet**: the app registers a `NetworkRequest` for the camera Wi-Fi and opens its
  sockets through `Network.socketFactory`. Android then neither falls back to mobile data nor drops the
  connection for "no internet".
- **Background work**: downloads run in a foreground service of type `connectedDevice`, holding a partial
  wake lock and a Wi-Fi lock. The service keeps the process alive and, with it, the camera network request.
- **1 MB chunks** (`GetPartialObject`): progress reporting, resuming after drops, and thumbnail requests
  interleaved with the download. If the camera does not support it, the app falls back to `GetObject`
  (whole file).
- **Gallery**: files are written through `MediaStore` (no storage permission needed) and stay pending until
  complete.
- **Languages**: per-app language via AppCompat (`AppCompatDelegate.setApplicationLocales`); the choice is
  stored by the system on Android 13+ and by AppCompat on older versions.

### Project layout

```
ptpip/   Pure Kotlin (no Android) PTP/IP library + tests with a simulated camera
app/     Android app (Jetpack Compose)
  wifi/      Joining the camera Wi-Fi (WifiNetworkSpecifier / current network)
  camera/    Camera session, listing, thumbnails and cache
  download/  Queue, foreground service, notifications and gallery writer
  ui/        Connect and gallery screens, language menu
```

Translations live in `app/src/main/res/values/strings.xml` (English, default) and
`app/src/main/res/values-pt-rBR/strings.xml`. To add a language, add a `values-xx` folder, list it in
`res/xml/locales_config.xml`, `localeFilters` in `app/build.gradle.kts` and the menu in `ui/LanguageMenu.kt`.

## Troubleshooting

| Symptom | What to check |
|---|---|
| "Camera Wi-Fi not found" | Is the camera Wi-Fi on? Does the network name start with the configured prefix? Some phones need Location turned on to scan for networks. |
| "The camera did not respond at 192.168.1.1" | Is the phone on the camera network? Try entering the IP under *Advanced options*. |
| "The camera refused the connection" | Another app is connected to the camera. Close it, then turn the camera Wi-Fi off and on. |
| Download stops with the screen locked | Exempt the app from battery optimization; raise the camera's auto off timer. |

To debug the protocol from a computer joined to the camera Wi-Fi, [gphoto2](http://www.gphoto.org/)
helps confirm that the camera answers: `gphoto2 --port ptpip:192.168.1.1 --list-files`.

## Known limitations

- Tested on a real Nikon D5300 only. Reports for other cameras are welcome in the issues.
- If the system force-stops the process, the queue in progress is lost (files already finished stay saved).
- Files over 4 GB are not supported (32-bit `GetPartialObject` limit; the D5300 records at most 4 GB per video).

## Contributing

Issues and pull requests are welcome. When reporting a problem, include the camera model, the Android
version and the message shown by the app.

## License

Released under the MIT License. See [LICENSE](LICENSE).

Nikon and D5300 are trademarks of Nikon Corporation. This project is not affiliated with or endorsed by Nikon.
