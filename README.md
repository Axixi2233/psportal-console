# PS Portal Console (`psportal-console`)

专为 **PlayStation Portal**（Android 13 定制系统）打造的零依赖轻量级控制台、迷你启动器与本机进程管理工具（包名 `cn.axi.psportal`）。不替换系统默认桌面，不修改系统分区，全部配置持久化在 `/data`，重启后免电脑、免硬件触发器持续可用。

---

## 核心功能
1. **全局快捷键呼出**：在任意界面同时按下 **音量+ 与 音量-**（110ms 组合窗口，单按调音互不干扰）即可秒开 **Portal 控制台**；双击返回键切回 PS Portal 原生界面。
2. **迷你启动器**：4 列横屏圆角大卡片网格，显示应用名称与完整包名，原生适配 DualSense 十字键/摇杆与触屏；顶部实时显示 `/data` 剩余空间、电量、时间与无线 ADB 地址。
3. **真实运行列表与停止/卸载应用**：通过本机回环无线 ADB-TLS（`127.0.0.1`）实时读取存活进程：
   - 上方「正在运行」栏支持点击「停止」/ 手柄 `□` 结束单个后台应用，或按 `△` 一键清理全部后台应用；
   - 下方「全部应用」栏长按或按 `□` 弹出内嵌确认卸载弹窗（免疫系统 `AlertDialog` 兼容问题）。
4. **原生无线 ADB 重启自启**：利用 Android 13 原生无线调试（`adb_wifi_enabled`）+ 持久化 `WRITE_SECURE_SETTINGS` 授权，每次重启连上 Wi-Fi 后自动开启无线 ADB 并在顶部显示 `IP:端口`。
5. **一键修复 Wi-Fi 联网校验（Captive Portal）**：一键将默认联网检测节点切换为国内节点（`connect.rom.miui.com` / `connectivitycheck.platform.hicloud.com`），解决 PS Portal 不挂代理无法通过 Wi-Fi 联网校验的问题；再次点击可随时恢复默认。
6. **常用系统工具**：一键切换息屏时间（1 / 5 / 10 / 30 分钟）、一键息屏、一键返回 PS Portal 原生界面（进系统设置/Wi-Fi）。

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

## 首次安装与一键初始化（仅需首次通过 ADB 执行一次）

以设备地址 `192.168.x.x:5555` 为例：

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

# 4) 一次性永久授权本机专属 ADB 密钥（用于本机查看真实进程、停止与卸载应用）
adb -s $DEV shell 'logcat -c; am start -n cn.axi.psportal/.PortalLauncherActivity --ez trigger_tcp_pair true; sleep 1.5; PUB=$(logcat -d -s PortalConsole:I | grep "PORTAL_ADB_PUBKEY=" | tail -n 1 | sed "s/.*PORTAL_ADB_PUBKEY=//"); if [ -n "$PUB" ]; then service call adb 1 i32 1 s16 "$PUB"; fi; sleep 1; am start -n cn.axi.psportal/.PortalLauncherActivity'
```

### 首次使用建议
1. 打开 **Portal 控制台**，确认顶部绿标显示 `无线ADB <IP>:<端口> • 已就绪`。
2. 点击顶部 **`联网校验: 默认`** 切换为 **`联网校验: 国内`**（重连 Wi-Fi 或重启后生效）。
3. 点击顶部 **`息屏: ...`** 调整到习惯的息屏时长（如 `5分钟`）。

---

## 卸载 / 还原
```powershell
adb shell settings put secure enabled_accessibility_services com.playstation.qlite.services.audioservicehost/com.playstation.qlite.services.keydispatch.KeyDispatchService
adb uninstall cn.axi.psportal
```

---

## License
本项目基于 [MIT License](LICENSE) 开源。
