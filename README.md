# APK Manager

**APK Manager** is an open-source Android utility that empowers your device with on-device ADB capabilities over Wireless Debugging. It features silent APK installations, GitHub release checks, an in-app self-updater, and a curated real-time open-source App Store.

---

## Features

- **On-Device ADB via Wireless Debugging**: Connects to the local Android ADB daemon directly using TLS pairing and mDNS auto-discovery without requiring a computer or root.
- **Guided Wireless Setup**: A live checklist (Developer options, Wi-Fi, Wireless debugging, pairing) that reads the real system state and connects automatically as soon as Wireless debugging is on.
- **Code-Only Pairing**: The pairing port is found over mDNS, so you only type the 6-digit code — in the app or as a reply to the pairing notification. Pairing connects right away.
- **Keeps Wireless Debugging On**: After the first connection the app grants itself `WRITE_SECURE_SETTINGS` over ADB and switches Wireless debugging back on by itself after reboots or Wi-Fi changes (can be turned off).
- **Install methods**: Enable local installs to use the built-in package service after leaving Wi-Fi. APK Manager tries the built-in service first, then authorized Shizuku in ADB mode, then Wireless ADB. Installs can also use Android’s confirmation screen. A failed commit is never automatically retried on a second backend.
- **Download checks**: Verify the expected package name, require signing information, and compare all current signers and the version code before updating. Key rotation requires separate review. A first install has no previous certificate to compare, so choose sources you trust.
- **Adaptive layout**: Small screens show one pane at a time. Wider screens use a navigation rail and show app details alongside the list when there is room.
- **Package Manager**: Inspect installed applications, package names, version names/codes, and uninstall apps cleanly.
- **GitHub App Updater**: Automatically scans installed open-source apps, queries the GitHub Releases API, and offers one-tap updates.
- **Self-Update Engine**: Checks for updates to APK Manager itself from `Yoni-Raich/apk-adb-manager-app` and verifies the package and signature before installation.
- **Curated App Store**: Discover and install open-source Android tools (YouTube Downloader, StreamFlix, Hey Mike) with live status tracking (Not Installed / Update Available / Up to date).
- **Dynamic Real-Time Catalog**: The Store catalog is powered by `store_apps.json` fetched directly from GitHub with offline fallback, enabling new apps to be added instantly without app updates.

---

## Included Store Apps

| App | Description | GitHub Repository |
| :--- | :--- | :--- |
| **YouTube Downloader** | Download YouTube and Suno videos, audio, and cover art | [`Yoni-Raich/youtube-downloader-releases`](https://github.com/Yoni-Raich/youtube-downloader-releases) |
| **StreamFlix** | Stream movies and TV series with multi-source scrapers | [`Haim098/streamflix-releases`](https://github.com/Haim098/streamflix-releases) |
| **Hey Mike** | Voice-enabled autonomous Android AI assistant | [`Yoni-Raich/hey-mike`](https://github.com/Yoni-Raich/hey-mike) |

---

## How It Works

1. **Enable Wireless Debugging**:
   - Go to **Settings > System > Developer Options**.
   - Turn on **Wireless Debugging**.
2. **Pair & Connect**:
   - Open **APK Manager** and tap the Wireless ADB card.
   - Follow the checklist. When asked to pair, open **Pair device with pairing code** and enter only the 6-digit code.
   - The app connects on its own — no port to type.
3. **Install & Update**:
   - Install APKs from device storage. Review the package name before tapping Install.
   - Use the **App Store** or **GitHub App Updater** for one-click silent updates.

---

### Without Wi-Fi

1. Connect to trusted Wi-Fi. Tap the status banner on **Home**, then **Enable local installs**.
2. Follow the Wireless ADB checklist if needed. An existing pairing works. No second app or code is needed.
3. Wait for **Ready without Wi-Fi**. You can now install APKs from storage and remove apps without Wi-Fi. Downloads still need internet access.
4. After a restart or if Android closes APK Manager, open the app on Wi-Fi again. It starts the service when Wireless ADB reconnects. If automatic reconnect is off, tap **Connect**.

**Control access** — Tap **Turn off local installs** to stop the built-in service and disable automatic start. **Disconnect** ends the current session. **Forget pairing** also switches off local installs. Shizuku access is separate.

**How it works** — The paired ADB connection starts a package-only helper for the primary profile. It sends the app a private Binder for this session. The app checks the shell UID and a single-use launch token. The helper checks the app UID and profile on each request and exits when the app process dies. It has no listening network port. Some Android builds may block the internal system APIs used at startup.

#### Optional Shizuku backup

1. In **Install methods**, tap **Shizuku backup**, then **Get Shizuku** to visit its [official download page](https://shizuku.rikka.app/download/).
2. [Start Shizuku](https://shizuku.rikka.app/guide/setup/) in ADB mode (version 12 or later). For wireless setup, pair in Shizuku once, then tap **Start**. Repeat **Start** after a restart.
3. Return to APK Manager, tap **Allow access** and approve in Shizuku. To revoke access, open Authorized applications in Shizuku.

### Pairing and reconnect

APK Manager keeps its key in private app storage and renews the client certificate without rotating the key. When the app is visible it watches Wi-Fi changes and checks the current ADB port. Clearing app data, revoking a key in Android or explicitly forgetting it requires a new pairing. Android may also expire inactive keys. APK Manager displays the timeout status and leaves this global developer setting unchanged.

## Technical Stack

- **UI**: Jetpack Compose, Material 3 (Google Play-style palette), Material Icons Extended, real launcher icons via PackageManager
- **Architecture**: Clean Architecture with MVVM, Kotlin Coroutines, and StateFlow
- **ADB Protocol**: Kadb (pure Kotlin on-device ADB protocol implementation over TLS with BouncyCastle certificate management)
- **Networking**: Real-time GitHub Releases REST API integration with CPU architecture APK matching (`arm64-v8a`, `armeabi-v7a`, `universal`)
- **Storage**: Jetpack DataStore Preferences

---

## Building from Source

```bash
git clone https://github.com/Yoni-Raich/apk-adb-manager-app.git
cd apk-adb-manager-app
./gradlew assembleDebug
```

Compiled APK will be generated at:
`app/build/outputs/apk/debug/app-debug.apk`

---

## License

Apache License 2.0
