package cn.axi.psportal;

import android.Manifest;
import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.text.Collator;
import java.util.Locale;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * System, app-listing, background process stopping, and wireless ADB helpers for PS Portal.
 */
final class PortalSystemHelper {
    private static final String TAG = "PortalConsole";
    static final String STOCK_HOME_PACKAGE = "com.playstation.qlite.qmaster";
    static final String STOCK_HOME_ACTIVITY = "com.playstation.qlite.qmaster.MainActivity";
    static final String SONY_KEY_DISPATCH_SERVICE =
            "com.playstation.qlite.services.audioservicehost/com.playstation.qlite.services.keydispatch.KeyDispatchService";
    private static final long A11Y_REBIND_CHECK_DELAY_MS = 1200L;
    private static final long A11Y_REBIND_TOGGLE_GAP_MS = 250L;
    private static final long A11Y_REBIND_COOLDOWN_MS = 10_000L;
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final ExecutorService USB_MODE_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final CopyOnWriteArrayList<UsbModeStateListener> USB_MODE_LISTENERS =
            new CopyOnWriteArrayList<>();
    private static final String USB_HUB_POWER_CTRL_PATH =
            "/sys/devices/platform/soc/soc:qcom,usb-hub-data/hubPowerCtrl";
    private static final String USB_HUB_ALL_POWER_CTRL_PATH =
            "/sys/devices/platform/soc/soc:qcom,usb-hub-data/hubAllPowerCtrl";
    private static final String USB_UDC_STATE_PATH =
            "/sys/class/udc/4e00000.dwc3/state";
    private static final String NSD_ADB_TLS_CONNECT = "_adb-tls-connect._tcp.";
    private static volatile boolean sUsbModeSwitching;
    private static volatile boolean sPerfModeSwitching;
    private static volatile boolean sQhenUsbDeviceMode;
    private static volatile boolean sQhenPerfMode;
    private static volatile int sCachedAdbTlsPort = -1;
    private static long sLastA11yRebindMs;
    private static Runnable sPendingRebindCheck;

    interface UsbModeCallback {
        void onComplete(boolean ok, boolean deviceMode, boolean configured, String message);
    }

    interface PerfModeCallback {
        void onComplete(boolean ok, boolean perfEnabled, String message);
    }

    interface UsbModeStateListener {
        void onUsbModeStateChanged();
    }

    static final int[] TIMEOUT_OPTIONS_MS = {
            60_000,
            300_000,
            600_000,
            1_800_000
    };

    static final class AppEntry {
        final String packageName;
        final String activityName;
        final String label;
        final Drawable icon;
        long lastTimeUsed;
        long firstInstallTime;
        long lastUpdateTime;

        AppEntry(String packageName, String activityName, String label, Drawable icon) {
            this.packageName = packageName;
            this.activityName = activityName;
            this.label = label;
            this.icon = icon;
        }
    }

    private PortalSystemHelper() {
    }

    static boolean hasWriteSecureSettings(Context context) {
        return context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
    }

    static boolean hasWriteSettings(Context context) {
        return Settings.System.canWrite(context);
    }

    static boolean hasUsageStatsPermission(Context context) {
        AppOpsManager appOps = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
        if (appOps == null) {
            return false;
        }
        int mode = appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.getPackageName());
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    static boolean isWifiConnected(Context context) {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return false;
        }
        Network active = cm.getActiveNetwork();
        if (active == null) {
            return false;
        }
        NetworkCapabilities caps = cm.getNetworkCapabilities(active);
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
    }

    static boolean isAdbEnabled(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.ADB_ENABLED, 0) == 1;
    }

    static boolean setAdbEnabled(Context context, boolean enabled) {
        if (!hasWriteSecureSettings(context)) {
            return false;
        }
        try {
            boolean ok = Settings.Global.putInt(
                    context.getContentResolver(),
                    Settings.Global.ADB_ENABLED,
                    enabled ? 1 : 0);
            Log.i(TAG, "Set adb_enabled=" + (enabled ? 1 : 0) + " ok=" + ok);
            return ok;
        } catch (SecurityException e) {
            Log.w(TAG, "Failed to update adb_enabled", e);
            return false;
        }
    }

    /**
     * Ensures `adbd` stays alive across Wi-Fi switches and disconnections (e.g. after unplugging ESP32).
     * `adb_wifi_enabled` is automatically cleared by Android whenever Wi-Fi drops, which stops `adbd`
     * unless `adb_enabled=1` is also set.
     */
    static boolean ensureLocalAdbDaemonEnabled(Context context) {
        if (!hasWriteSecureSettings(context)) {
            return false;
        }
        boolean changed = false;
        if (!isAdbEnabled(context)) {
            changed |= setAdbEnabled(context, true);
        }
        if (PortalPrefs.isAutoWifiAdbEnabled(context)
                && isWifiConnected(context)
                && !isWifiAdbEnabled(context)) {
            changed |= setWifiAdbEnabled(context, true);
        }
        return changed;
    }

    static boolean isWifiAdbEnabled(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), "adb_wifi_enabled", 0) == 1;
    }

    static boolean setWifiAdbEnabled(Context context, boolean enabled) {
        if (!hasWriteSecureSettings(context)) {
            Log.w(TAG, "Missing WRITE_SECURE_SETTINGS; cannot toggle adb_wifi_enabled");
            return false;
        }
        try {
            if (enabled) {
                Settings.Global.putInt(context.getContentResolver(), "adb_allowed_connection_time", 0);
            }
            boolean ok = Settings.Global.putInt(
                    context.getContentResolver(),
                    "adb_wifi_enabled",
                    enabled ? 1 : 0);
            Log.i(TAG, "Set adb_wifi_enabled=" + (enabled ? 1 : 0) + " ok=" + ok);
            return ok;
        } catch (SecurityException e) {
            Log.w(TAG, "Failed to update adb_wifi_enabled", e);
            return false;
        }
    }

    static final String CAPTIVE_HTTP_URL = "http://connect.rom.miui.com/generate_204";
    static final String CAPTIVE_HTTPS_URL = "https://connect.rom.miui.com/generate_204";
    static final String CAPTIVE_FALLBACK_URL = "http://connectivitycheck.platform.hicloud.com/generate_204";
    static final String CAPTIVE_OTHER_FALLBACK_URLS =
            "http://connect.rom.miui.com/generate_204,http://connectivitycheck.platform.hicloud.com/generate_204";

    static boolean ensureHotkeyAccessibilityEnabled(Context context) {
        if (!hasWriteSecureSettings(context)) {
            return false;
        }
        final Context appCtx = context.getApplicationContext();
        final String pkg = appCtx.getPackageName();
        final String selfService = pkg + "/" + PortalHotkeyService.class.getName();
        final String selfShortService = pkg + "/." + PortalHotkeyService.class.getSimpleName();
        String current = Settings.Secure.getString(
                appCtx.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);

        List<String> others = new ArrayList<>();
        boolean hasSonyKeyDispatch = false;
        boolean hasSelf = false;
        if (current != null && !current.trim().isEmpty()) {
            for (String token : current.split(":")) {
                String entry = token.trim();
                if (entry.isEmpty()) {
                    continue;
                }
                if (entry.equals(selfService) || entry.equals(selfShortService)) {
                    hasSelf = true;
                    continue;
                }
                if (entry.equals(SONY_KEY_DISPATCH_SERVICE)) {
                    hasSonyKeyDispatch = true;
                }
                if (!others.contains(entry)) {
                    others.add(entry);
                }
            }
        }
        if (!hasSonyKeyDispatch) {
            others.add(0, SONY_KEY_DISPATCH_SERVICE);
        }

        final String withoutSelf = joinColon(others);
        final String withSelf = withoutSelf.isEmpty() ? selfService : (withoutSelf + ":" + selfService);

        try {
            boolean changed = false;
            if (!hasSelf || !withSelf.equals(current)) {
                Settings.Secure.putString(
                        appCtx.getContentResolver(),
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                        withSelf);
                changed = true;
            }
            if (Settings.Secure.getInt(appCtx.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
                Settings.Secure.putInt(appCtx.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
                changed = true;
            }
            if (changed) {
                Log.i(TAG, "Restored enabled_accessibility_services -> " + withSelf);
            }
            if (!PortalHotkeyService.isServiceRunning()) {
                scheduleAccessibilityRebindIfStillUnbound(appCtx, withoutSelf, withSelf);
            }
            return true;
        } catch (SecurityException e) {
            Log.w(TAG, "Failed to restore enabled_accessibility_services", e);
            return false;
        }
    }

    /**
     * After a cold boot on PS Portal, AccessibilityManagerService tries to bind PortalHotkeyService
     * before unlock, gets rejected by Sony's signature check ("process is bad"), and stops retrying
     * even though enabled_accessibility_services still contains our component. If we are still not
     * bound shortly after the app resumes, toggle ONLY our entry off and back on (keeping Sony's
     * KeyDispatchService untouched) to force AccessibilityManagerService to re-bind.
     */
    private static void scheduleAccessibilityRebindIfStillUnbound(
            final Context appCtx,
            final String withoutSelf,
            final String withSelf) {
        long now = SystemClock.uptimeMillis();
        if (now - sLastA11yRebindMs < A11Y_REBIND_COOLDOWN_MS) {
            return;
        }
        if (sPendingRebindCheck != null) {
            MAIN_HANDLER.removeCallbacks(sPendingRebindCheck);
        }
        sPendingRebindCheck = new Runnable() {
            @Override
            public void run() {
                sPendingRebindCheck = null;
                if (PortalHotkeyService.isServiceRunning() || !hasWriteSecureSettings(appCtx)) {
                    return;
                }
                long triggerAt = SystemClock.uptimeMillis();
                if (triggerAt - sLastA11yRebindMs < A11Y_REBIND_COOLDOWN_MS) {
                    return;
                }
                sLastA11yRebindMs = triggerAt;
                try {
                    Log.i(TAG, "PortalHotkeyService listed but unbound; cycling entry to force re-bind");
                    Settings.Secure.putString(
                            appCtx.getContentResolver(),
                            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                            withoutSelf);
                    MAIN_HANDLER.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                Settings.Secure.putString(
                                        appCtx.getContentResolver(),
                                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                                        withSelf);
                                Settings.Secure.putInt(
                                        appCtx.getContentResolver(),
                                        Settings.Secure.ACCESSIBILITY_ENABLED,
                                        1);
                                Log.i(TAG, "Re-enabled PortalHotkeyService after cycle -> " + withSelf);
                            } catch (SecurityException e) {
                                Log.w(TAG, "Failed to re-enable PortalHotkeyService after cycle", e);
                            }
                        }
                    }, A11Y_REBIND_TOGGLE_GAP_MS);
                } catch (SecurityException e) {
                    Log.w(TAG, "Failed to cycle enabled_accessibility_services", e);
                }
            }
        };
        MAIN_HANDLER.postDelayed(sPendingRebindCheck, A11Y_REBIND_CHECK_DELAY_MS);
    }

    private static String joinColon(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(':');
            }
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    static void restoreBootState(Context context, String reason) {
        boolean a11yOk = ensureHotkeyAccessibilityEnabled(context);

        int preferredTimeout = PortalPrefs.getPreferredScreenTimeoutMs(context);
        int currentTimeout = getScreenOffTimeoutMs(context);
        if (preferredTimeout >= 30_000 && currentTimeout != preferredTimeout && hasWriteSettings(context)) {
            setScreenOffTimeoutMs(context, preferredTimeout);
            Log.i(TAG, "Restored screen_off_timeout=" + preferredTimeout + " (" + reason + ")");
        }

        if (PortalPrefs.isAutoWifiAdbEnabled(context) && hasWriteSecureSettings(context)) {
            if (!isAdbEnabled(context)) {
                setAdbEnabled(context, true);
                Log.i(TAG, "Restored adb_enabled=1 (" + reason + ")");
            }
            if (isWifiConnected(context) && !isWifiAdbEnabled(context)) {
                setWifiAdbEnabled(context, true);
                Log.i(TAG, "Restored adb_wifi_enabled=1 (" + reason + ")");
            }
        }
        Log.i(TAG, "restoreBootState(" + reason + ") a11yOk=" + a11yOk);
    }

    static void addUsbModeStateListener(UsbModeStateListener listener) {
        if (listener != null) {
            USB_MODE_LISTENERS.addIfAbsent(listener);
        }
    }

    static void removeUsbModeStateListener(UsbModeStateListener listener) {
        if (listener != null) {
            USB_MODE_LISTENERS.remove(listener);
        }
    }

    private static void notifyUsbModeStateListeners() {
        MAIN_HANDLER.post(new Runnable() {
            @Override
            public void run() {
                for (UsbModeStateListener listener : USB_MODE_LISTENERS) {
                    try {
                        listener.onUsbModeStateChanged();
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
    }

    static boolean isQhenAndroid15() {
        return Build.VERSION.SDK_INT >= 35
                && (new File(USB_HUB_POWER_CTRL_PATH).exists()
                || "bengal_515".equals(getSystemProperty("ro.product.vendor.device")));
    }

    static void setCachedAdbTlsPort(int port) {
        sCachedAdbTlsPort = (port > 0 && port <= 65535) ? port : -1;
    }

    static int getCachedAdbTlsPort() {
        return sCachedAdbTlsPort;
    }

    static boolean isPerfModeSupported() {
        return isQhenAndroid15();
    }

    static boolean isPerfModeEnabled() {
        return sQhenPerfMode;
    }

    static boolean isPerfModeSwitching() {
        return sPerfModeSwitching;
    }

    static boolean isUsbModeSwitchSupported() {
        return new File(USB_HUB_POWER_CTRL_PATH).exists() || isQhenAndroid15();
    }

    static boolean isUsbModeSwitching() {
        return sUsbModeSwitching;
    }

    static boolean isUsbDeviceModeEnabled() {
        if (isQhenAndroid15()) {
            return sQhenUsbDeviceMode;
        }
        return "1".equals(readSysfsTrimmed(USB_HUB_POWER_CTRL_PATH));
    }

    private static boolean isLoopbackPortOpen(int port) {
        if (port <= 0 || port > 65535) {
            return false;
        }
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 180);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    static int resolveLoopbackAdbPortBlocking(Context context, int timeoutMs) {
        int cached = sCachedAdbTlsPort;
        if (isLoopbackPortOpen(cached)) {
            return cached;
        }
        int propPort = parseSystemPortProp("service.adb.tls.port");
        if (isLoopbackPortOpen(propPort)) {
            sCachedAdbTlsPort = propPort;
            return propPort;
        }
        NsdManager nsd = (NsdManager) context.getApplicationContext().getSystemService(Context.NSD_SERVICE);
        if (nsd == null) {
            return -1;
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicInteger foundPort = new AtomicInteger(-1);
        final NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override
            public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                latch.countDown();
            }

            @Override
            public void onStopDiscoveryFailed(String serviceType, int errorCode) {
            }

            @Override
            public void onDiscoveryStarted(String serviceType) {
            }

            @Override
            public void onDiscoveryStopped(String serviceType) {
            }

            @Override
            public void onServiceFound(NsdServiceInfo serviceInfo) {
                if (foundPort.get() > 0) {
                    return;
                }
                try {
                    nsd.resolveService(serviceInfo, new NsdManager.ResolveListener() {
                        @Override
                        public void onResolveFailed(NsdServiceInfo info, int errorCode) {
                        }

                        @Override
                        public void onServiceResolved(NsdServiceInfo info) {
                            int p = info.getPort();
                            if (p > 0 && isLoopbackPortOpen(p)) {
                                if (foundPort.compareAndSet(-1, p)) {
                                    sCachedAdbTlsPort = p;
                                    latch.countDown();
                                }
                            }
                        }
                    });
                } catch (Exception ignored) {
                }
            }

            @Override
            public void onServiceLost(NsdServiceInfo serviceInfo) {
            }
        };
        try {
            nsd.discoverServices(NSD_ADB_TLS_CONNECT, NsdManager.PROTOCOL_DNS_SD, listener);
            latch.await(Math.max(400, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        } finally {
            try {
                nsd.stopServiceDiscovery(listener);
            } catch (Exception ignored) {
            }
        }
        return foundPort.get();
    }

    private static LocalAdbClient.ShellResult runRootShellViaLoopbackAdb(
            Context context, String command, int readTimeoutMs) {
        int port = resolveLoopbackAdbPortBlocking(context, 2200);
        if (port <= 0) {
            return new LocalAdbClient.ShellResult(false, "", "本机无线调试未就绪，请先在控制台顶栏完成配对");
        }
        LocalAdbClient.ShellResult idRes = LocalAdbClient.runShellBestEffort(context, port, "id -u", 3000);
        if (!idRes.ok) {
            return new LocalAdbClient.ShellResult(false, "", "本机无线调试未授权，请先在控制台顶栏完成配对");
        }
        if (!"0".equals(idRes.output != null ? idRes.output.trim() : "")) {
            LocalAdbClient.requestRoot(context, port);
            sCachedAdbTlsPort = -1;
            sleepQuietly(1200L);
            port = resolveLoopbackAdbPortBlocking(context, 3200);
            if (port <= 0) {
                return new LocalAdbClient.ShellResult(false, "", "切换 Root 后等待无线 ADB 端口超时，请重试");
            }
        }
        return LocalAdbClient.runShellBestEffort(context, port, command, readTimeoutMs);
    }

    static void refreshQhenStateAsync(final Context context, final Runnable onUpdated) {
        if (!isQhenAndroid15()) {
            return;
        }
        final Context appCtx = context.getApplicationContext();
        USB_MODE_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                int port = resolveLoopbackAdbPortBlocking(appCtx, 1500);
                if (port <= 0) {
                    return;
                }
                LocalAdbClient.ShellResult res = LocalAdbClient.runShellBestEffort(
                        appCtx,
                        port,
                        "printf '%s|%s' \"$(getprop sys.qhen.usb_device_mode)\" \"$(getprop sys.qhen.perf_mode)\"",
                        2500);
                if (!res.ok || res.output == null) {
                    return;
                }
                String[] parts = res.output.trim().split("\\|", -1);
                if (parts.length >= 2) {
                    sQhenUsbDeviceMode = "1".equals(parts[0].trim());
                    sQhenPerfMode = "1".equals(parts[1].trim());
                    notifyUsbModeStateListeners();
                    if (onUpdated != null) {
                        MAIN_HANDLER.post(onUpdated);
                    }
                }
            }
        });
    }

    static void setPerfModeAsync(
            final Context context,
            final boolean enablePerf,
            final PerfModeCallback callback) {
        if (!isQhenAndroid15()) {
            if (callback != null) {
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        callback.onComplete(false, false, "仅 Q-HEN Android 15 支持性能模式切换");
                    }
                });
            }
            return;
        }
        if (sPerfModeSwitching) {
            if (callback != null) {
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        callback.onComplete(false, sQhenPerfMode, "性能模式正在切换中，请稍候");
                    }
                });
            }
            return;
        }
        final Context appCtx = context.getApplicationContext();
        sPerfModeSwitching = true;
        USB_MODE_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                boolean actual = sQhenPerfMode;
                String msg;
                try {
                    String val = enablePerf ? "1" : "0";
                    LocalAdbClient.ShellResult res = runRootShellViaLoopbackAdb(
                            appCtx,
                            "setprop sys.qhen.perf_mode " + val + "; sleep 0.15; getprop sys.qhen.perf_mode",
                            5000);
                    if (!res.ok) {
                        msg = (res.error != null && !res.error.isEmpty()) ? res.error : "切换性能模式失败";
                    } else {
                        actual = "1".equals(res.output != null ? res.output.trim() : "");
                        sQhenPerfMode = actual;
                        ok = (actual == enablePerf);
                        msg = ok
                                ? (actual ? "已开启性能模式（CPU/GPU 最高频）" : "已切回均衡模式")
                                : "性能模式状态未生效，请重试";
                    }
                } catch (Throwable t) {
                    msg = "切换性能模式异常：" + t.getMessage();
                } finally {
                    sPerfModeSwitching = false;
                }
                final boolean fOk = ok;
                final boolean fActual = actual;
                final String fMsg = msg;
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        if (callback != null) {
                            callback.onComplete(fOk, fActual, fMsg);
                        }
                    }
                });
            }
        });
    }

    static boolean isUsbDeviceConfigured() {
        return "configured".equalsIgnoreCase(readSysfsTrimmed(USB_UDC_STATE_PATH));
    }

    private static String readSysfsTrimmed(String path) {
        File file = new File(path);
        if (!file.exists()) {
            return "";
        }
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] buf = new byte[64];
            int n = fis.read(buf);
            if (n <= 0) {
                return "";
            }
            return new String(buf, 0, n, StandardCharsets.UTF_8).trim();
        } catch (IOException | SecurityException e) {
            return "";
        }
    }

    private static boolean writeSysfsDirect(String path, String value) {
        try (FileOutputStream fos = new FileOutputStream(path)) {
            fos.write((value + "\n").getBytes(StandardCharsets.UTF_8));
            fos.flush();
            return true;
        } catch (IOException | SecurityException e) {
            Log.w(TAG, "Direct sysfs write failed for " + path + "=" + value + ": " + e.getMessage());
            return false;
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private static int parseSystemPortProp(String key) {
        String raw = getSystemProperty(key);
        if (raw.isEmpty()) {
            return -1;
        }
        try {
            int port = Integer.parseInt(raw);
            return (port > 0 && port <= 65535) ? port : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Switches PS Portal's internal USB mux between default DualSense host mode (hubPowerCtrl=0)
     * and USB-C wired ADB peripheral mode (hubPowerCtrl=1, pure ADB without stock broken MTP).
     * Volatile GPIO state only — a reboot always restores default DualSense mode.
     */
    static void setUsbDeviceModeAsync(
            final Context context,
            final boolean enableDeviceMode,
            final UsbModeCallback callback) {
        if (!isUsbModeSwitchSupported()) {
            if (callback != null) {
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        callback.onComplete(false, false, false, "当前设备不支持 USB-C 模式切换");
                    }
                });
            }
            return;
        }
        if (sUsbModeSwitching) {
            if (callback != null) {
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        callback.onComplete(false, isUsbDeviceModeEnabled(), isUsbDeviceConfigured(),
                                "USB 模式正在切换中，请稍候");
                    }
                });
            }
            return;
        }

        final Context appCtx = context.getApplicationContext();
        sUsbModeSwitching = true;
        notifyUsbModeStateListeners();

        USB_MODE_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                boolean actualMode = isUsbDeviceModeEnabled();
                boolean configured = false;
                String message;
                try {
                    if (isQhenAndroid15()) {
                        String val = enableDeviceMode ? "1" : "0";
                        LocalAdbClient.ShellResult res = runRootShellViaLoopbackAdb(
                                appCtx,
                                "setprop sys.qhen.usb_device_mode " + val
                                        + "; sleep 1.2; printf '%s|%s' \"$(getprop sys.qhen.usb_device_mode)\" \"$(cat "
                                        + USB_UDC_STATE_PATH + " 2>/dev/null)\"",
                                7000);
                        if (!res.ok) {
                            message = (res.error != null && !res.error.isEmpty())
                                    ? res.error
                                    : "切换 USB 模式失败，请先完成本机无线调试配对";
                        } else {
                            String[] parts = (res.output != null ? res.output.trim() : "").split("\\|", -1);
                            actualMode = parts.length >= 1 && "1".equals(parts[0].trim());
                            configured = parts.length >= 2 && "configured".equalsIgnoreCase(parts[1].trim());
                            sQhenUsbDeviceMode = actualMode;
                            ok = (actualMode == enableDeviceMode);
                            if (ok) {
                                message = actualMode
                                        ? (configured ? "已切至 USB-C 模式（已连接电脑）" : "已切至 USB-C 模式（可连电脑）")
                                        : "已切回 DualSense 手柄模式";
                            } else {
                                message = "切换 USB 模式未生效，请重试";
                            }
                        }
                    } else {
                    int tlsPort = parseSystemPortProp("service.adb.tls.port");
                    if (enableDeviceMode) {
                        // Ensure adbd stays up so USB FunctionFS (/dev/usb-ffs/adb) binds cleanly.
                        if (hasWriteSecureSettings(appCtx) && !isAdbEnabled(appCtx)) {
                            setAdbEnabled(appCtx, true);
                        }
                        boolean wroteAllOff = writeSysfsDirect(USB_HUB_ALL_POWER_CTRL_PATH, "0");
                        sleepQuietly(350L);
                        boolean wrotePowerOn = writeSysfsDirect(USB_HUB_POWER_CTRL_PATH, "1");
                        if (!wroteAllOff || !wrotePowerOn) {
                            String cmd = "echo 0 > " + USB_HUB_ALL_POWER_CTRL_PATH
                                    + "; sleep 0.35; echo 1 > " + USB_HUB_POWER_CTRL_PATH;
                            LocalAdbClient.runShellBestEffort(appCtx, tlsPort, cmd, 5000);
                        }
                        actualMode = isUsbDeviceModeEnabled();
                        if (!actualMode) {
                            message = "切换 USB 有线 ADB 失败（权限受限，请确认已通过引导）";
                        } else {
                            // extcon-hub-gpio waits ~2.5s before asserting EXTCON_USB=1.
                            sleepQuietly(3000L);
                            // Force pure ADB gadget (clears any stale MTP composite that breaks wired ADB).
                            LocalAdbClient.runShellBestEffort(appCtx, tlsPort, "svc usb setFunctions", 4000);
                            sleepQuietly(900L);
                            actualMode = isUsbDeviceModeEnabled();
                            configured = isUsbDeviceConfigured();
                            ok = actualMode;
                            if (configured) {
                                message = "已切至 USB 有线 ADB 模式（已连电脑，内置手柄暂断）";
                            } else {
                                message = "已切至 USB 有线 ADB 模式（用数据线连电脑，内置手柄暂断）";
                            }
                        }
                    } else {
                        boolean wrotePowerOff = writeSysfsDirect(USB_HUB_POWER_CTRL_PATH, "0");
                        sleepQuietly(600L);
                        boolean wroteAllOn = writeSysfsDirect(USB_HUB_ALL_POWER_CTRL_PATH, "1");
                        if (!wrotePowerOff || !wroteAllOn) {
                            String cmd = "echo 0 > " + USB_HUB_POWER_CTRL_PATH
                                    + "; sleep 0.6; echo 1 > " + USB_HUB_ALL_POWER_CTRL_PATH;
                            LocalAdbClient.runShellBestEffort(appCtx, tlsPort, cmd, 5000);
                        }
                        sleepQuietly(1500L);
                        actualMode = isUsbDeviceModeEnabled();
                        configured = isUsbDeviceConfigured();
                        ok = !actualMode;
                        message = ok
                                ? "已切回手柄模式，内置 DualSense 正在恢复"
                                : "切回手柄模式失败，请重试或重启设备";
                    }
                    }
                    Log.i(TAG, "setUsbDeviceMode(" + enableDeviceMode + ") ok=" + ok
                            + " actualMode=" + actualMode + " configured=" + configured);
                } catch (Throwable t) {
                    Log.w(TAG, "setUsbDeviceMode failed", t);
                    actualMode = isUsbDeviceModeEnabled();
                    configured = isUsbDeviceConfigured();
                    message = "切换 USB 模式异常：" + t.getMessage();
                } finally {
                    sUsbModeSwitching = false;
                    notifyUsbModeStateListeners();
                }

                final boolean finalOk = ok;
                final boolean finalMode = actualMode;
                final boolean finalConfigured = configured;
                final String finalMsg = message;
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        if (callback != null) {
                            callback.onComplete(finalOk, finalMode, finalConfigured, finalMsg);
                        }
                    }
                });
                // Follow-up refresh once PC USB enumeration or DualSense re-enumeration finishes.
                MAIN_HANDLER.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        notifyUsbModeStateListeners();
                    }
                }, 2600L);
            }
        });
    }

    static boolean isDomesticCaptivePortal(Context context) {
        String httpUrl = Settings.Global.getString(context.getContentResolver(), "captive_portal_http_url");
        return httpUrl != null && httpUrl.contains("connect.rom.miui.com");
    }

    static boolean setDomesticCaptivePortal(Context context, boolean enableDomestic) {
        if (!hasWriteSecureSettings(context)) {
            Log.w(TAG, "Missing WRITE_SECURE_SETTINGS; cannot update captive portal URLs");
            return false;
        }
        try {
            if (enableDomestic) {
                // Use HTTP-only probe so domestic Wi-Fi passes AND unmodified ESP32 APs
                // (whose TLS cert only covers Google SANs) also validate via /generate_204.
                Settings.Global.putInt(context.getContentResolver(), "captive_portal_use_https", 0);
                Settings.Global.putString(context.getContentResolver(), "captive_portal_http_url", CAPTIVE_HTTP_URL);
                Settings.Global.putString(context.getContentResolver(), "captive_portal_https_url", CAPTIVE_HTTPS_URL);
                Settings.Global.putString(context.getContentResolver(), "captive_portal_fallback_url", CAPTIVE_FALLBACK_URL);
                Settings.Global.putString(context.getContentResolver(), "captive_portal_other_fallback_urls", CAPTIVE_OTHER_FALLBACK_URLS);
            } else {
                Settings.Global.putString(context.getContentResolver(), "captive_portal_use_https", null);
                Settings.Global.putString(context.getContentResolver(), "captive_portal_http_url", null);
                Settings.Global.putString(context.getContentResolver(), "captive_portal_https_url", null);
                Settings.Global.putString(context.getContentResolver(), "captive_portal_fallback_url", null);
                Settings.Global.putString(context.getContentResolver(), "captive_portal_other_fallback_urls", null);
            }
            Log.i(TAG, "Updated captive portal domestic=" + enableDomestic);
            return true;
        } catch (SecurityException e) {
            Log.w(TAG, "Failed to update captive portal settings", e);
            return false;
        }
    }

    static final int MIN_BRIGHTNESS = 10;

    static int getScreenBrightness(Context context) {
        int val = Settings.System.getInt(
                context.getContentResolver(),
                Settings.System.SCREEN_BRIGHTNESS,
                200);
        return Math.max(MIN_BRIGHTNESS, Math.min(255, val));
    }

    static int setScreenBrightness(Context context, int brightness) {
        int clamped = Math.max(MIN_BRIGHTNESS, Math.min(255, brightness));
        if (!hasWriteSettings(context)) {
            Log.w(TAG, "Missing WRITE_SETTINGS; cannot change screen_brightness");
            return getScreenBrightness(context);
        }
        try {
            Settings.System.putInt(
                    context.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            Settings.System.putInt(
                    context.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS,
                    clamped);
            return clamped;
        } catch (SecurityException e) {
            Log.w(TAG, "Failed to update screen_brightness", e);
            return getScreenBrightness(context);
        }
    }

    static int getScreenOffTimeoutMs(Context context) {
        return Settings.System.getInt(
                context.getContentResolver(),
                Settings.System.SCREEN_OFF_TIMEOUT,
                300_000);
    }

    static boolean setScreenOffTimeoutMs(Context context, int timeoutMs) {
        if (!hasWriteSettings(context)) {
            Log.w(TAG, "Missing WRITE_SETTINGS; cannot change screen_off_timeout");
            return false;
        }
        try {
            return Settings.System.putInt(
                    context.getContentResolver(),
                    Settings.System.SCREEN_OFF_TIMEOUT,
                    timeoutMs);
        } catch (SecurityException e) {
            Log.w(TAG, "Failed to change screen_off_timeout", e);
            return false;
        }
    }

    static int nextTimeoutMs(int currentMs) {
        for (int i = 0; i < TIMEOUT_OPTIONS_MS.length; i++) {
            if (currentMs < TIMEOUT_OPTIONS_MS[i]) {
                return TIMEOUT_OPTIONS_MS[i];
            }
            if (currentMs == TIMEOUT_OPTIONS_MS[i]) {
                return TIMEOUT_OPTIONS_MS[(i + 1) % TIMEOUT_OPTIONS_MS.length];
            }
        }
        return TIMEOUT_OPTIONS_MS[0];
    }

    static String formatTimeout(int timeoutMs) {
        if (timeoutMs < 60_000) {
            return (timeoutMs / 1000) + "秒";
        }
        return (timeoutMs / 60_000) + "分钟";
    }

    static String getWifiIpAddress(Context context) {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm != null) {
            Network active = cm.getActiveNetwork();
            if (active != null) {
                LinkProperties lp = cm.getLinkProperties(active);
                if (lp != null) {
                    for (LinkAddress la : lp.getLinkAddresses()) {
                        InetAddress addr = la.getAddress();
                        if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                            return addr.getHostAddress();
                        }
                    }
                }
            }
        }
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = iface.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    static String getSystemProperty(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            Object val = get.invoke(null, key, "");
            return val instanceof String ? ((String) val).trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    static int getBatteryPercent(Context context) {
        int level = -1;
        Intent status = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (status != null) {
            int rawLevel = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            if (rawLevel >= 0 && scale > 0) {
                level = (rawLevel * 100) / scale;
            }
        }
        if (level < 0) {
            BatteryManager bm = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            }
        }
        return level;
    }

    static boolean isBatteryCharging(Context context) {
        Intent status = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (status == null) {
            return false;
        }
        int state = status.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        return state == BatteryManager.BATTERY_STATUS_CHARGING
                || state == BatteryManager.BATTERY_STATUS_FULL;
    }

    static String getBatteryText(Context context) {
        int level = getBatteryPercent(context);
        if (level < 0) {
            return "--%";
        }
        return (isBatteryCharging(context) ? "⚡ " : "") + level + "%";
    }

    static String getStorageText() {
        try {
            File dataDir = Environment.getDataDirectory();
            StatFs stat = new StatFs(dataDir.getPath());
            long availBytes = stat.getAvailableBytes();
            long totalBytes = stat.getTotalBytes();
            return "存储 " + formatGigabytes(availBytes) + "/" + formatGigabytes(totalBytes) + " GB可用";
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String formatGigabytes(long bytes) {
        double gb = bytes / (1024.0 * 1024.0 * 1024.0);
        return String.format(Locale.US, "%.1f", gb);
    }

    static List<AppEntry> loadUserApps(Context context) {
        PackageManager pm = context.getPackageManager();
        Intent query = new Intent(Intent.ACTION_MAIN);
        query.addCategory(Intent.CATEGORY_LAUNCHER);

        List<ResolveInfo> resolved = pm.queryIntentActivities(query, 0);
        String selfPkg = context.getPackageName();
        Set<String> seenPackages = new HashSet<>();
        List<AppEntry> result = new ArrayList<>();

        for (ResolveInfo ri : resolved) {
            if (ri.activityInfo == null || ri.activityInfo.applicationInfo == null) {
                continue;
            }
            ApplicationInfo ai = ri.activityInfo.applicationInfo;
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(selfPkg) || seenPackages.contains(pkg)) {
                continue;
            }
            boolean isSystem = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            boolean allowOnAndroid15 = Build.VERSION.SDK_INT >= 35 && STOCK_HOME_PACKAGE.equals(pkg);
            if (isSystem && !allowOnAndroid15) {
                continue;
            }
            seenPackages.add(pkg);
            CharSequence rawLabel = ri.loadLabel(pm);
            String label = rawLabel != null ? rawLabel.toString().trim() : pkg;
            Drawable icon = ri.loadIcon(pm);
            AppEntry entry = new AppEntry(pkg, ri.activityInfo.name, label, icon);
            try {
                PackageInfo pi = pm.getPackageInfo(pkg, 0);
                if (pi != null) {
                    entry.firstInstallTime = pi.firstInstallTime;
                    entry.lastUpdateTime = pi.lastUpdateTime;
                }
            } catch (Exception ignored) {
            }
            result.add(entry);
        }

        Map<String, Long> usageMap = queryRecentUsageMap(context);
        for (AppEntry entry : result) {
            Long ts = usageMap.get(entry.packageName);
            if (ts != null) {
                entry.lastTimeUsed = ts;
            }
        }

        sortUserApps(result, PortalPrefs.getAppSortMode(context));
        return result;
    }

    static void sortUserApps(List<AppEntry> apps, final int sortMode) {
        if (apps == null || apps.size() <= 1) {
            return;
        }
        final Collator collator = Collator.getInstance(Locale.CHINA);
        collator.setStrength(Collator.PRIMARY);
        Collections.sort(apps, new Comparator<AppEntry>() {
            @Override
            public int compare(AppEntry a, AppEntry b) {
                if (sortMode == PortalPrefs.APP_SORT_INSTALL_TIME) {
                    long ta = a.lastUpdateTime > 0L ? a.lastUpdateTime : a.firstInstallTime;
                    long tb = b.lastUpdateTime > 0L ? b.lastUpdateTime : b.firstInstallTime;
                    if (ta != tb) {
                        return Long.compare(tb, ta);
                    }
                    if (a.firstInstallTime != b.firstInstallTime) {
                        return Long.compare(b.firstInstallTime, a.firstInstallTime);
                    }
                } else if (sortMode == PortalPrefs.APP_SORT_RECENT) {
                    if (a.lastTimeUsed != b.lastTimeUsed) {
                        return Long.compare(b.lastTimeUsed, a.lastTimeUsed);
                    }
                    long ta = a.lastUpdateTime > 0L ? a.lastUpdateTime : a.firstInstallTime;
                    long tb = b.lastUpdateTime > 0L ? b.lastUpdateTime : b.firstInstallTime;
                    if (ta != tb) {
                        return Long.compare(tb, ta);
                    }
                }
                int cmp = collator.compare(a.label, b.label);
                if (cmp != 0) {
                    return cmp;
                }
                return a.label.compareToIgnoreCase(b.label);
            }
        });
    }

    static List<AppEntry> extractRecentApps(List<AppEntry> allUserApps, int limit) {
        List<AppEntry> recent = new ArrayList<>();
        for (AppEntry entry : allUserApps) {
            if (entry.lastTimeUsed > 0L) {
                recent.add(entry);
                if (recent.size() >= limit) {
                    break;
                }
            }
        }
        return recent;
    }

    private static Map<String, Long> queryRecentUsageMap(Context context) {
        Map<String, Long> map = new HashMap<>();
        if (!hasUsageStatsPermission(context)) {
            return map;
        }
        UsageStatsManager usm = (UsageStatsManager) context.getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null) {
            return map;
        }
        long now = System.currentTimeMillis();
        List<UsageStats> stats = usm.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                now - 24L * 60L * 60L * 1000L,
                now);
        if (stats == null || stats.isEmpty()) {
            stats = usm.queryUsageStats(
                    UsageStatsManager.INTERVAL_WEEKLY,
                    now - 7L * 24L * 60L * 60L * 1000L,
                    now);
        }
        if (stats == null) {
            return map;
        }
        for (UsageStats s : stats) {
            if (s == null || s.getLastTimeUsed() <= 0L) {
                continue;
            }
            Long existing = map.get(s.getPackageName());
            if (existing == null || s.getLastTimeUsed() > existing) {
                map.put(s.getPackageName(), s.getLastTimeUsed());
            }
        }
        return map;
    }

    static String formatRelativeTime(long timestampMs) {
        if (timestampMs <= 0L) {
            return "";
        }
        long diffSec = Math.max(0L, (System.currentTimeMillis() - timestampMs) / 1000L);
        if (diffSec < 60L) {
            return "刚刚";
        }
        long diffMin = diffSec / 60L;
        if (diffMin < 60L) {
            return diffMin + "分钟前";
        }
        long diffHour = diffMin / 60L;
        if (diffHour < 24L) {
            return diffHour + "小时前";
        }
        return (diffHour / 24L) + "天前";
    }

    static boolean launchApp(Context context, AppEntry entry) {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_LAUNCHER);
        intent.setComponent(new ComponentName(entry.packageName, entry.activityName));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            context.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "Failed to launch " + entry.packageName, e);
            return false;
        }
    }

    static boolean launchStockHome(Context context) {
        PortalHotkeyService.notifyForegroundPackage(STOCK_HOME_PACKAGE);
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_LAUNCHER);
        intent.setComponent(new ComponentName(STOCK_HOME_PACKAGE, STOCK_HOME_ACTIVITY));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        try {
            context.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                context.startActivity(home);
                return true;
            } catch (Exception ex) {
                Log.w(TAG, "Failed to launch stock PS Portal home", ex);
                return false;
            }
        }
    }

    static boolean stopAppBackground(Context context, String packageName) {
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) {
            return false;
        }
        try {
            am.killBackgroundProcesses(packageName);
            Log.i(TAG, "killBackgroundProcesses: " + packageName);
            return true;
        } catch (SecurityException e) {
            Log.w(TAG, "killBackgroundProcesses failed for " + packageName, e);
            return false;
        }
    }

    static int stopAllUserApps(Context context, List<AppEntry> userApps) {
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null || userApps == null) {
            return 0;
        }
        int count = 0;
        for (AppEntry entry : userApps) {
            try {
                am.killBackgroundProcesses(entry.packageName);
                count++;
            } catch (SecurityException ignored) {
            }
        }
        Log.i(TAG, "killBackgroundProcesses all user apps count=" + count);
        return count;
    }
}
