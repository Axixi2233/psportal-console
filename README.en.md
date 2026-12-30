# PS Portal Console (`psportal-console`)

[简体中文](README.md) | **English**

A zero-dependency, lightweight console, global quick sidebar, mini launcher, built-in Wi-Fi manager, USB-C wired ADB switcher, and wireless APK installer built specifically for the **PlayStation Portal** (custom Android 13 firmware) — package name `cn.axi.psportal`, current version `v1.3.1`, APK size only ~**108 KB**. Styled to match the PS Portal's official charcoal palette with an OEM-grade **Android 13 AGSL Liquid Glass** interface, it neither replaces the default system launcher nor modifies the system partition; all permissions and settings persist in `/data`.

![Portal Console Main UI](docs/screenshot-home.jpg)

| Global Quick Sidebar (Native Charcoal Liquid Glass) | Wireless LAN QR APK Installer |
| :---: | :---: |
| ![Quick Sidebar](docs/screenshot-sidebar.jpg) | ![Wireless App Installer](docs/screenshot-install.jpg) |

> **Important Notes on Reboot vs. Sleep**
> - **Everyday Sleep / Standby (short press power button)**: All features (hotkey summon, installed apps, wireless ADB, force-stop background apps) remain active without needing a PC or hardware bootloader.
> - **Full Shutdown / Cold Reboot**: Because Sony's system layer blocks all non-officially signed `/data/app` processes on cold boot, you still need to run the boot unlock flow after a full reboot. Once unlocked and the console is opened, accessibility hotkeys, screen timeout settings, and wireless ADB are automatically restored.
> - **China Wi-Fi Captive Portal Check Setting**: Saved in system settings and stays active even after a reboot before re-running the boot unlock.

---

## Core Features

1. **Global Quick Sidebar (Matching PS Portal's Native Feel)**: Swipe **left from the top-right edge of the screen** inside the console or any third-party app (or tap the top-right icon on the main screen) to pull out the frosted charcoal sidebar (it automatically yields on Sony's native UI to preserve the stock sidebar, and automatically falls back to an embedded in-app drawer inside the console even if Accessibility / ADB permissions are not yet granted). Includes **Brightness / Volume sliders**, **Back to Console** (`Portal 控制台`), **Wi-Fi Networks** (`Wi-Fi 网络`), **Wireless ADB** (`无线 ADB`), **USB Mode** (`USB 模式`), **Screen Timeout** (`息屏时长`), **Network Check** (`联网校验`), **Sleep Now** (`立即息屏`), **Settings / Native UI** (`设定 / 原生界面`), and a dedicated **System Back** button (`系统返回键`) at the bottom (tapping it does not dismiss the sidebar, allowing consecutive back presses), with full touch and DualSense D-pad support.
2. **Built-in Wi-Fi Network Manager (Switch Wi-Fi Even Without PSN Sign-In)**: Open **Wi-Fi Networks** from the Quick Sidebar or by tapping the top-right status capsule on the main screen to scan nearby 2.4 GHz / 5 GHz networks, one-tap switch between saved networks, forget old hotspots (such as `PSPortalJailbreak`), or connect to new encrypted networks via an embedded password overlay positioned cleanly above Sony's soft keyboard. Keeps `adb_enabled=1` with automatic loopback TCP `5555` RSA-auth fallback so Wi-Fi switching stays reliable even across disconnects or after unplugging an ESP32 bootloader — no need to return to Sony's OOBE screens.
3. **USB-C Wired ADB Mode Switcher (No Bootloader Unlock, Volatile & Reboot-Safe)**: Tap **USB Mode** (`USB 模式`) in the Quick Sidebar to toggle the hardware USB mux between default DualSense host mode and USB-C wired ADB peripheral mode for high-speed `adb push` / `adb install` over a data USB-C cable. Because the SoC shares a single USB controller with the internal DualSense hub, the built-in controller temporarily disconnects while in USB-C mode; simply tap the Quick Sidebar item or the amber header capsule on the main screen (or reboot) to restore DualSense and PS Link cleanly.
4. **Global Hotkey Summon**: Press **Volume+ and Volume− simultaneously** from any screen (110 ms combo window; single taps and long presses for volume adjustment remain unaffected) to summon **Portal Console**; double-press the Back button to return to the native PS Portal UI.
5. **Wireless QR Code APK Installer (Zero External Dependencies, No PC Required)**: Tap **`+ Install App`** (`+ 安装应用`) on the right side of the **All Apps** (`全部应用`) section to start an on-demand local LAN upload server and display a native QR code (closing the dialog automatically stops the server). Scan the QR code with a phone or PC browser to upload `.apk` files (supports multi-file batch installation with real-time two-stage progress). Installation is performed silently via local loopback ADB using `exec:cmd package install -r -S` with automatic cleanup of temporary files, completely bypassing Sony's restricted package installer dialog.
6. **Mini Launcher & Multi-Criteria Sorting**: 4-column landscape frosted Liquid Glass cards supporting cyclic sorting by **Recently Used / Install Time / Name (A–Z & Pinyin)** with persistent memory. The top-right status bar mirrors the official aesthetic, showing free storage, Wi-Fi icon, battery percentage / charging status, and clock.
7. **Real Running Process List & Stop / Uninstall Apps**: Built-in pure-Java loopback wireless ADB client (`127.0.0.1`, supporting both TLS and TCP `5555` RSA fallback) that reads live running processes in real time:
   - The top **Running** (`正在运行`) section lets you tap **Stop** (`停止`) or press `□` on the controller to terminate an individual background app, with **`Clear Background`** (`清理后台`, controller `△`) and a refresh icon on the right;
   - In the bottom **All Apps** (`全部应用`) section, long-press an app or press `□` to open an embedded uninstall confirmation dialog (avoiding PS Portal's native `AlertDialog` compatibility issues).
8. **Self-Healing Recovery & China Network Optimization**:
   - After a cold reboot and re-unlock, automatically hot-reloads its own accessibility service (preserving Sony's native `KeyDispatchService` throughout), restores wireless ADB, and rediscovers the mDNS port;
   - One-tap toggle for China Wi-Fi captive portal check (`connect.rom.miui.com` / `connectivitycheck.platform.hicloud.com` with strict HTTPS verification disabled), persisted in system settings and revertible to defaults at any time.

---

## Companion ESP32 Boot Firmware (`psportal-esp32`)

If you want out-of-the-box automated deployment of this console (without manually running ADB install, permission grants, and key provisioning), consider using the companion open-source project:

- **ESP32 Boot Firmware Repository**: [Axixi2233/psportal-esp32](https://github.com/Axixi2233/psportal-esp32)
  - Supports **PS Portal ≤ 7.3.0 (standalone merged firmware bundles for 6.0.0 / 7.3.0 and 5.1.0, Android 13)** on **ESP32-S3** (also compatible with ESP32 / ESP32-C3); **7.3.2** has community reports of TLS 46 failures, and **8.0.0 (Android 15)** is currently unsupported;
  - Bundles `portal-console.apk` by default, automatically installing the app, granting persistent permissions, and writing the loopback public key (`portal@local`) to `/data/misc/adb/adb_keys` during boot;
  - Adapted for China Wi-Fi captive portal endpoints (Xiaomi / Huawei Captive Portal) and supports multiple trigger entry points: **Settings → Legal Notices → Other Documents → any item**, the system update details page, and the signed-out PSN login page;
  - Supports `--export` to generate a single 4 MB firmware image that can be flashed directly via web-based `esptool-js`.

---

## Prebuilt Downloads (Boot Firmware + Portal Console + Adapted Streaming Clients)

Includes the **ESP32-S3 boot firmware (with Portal Console built in)**, **PS Portal-adapted Moonlight (PC streaming)**, and **Remotelight / 遥光 (PS streaming)**:

- **Quark Cloud Drive**: https://pan.quark.cn/s/98175eaa323b
- **Baidu Netdisk**: https://pan.baidu.com/s/1HD2SSlBt2tfgmnWGoEsKOA?pwd=axix (Extraction code: `axix`)

---

## Building & Custom Signing

### 1. Direct Build
```powershell
.\gradlew.bat assembleRelease
```
Without custom signing configured, `debug` uses the default Android debug keystore and `release` outputs an unsigned APK.

### 2. Optional: Configure Local Release Signing (Not Committed to Git)
Append the following properties to `local.properties` in the project root (both `local.properties` and `*.keystore` are listed in `.gitignore`):
```properties
sdk.dir=D\:\\Android\\SDK
signing.storeFile=your.keystore
signing.storePassword=your_store_password
signing.keyAlias=your_key_alias
signing.keyPassword=your_key_password
```
(You can also inject these via environment variables: `SIGNING_STORE_FILE` / `SIGNING_STORE_PASSWORD` / `SIGNING_KEY_ALIAS` / `SIGNING_KEY_PASSWORD`.)

---

## First-Time Installation & One-Shot Setup (Manual ADB)

> If you are using the custom ESP32-S3 boot firmware with `portal-console.apk` pre-integrated (see [Axixi2233/psportal-esp32](https://github.com/Axixi2233/psportal-esp32)), the boot script automatically handles installation, permissions, and loopback key provisioning—you can skip this section.

Assuming your device address is `192.168.x.x:5555` (PS Portal strips the stock Android Settings app; the first time you run `adb connect <IP>:5555` from a new computer, simply select **Always allow → Allow** on the Portal screen):

```powershell
$DEV = "192.168.x.x:5555"

# 1) Install APK
adb -s $DEV install -r app\build\outputs\apk\release\app-release.apk

# 2) Grant persistent system permissions (saved in /data, survives reboots)
adb -s $DEV shell pm grant cn.axi.psportal android.permission.WRITE_SECURE_SETTINGS
adb -s $DEV shell appops set cn.axi.psportal GET_USAGE_STATS allow
adb -s $DEV shell appops set cn.axi.psportal WRITE_SETTINGS allow
adb -s $DEV shell settings put global adb_allowed_connection_time 0
adb -s $DEV shell settings put global adb_wifi_enabled 1

# 3) Enable Accessibility Service (be sure to keep Sony's native KeyDispatchService)
adb -s $DEV shell settings put secure enabled_accessibility_services "com.playstation.qlite.services.audioservicehost/com.playstation.qlite.services.keydispatch.KeyDispatchService:cn.axi.psportal/cn.axi.psportal.PortalHotkeyService"
adb -s $DEV shell settings put secure accessibility_enabled 1

# 4) Authorize the dedicated local loopback ADB key (used to inspect live processes, stop, and uninstall apps)
adb -s $DEV shell 'logcat -c; am start -n cn.axi.psportal/.PortalLauncherActivity --ez trigger_tcp_pair true; sleep 2; PUB=$(logcat -d -s PortalConsole:I | grep "PORTAL_ADB_PUBKEY=" | tail -n 1 | sed "s/.*PORTAL_ADB_PUBKEY=//"); if [ -n "$PUB" ]; then service call adb 1 i32 1 s16 "$PUB"; fi; sleep 1; am start -n cn.axi.psportal/.PortalLauncherActivity'
```

> **Tip**: If your cold-reboot bootloader overwrites `/data/misc/adb/adb_keys` on every boot—causing the console's wireless loopback ADB to show as unauthorized—append `PORTAL_ADB_PUBKEY` from `logcat` to `/data/misc/adb/adb_keys` in your boot script, or re-run step 4 above.

### First-Time Usage Tips
1. Open **Portal Console** and verify that the green badge at the top reads `无线ADB <IP>:<port> • 已就绪` (Wireless ADB Ready).
2. Swipe left from the top-right edge (or tap the top-right sliders icon) to open the Quick Sidebar, switch **Network Check** (`联网校验`) to **China** (`国内`) if needed (takes effect after reconnecting Wi-Fi and persists across reboots), and adjust **Screen Timeout** (`息屏时长`) to your preference (e.g., `5分钟` / 5 min).
3. Tap **`+ Install App`** (`+ 安装应用`) next to **All Apps** (`全部应用`) and scan the QR code with your phone browser to wirelessly install Moonlight, Remotelight, LocalSend, or any other APK.
4. For daily use, prefer **short-pressing the power button to sleep** rather than shutting down.

---

## Uninstall / Restore
```powershell
adb shell settings put secure enabled_accessibility_services com.playstation.qlite.services.audioservicehost/com.playstation.qlite.services.keydispatch.KeyDispatchService
adb uninstall cn.axi.psportal
```

---

## License
This project is open-sourced under the [MIT License](LICENSE).
