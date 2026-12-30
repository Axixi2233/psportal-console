# PS Portal Console (`psportal-console`)

**简体中文** | [English](README.en.md)

专为 **PlayStation Portal**（Android 13 定制系统）打造的零依赖轻量级控制台、全局快捷侧边栏、迷你启动器、内置 Wi-Fi 管理器、USB-C 有线 ADB 切换与无线装包工具（包名 `cn.axi.psportal`，当前版本 `v1.3.1`，APK 仅约 **108 KB**）。采用与 PS Portal 官方黑灰色调统一的原厂级 **Android 13 AGSL 液态玻璃（Liquid Glass）** 界面，不替换系统默认桌面，不修改系统分区，全部权限与配置持久化保存在 `/data`。

![Portal 控制台主界面](docs/screenshot-home.jpg)

| 全局快捷侧边栏（原生黑灰液态玻璃） | 局域网扫码无线安装 APK |
| :---: | :---: |
| ![快捷侧边栏](docs/screenshot-sidebar.jpg) | ![无线安装应用](docs/screenshot-install.jpg) |

> **关于重启与待机的重要说明**
> - **日常休眠 / 待机（短按电源键）**：全部功能（快捷键呼出、已装应用、无线 ADB、强杀后台）持续有效，无需电脑或硬件引导器。
> - **彻底关机 / 冷重启**：由于 Sony 系统层在冷启动时会拦截所有非官方签名的 `/data/app` 进程，重启后仍需先走一遍引导解锁流程；解锁打开控制台后会自动恢复无障碍热键、息屏设置与无线 ADB。
> - **国内 Wi-Fi 联网校验设置**：保存在系统配置中，重启后即便暂未重新引导也会持续生效。

---

## 核心功能

1. **全局快捷侧边栏（对齐 PS Portal 原生手感）**：在控制台及任意第三方应用内从**屏幕右上角向左滑动**（或点击主界面右上角图标）即可拉出黑灰雾面侧边栏（在索尼原生界面自动让位，保留原生侧边栏；若尚未完成 ADB / 无障碍授权，在控制台内会自动降级为窗口内嵌抽屉打开，音量与返回原生界面照常可用）。集成 **亮度 / 音量滑块**、**Portal 控制台**、**Wi-Fi 网络**、**无线 ADB**、**USB 模式**、**息屏时长**、**国内联网校验**、**立即息屏**、**设定 / 原生界面** 以及底部独立的 **系统返回键**（点按不关闭侧边栏，支持连续返回），全面支持触屏与 DualSense 方向键调节。
2. **内置 Wi-Fi 网络管理器（未登录 PSN 也能直接切网）**：点击侧边栏「Wi-Fi 网络」或主界面右上角状态胶囊即可打开液态玻璃 Wi-Fi 浮层，支持自动扫描附近 2.4G/5G 网络、已保存热点一键切换、忘记旧热点（如 `PSPortalJailbreak`）以及窗口内嵌密码输入连新网；通过 `adb_enabled=1` + 本机 TCP `5555` RSA 回退认证，即便切换网络或拔掉 ESP32 断网后也不断连，无需切回索尼原生 OOBE 页面。
3. **USB-C 有线 ADB 模式切换（免拆免解锁 BL，重启自动恢复）**：点击侧边栏「USB 模式」即可切换硬件 USB Mux，在「手柄模式（默认）」与「USB 有线 ADB 模式」之间切换；连上带数据的 Type-C 线后即可通过电脑高速有线 `adb push` / `adb install`（受硬件单控制器互斥限制，切入有线 ADB 时内置 DualSense 暂时断开，触屏点击侧边栏或主界面顶栏琥珀色胶囊即可一键切回手柄模式，重启亦自动恢复）。
4. **全局快捷键呼出**：在任意界面同时按下 **音量+ 与 音量-**（110ms 组合窗口，单按/长按调音互不干扰）即可呼出 **Portal 控制台**；双击返回键切回 PS Portal 原生界面。
5. **无线扫码安装应用（零外部依赖、免连电脑）**：点击主界面「全部应用」右侧 **`+ 安装应用`**，自动按需启动临时局域网上传服务并生成原生二维码（关闭弹窗即自动停服）；手机或电脑浏览器扫码上传 `.apk`（支持多选连续安装与实时双段进度），由本机回环 ADB 通过 `exec:cmd package install -r -S` 静默安装并自动清理临时包，彻底绕过 Sony 受限的安装器弹窗。
6. **迷你启动器与多维排序**：4 列横屏轻雾液态玻璃卡片，支持 **最近使用 / 安装时间 / 名称（中英拼音）** 循环排序并持久记忆；右上角以官方风格显示剩余存储、Wi-Fi 图标、电量百分比/充电状态与时钟。
7. **真实运行列表与停止/卸载应用**：内置纯 Java 回环无线 ADB 客户端（`127.0.0.1`，支持 TLS 与 TCP `5555` RSA 自动回退），实时读取存活进程：
   - 上方「正在运行」栏支持点击「停止」/ 手柄 `□` 结束单个后台应用，右侧集成 **`清理后台`**（手柄 `△`）与刷新图标；
   - 下方「全部应用」栏长按或按 `□` 弹出窗口内嵌卸载确认框（规避 PS Portal 原生 `AlertDialog` 兼容问题）。
8. **自愈恢复与国内网络优化**：
   - 冷重启重新引导后自动热重载自身无障碍服务（全程保留 Sony 原生 `KeyDispatchService`）、恢复无线 ADB 与 mDNS 端口重发现；
   - 一键切换国内 Wi-Fi 联网校验（`connect.rom.miui.com` / `connectivitycheck.platform.hicloud.com` 并关闭 HTTPS 强校验），配置持久化保存在系统设置中，随时可恢复默认。

---

## 配套 ESP32 引导固件（`psportal-esp32`）

如果你希望开箱自动部署本控制台（免手动执行 ADB 安装、授权与密钥写入），推荐配合姊妹开源项目使用：

- **ESP32 引导固件仓库**：[Axixi2233/psportal-esp32](https://github.com/Axixi2233/psportal-esp32)
  - 适用于 **PS Portal ≤ 7.3.0（提供 6.0.0 / 7.3.0 与 5.1.0 独立合并固件包，Android 13）**，支持 **ESP32-S3**（亦兼容 ESP32 / ESP32-C3）；**7.3.2** 已有社区 TLS 46 失败反馈，**8.0.0（Android 15）** 暂不支持；
  - 默认内置本项目的 `portal-console.apk`，引导时自动完成安装、授予持久化权限并将本机回环公钥（`portal@local`）写入 `/data/misc/adb/adb_keys`；
  - 已适配国内 Wi-Fi 联网校验节点（小米 / 华为 Captive Portal），支持 **设定 → 法律信息 → 其他文件 → 任意一个选项**、系统更新详情页与未登录 PSN 登录页多入口触发；
  - 支持 `--export` 一键导出 4 MB 单文件固件，可直接通过网页版 `esptool-js` 刷写。

---

## 成品下载（引导固件 + Portal 控制台 + 适配版串流端）

包含 **ESP32-S3 引导固件（已内置 Portal 控制台）**、**PS Portal 适配版月光（PC 串流）** 以及 **遥光（PS 串流）**：

- **夸克网盘**：https://pan.quark.cn/s/98175eaa323b
- **百度网盘**：https://pan.baidu.com/s/1HD2SSlBt2tfgmnWGoEsKOA?pwd=axix （提取码：`axix`）

---

## 构建与自定义签名

### 1. 直接编译
```powershell
.\gradlew.bat assembleRelease
```
未配置自定义签名时，`debug` 使用 Android 默认调试签名，`release` 输出未签名包。

### 2. 可选：配置本地正式签名（不提交到 Git）
在项目根目录 `local.properties` 中追加以下配置（`local.properties` 与 `*.keystore` 均已加入 `.gitignore`）：
```properties
sdk.dir=D\:\\Android\\SDK
signing.storeFile=your.keystore
signing.storePassword=your_store_password
signing.keyAlias=your_key_alias
signing.keyPassword=your_key_password
```
（也支持通过环境变量 `SIGNING_STORE_FILE` / `SIGNING_STORE_PASSWORD` / `SIGNING_KEY_ALIAS` / `SIGNING_KEY_PASSWORD` 注入。）

---

## 首次安装与一键初始化（手动 ADB 方式）

> 如果你使用的是已集成 `portal-console.apk` 的定制版 ESP32-S3 引导固件（见 [Axixi2233/psportal-esp32](https://github.com/Axixi2233/psportal-esp32)），引导脚本会自动完成安装、授权和本机回环密钥写入，可跳过本节。

以设备地址 `192.168.x.x:5555` 为例（PS Portal 精简了 Android 原生「设置」App，首次用新电脑 `adb connect <IP>:5555` 时在 Portal 屏幕上点选「一律允许 → 允许」即可）：

```powershell
$DEV = "192.168.x.x:5555"

# 1) 安装 APK
adb -s $DEV install -r app\build\outputs\apk\release\app-release.apk

# 2) 授予持久化系统权限（保存在 /data，重启不丢）
adb -s $DEV shell pm grant cn.axi.psportal android.permission.WRITE_SECURE_SETTINGS
adb -s $DEV shell appops set cn.axi.psportal GET_USAGE_STATS allow
adb -s $DEV shell appops set cn.axi.psportal WRITE_SETTINGS allow
adb -s $DEV shell settings put global adb_allowed_connection_time 0
adb -s $DEV shell settings put global adb_wifi_enabled 1

# 3) 启用无障碍服务（务必保留索尼原生的 KeyDispatchService）
adb -s $DEV shell settings put secure enabled_accessibility_services "com.playstation.qlite.services.audioservicehost/com.playstation.qlite.services.keydispatch.KeyDispatchService:cn.axi.psportal/cn.axi.psportal.PortalHotkeyService"
adb -s $DEV shell settings put secure accessibility_enabled 1

# 4) 授权本机专属回环 ADB 密钥（用于本机查看真实进程、停止与卸载应用）
adb -s $DEV shell 'logcat -c; am start -n cn.axi.psportal/.PortalLauncherActivity --ez trigger_tcp_pair true; sleep 2; PUB=$(logcat -d -s PortalConsole:I | grep "PORTAL_ADB_PUBKEY=" | tail -n 1 | sed "s/.*PORTAL_ADB_PUBKEY=//"); if [ -n "$PUB" ]; then service call adb 1 i32 1 s16 "$PUB"; fi; sleep 1; am start -n cn.axi.psportal/.PortalLauncherActivity'
```

> **提示**：如果你使用的冷重启引导工具每次都会覆盖 `/data/misc/adb/adb_keys`，导致引导后控制台无线回环提示未授权，请在引导脚本中把 `logcat` 里的 `PORTAL_ADB_PUBKEY` 追加到 `/data/misc/adb/adb_keys`，或重新执行一次上方第 4 步。

### 首次使用建议
1. 打开 **Portal 控制台**，确认顶部绿标显示 `无线ADB <IP>:<端口> • 已就绪`。
2. 从右上角向左滑出快捷侧边栏（或点击右上角滑块图标），将 **`联网校验`** 切换为 **`国内`**（重连 Wi-Fi 后生效，重启持久保留），并把 **`息屏时长`** 调整为习惯时长（如 `5分钟`）。
3. 点击「全部应用」右侧 **`+ 安装应用`**，手机浏览器扫码即可无线安装遥光、月光、LocalSend 等任意 APK。
4. 日常尽量用**短按电源键休眠**代替关机。

---

## 卸载 / 还原
```powershell
adb shell settings put secure enabled_accessibility_services com.playstation.qlite.services.audioservicehost/com.playstation.qlite.services.keydispatch.KeyDispatchService
adb uninstall cn.axi.psportal
```

---

## License
本项目基于 [MIT License](LICENSE) 开源。
