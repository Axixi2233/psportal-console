package cn.axi.psportal;

import android.content.Context;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.os.IBinder;
import android.os.Looper;
import android.util.Base64;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java Wi-Fi management bridge for PS Portal (where Sony stripped com.android.settings).
 *
 * - Runs as an `app_process` CLI under `uid=2000 (com.android.shell)` via loopback ADB,
 *   leveraging shell's `NETWORK_SETTINGS` permission to call `IWifiManager` directly.
 * - Also hosts the typed client helpers and TSV parser used by `PortalLauncherActivity`.
 */
public final class PortalWifiCli {
    private static final String SHELL_PKG = "com.android.shell";

    static final int SEC_OPEN = 0;
    static final int SEC_WEP = 1;
    static final int SEC_WPA2 = 2;
    static final int SEC_EAP = 3;
    static final int SEC_WPA3 = 4;
    static final int SEC_WPA2_WPA3 = 5;

    static final class WifiEntry {
        final String ssid;
        int networkId = -1;
        boolean connected;
        boolean saved;
        boolean inRange;
        int rssi = -100;
        int frequency;
        int security = SEC_OPEN;

        WifiEntry(String ssid) {
            this.ssid = ssid;
        }

        boolean needsPassword() {
            return security == SEC_WPA2 || security == SEC_WPA3 || security == SEC_WPA2_WPA3 || security == SEC_WEP;
        }

        boolean isEnterprise() {
            return security == SEC_EAP;
        }

        String bandLabel() {
            if (frequency >= 5925) {
                return "6G";
            }
            if (frequency >= 4900) {
                return "5G";
            }
            if (frequency >= 2400) {
                return "2.4G";
            }
            return "";
        }

        String securityLabel() {
            switch (security) {
                case SEC_WPA3:
                    return "WPA3";
                case SEC_WPA2_WPA3:
                    return "WPA2/3";
                case SEC_WPA2:
                    return "WPA2";
                case SEC_WEP:
                    return "WEP";
                case SEC_EAP:
                    return "企业认证";
                default:
                    return "开放";
            }
        }
    }

    static final class WifiSnapshot {
        final boolean ok;
        final String error;
        final boolean wifiEnabled;
        final String connectedSsid;
        final int connectedNetId;
        final int connectedFreq;
        final int connectedRssi;
        final String connectedIp;
        final List<WifiEntry> entries;

        WifiSnapshot(
                boolean ok,
                String error,
                boolean wifiEnabled,
                String connectedSsid,
                int connectedNetId,
                int connectedFreq,
                int connectedRssi,
                String connectedIp,
                List<WifiEntry> entries) {
            this.ok = ok;
            this.error = error;
            this.wifiEnabled = wifiEnabled;
            this.connectedSsid = connectedSsid;
            this.connectedNetId = connectedNetId;
            this.connectedFreq = connectedFreq;
            this.connectedRssi = connectedRssi;
            this.connectedIp = connectedIp;
            this.entries = entries;
        }
    }

    static final class ActionResult {
        final boolean ok;
        final String message;

        ActionResult(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }
    }

    private PortalWifiCli() {
    }

    // -------------------------------------------------------------------------
    // Client-side invocation helpers (called from PortalLauncherActivity worker)
    // -------------------------------------------------------------------------

    static WifiSnapshot queryWifi(Context context, int tlsPort, boolean triggerScan) {
        String cmd = buildCliCommand(context, triggerScan ? "scan" : "list");
        LocalAdbClient.ShellResult res = LocalAdbClient.runShellBestEffort(
                context, tlsPort, cmd, triggerScan ? 13000 : 6000);
        if (!res.ok) {
            return new WifiSnapshot(false, res.error != null ? res.error : "无法连接本机无线 ADB",
                    false, "", -1, 0, -100, "", Collections.<WifiEntry>emptyList());
        }
        return parseSnapshot(res.output);
    }

    static ActionResult connectSaved(Context context, int tlsPort, int networkId) {
        if (networkId < 0) {
            return new ActionResult(false, "无效的网络 ID");
        }
        String cmd = buildCliCommand(context, "connect-id " + networkId);
        return runAction(context, tlsPort, cmd);
    }

    static ActionResult connectNew(Context context, int tlsPort, String ssid, int security, String password) {
        if (ssid == null || ssid.isEmpty()) {
            return new ActionResult(false, "网络名称不能为空");
        }
        String secArg = securityArg(security);
        String b64Ssid = b64Encode(ssid);
        StringBuilder args = new StringBuilder();
        args.append("connect-new ").append(secArg).append(' ').append(b64Ssid);
        if (password != null && !password.isEmpty()) {
            args.append(' ').append(b64Encode(password));
        }
        return runAction(context, tlsPort, buildCliCommand(context, args.toString()));
    }

    static ActionResult forgetNetwork(Context context, int tlsPort, int networkId) {
        if (networkId < 0) {
            return new ActionResult(false, "无效的网络 ID");
        }
        return runAction(context, tlsPort, buildCliCommand(context, "forget " + networkId));
    }

    static ActionResult setWifiEnabled(Context context, int tlsPort, boolean enabled) {
        return runAction(context, tlsPort, buildCliCommand(context, "toggle " + (enabled ? "1" : "0")));
    }

    private static ActionResult runAction(Context context, int tlsPort, String cmd) {
        LocalAdbClient.ShellResult res = LocalAdbClient.runShellBestEffort(context, tlsPort, cmd, 8000);
        if (!res.ok) {
            return new ActionResult(false, res.error != null ? res.error : "本机 ADB 执行失败");
        }
        String[] lines = res.output.split("\\r?\\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.startsWith("OK")) {
                return new ActionResult(true, line);
            }
            if (line.startsWith("ERR\t")) {
                return new ActionResult(false, line.substring(4));
            }
        }
        String trimmed = res.output.trim();
        return new ActionResult(false, trimmed.isEmpty() ? "操作未返回结果" : trimmed);
    }

    private static String buildCliCommand(Context context, String subArgs) {
        String apkPath = context.getApplicationInfo().sourceDir;
        String safePath = apkPath.replace("'", "'\\''");
        return "CLASSPATH='" + safePath + "' app_process / cn.axi.psportal.PortalWifiCli " + subArgs + " 2>&1";
    }

    private static WifiSnapshot parseSnapshot(String rawOutput) {
        boolean sawHeader = false;
        boolean enabled = true;
        String connSsid = "";
        int connNetId = -1;
        int connFreq = 0;
        int connRssi = -100;
        String connIp = "";
        String errMsg = null;

        Map<String, WifiEntry> bySsid = new LinkedHashMap<>();

        String[] lines = rawOutput.split("\\r?\\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] p = line.split("\t", -1);
            if ("ERR".equals(p[0]) && p.length >= 2) {
                errMsg = p[1];
                continue;
            }
            if ("STATE".equals(p[0]) && p.length >= 2) {
                sawHeader = true;
                enabled = "1".equals(p[1]);
            } else if ("CONN".equals(p[0]) && p.length >= 6) {
                sawHeader = true;
                connNetId = parseInt(p[1], -1);
                connFreq = parseInt(p[2], 0);
                connRssi = parseInt(p[3], -100);
                connIp = formatIpInt(parseInt(p[4], 0));
                connSsid = b64Decode(p[5]);
                if (!connSsid.isEmpty()) {
                    WifiEntry e = getOrCreate(bySsid, connSsid);
                    e.connected = true;
                    e.inRange = true;
                    if (connNetId >= 0) {
                        e.networkId = connNetId;
                        e.saved = true;
                    }
                    if (connFreq > 0) {
                        e.frequency = connFreq;
                    }
                    if (connRssi > -100) {
                        e.rssi = connRssi;
                    }
                }
            } else if ("SAVED".equals(p[0]) && p.length >= 5) {
                int netId = parseInt(p[1], -1);
                int sec = parseSecurityArg(p[3]);
                String ssid = b64Decode(p[4]);
                if (!ssid.isEmpty()) {
                    WifiEntry e = getOrCreate(bySsid, ssid);
                    e.saved = true;
                    if (e.networkId < 0 && netId >= 0) {
                        e.networkId = netId;
                    }
                    if (sec > e.security) {
                        e.security = sec;
                    }
                    if (connNetId >= 0 && netId == connNetId) {
                        e.connected = true;
                    }
                }
            } else if ("SCAN".equals(p[0]) && p.length >= 5) {
                int freq = parseInt(p[1], 0);
                int rssi = parseInt(p[2], -100);
                int sec = parseSecurityArg(p[3]);
                String ssid = b64Decode(p[4]);
                if (!ssid.isEmpty()) {
                    WifiEntry e = getOrCreate(bySsid, ssid);
                    boolean firstScan = !e.inRange;
                    e.inRange = true;
                    if (firstScan || rssi > e.rssi) {
                        e.rssi = rssi;
                        e.frequency = freq;
                    }
                    // Prefer scan capabilities over legacy saved security guess
                    if (firstScan || sec != SEC_OPEN) {
                        e.security = mergeSecurity(e.security, sec);
                    }
                }
            }
        }

        if (errMsg != null) {
            return new WifiSnapshot(false, errMsg, enabled, connSsid, connNetId, connFreq, connRssi, connIp,
                    Collections.<WifiEntry>emptyList());
        }
        if (!sawHeader) {
            String trimmed = rawOutput.trim();
            return new WifiSnapshot(false, trimmed.isEmpty() ? "Wi-Fi 服务未响应" : trimmed,
                    false, "", -1, 0, -100, "", Collections.<WifiEntry>emptyList());
        }

        List<WifiEntry> list = new ArrayList<>(bySsid.values());
        Collections.sort(list, new Comparator<WifiEntry>() {
            @Override
            public int compare(WifiEntry a, WifiEntry b) {
                int ra = rank(a);
                int rb = rank(b);
                if (ra != rb) {
                    return Integer.compare(ra, rb);
                }
                if (a.inRange && b.inRange && a.rssi != b.rssi) {
                    return Integer.compare(b.rssi, a.rssi);
                }
                return a.ssid.compareToIgnoreCase(b.ssid);
            }

            private int rank(WifiEntry e) {
                if (e.connected) {
                    return 0;
                }
                if (e.saved && e.inRange) {
                    return 1;
                }
                if (e.inRange) {
                    return 2;
                }
                return 3;
            }
        });

        return new WifiSnapshot(true, null, enabled, connSsid, connNetId, connFreq, connRssi, connIp, list);
    }

    private static WifiEntry getOrCreate(Map<String, WifiEntry> map, String ssid) {
        WifiEntry existing = map.get(ssid);
        if (existing == null) {
            existing = new WifiEntry(ssid);
            map.put(ssid, existing);
        }
        return existing;
    }

    private static int mergeSecurity(int current, int incoming) {
        if ((current == SEC_WPA2 && incoming == SEC_WPA3) || (current == SEC_WPA3 && incoming == SEC_WPA2)) {
            return SEC_WPA2_WPA3;
        }
        return Math.max(current, incoming);
    }

    private static String securityArg(int sec) {
        switch (sec) {
            case SEC_WEP:
                return "WEP";
            case SEC_WPA2:
                return "WPA2";
            case SEC_EAP:
                return "EAP";
            case SEC_WPA3:
                return "WPA3";
            case SEC_WPA2_WPA3:
                return "WPA2_WPA3";
            default:
                return "OPEN";
        }
    }

    private static int parseSecurityArg(String s) {
        if ("WPA3".equals(s)) {
            return SEC_WPA3;
        }
        if ("WPA2_WPA3".equals(s)) {
            return SEC_WPA2_WPA3;
        }
        if ("WPA2".equals(s)) {
            return SEC_WPA2;
        }
        if ("WEP".equals(s)) {
            return SEC_WEP;
        }
        if ("EAP".equals(s)) {
            return SEC_EAP;
        }
        return SEC_OPEN;
    }

    private static String b64Encode(String text) {
        return Base64.encodeToString(text.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private static String b64Decode(String b64) {
        if (b64 == null || b64.isEmpty()) {
            return "";
        }
        try {
            return new String(Base64.decode(b64, Base64.DEFAULT), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static int parseInt(String s, int fallback) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String formatIpInt(int ip) {
        if (ip == 0) {
            return "";
        }
        return String.format(Locale.US, "%d.%d.%d.%d",
                ip & 0xFF, (ip >> 8) & 0xFF, (ip >> 16) & 0xFF, (ip >> 24) & 0xFF);
    }

    // -------------------------------------------------------------------------
    // Shell-side app_process entry point (runs under uid=2000 com.android.shell)
    // -------------------------------------------------------------------------

    @SuppressWarnings("deprecation")
    public static void main(String[] args) {
        try {
            Looper.prepareMainLooper();
            if (args == null || args.length == 0) {
                System.out.println("ERR\t缺少子命令");
                return;
            }
            Class<?> sm = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) sm.getMethod("getService", String.class).invoke(null, "wifi");
            if (binder == null) {
                System.out.println("ERR\t无法获取系统 wifi 服务");
                return;
            }
            Class<?> stub = Class.forName("android.net.wifi.IWifiManager$Stub");
            Object mgr = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
            Class<?> iface = Class.forName("android.net.wifi.IWifiManager");
            Class<?> listenerCls = Class.forName("android.net.wifi.IActionListener");

            String cmd = args[0];
            if ("list".equals(cmd) || "scan".equals(cmd)) {
                if ("scan".equals(cmd)) {
                    try {
                        long maxBefore = maxScanTimestampUs(mgr, iface);
                        Method startScan = iface.getMethod("startScan", String.class, String.class);
                        Object started = startScan.invoke(mgr, SHELL_PKG, null);
                        if (Boolean.TRUE.equals(started)) {
                            long deadline = System.currentTimeMillis() + 7000L;
                            while (System.currentTimeMillis() < deadline) {
                                Thread.sleep(450L);
                                if (maxScanTimestampUs(mgr, iface) > maxBefore) {
                                    // Brief settle so trailing 5GHz/2.4GHz beacon results flush together.
                                    Thread.sleep(300L);
                                    break;
                                }
                            }
                        } else {
                            Thread.sleep(1500L);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                dumpState(mgr, iface);
            } else if ("connect-id".equals(cmd) && args.length >= 2) {
                int netId = Integer.parseInt(args[1]);
                Method connect = iface.getMethod("connect", WifiConfiguration.class, int.class, listenerCls, String.class);
                connect.invoke(mgr, null, netId, null, SHELL_PKG);
                System.out.println("OK\t" + netId);
            } else if ("connect-new".equals(cmd) && args.length >= 3) {
                int sec = parseSecurityArg(args[1]);
                String ssid = b64Decode(args[2]);
                String pass = args.length >= 4 ? b64Decode(args[3]) : "";
                if (ssid.isEmpty()) {
                    System.out.println("ERR\t无效的 Wi-Fi 名称");
                    return;
                }
                if ((sec == SEC_WPA2 || sec == SEC_WPA3 || sec == SEC_WPA2_WPA3)
                        && (pass.length() < 8 || pass.length() > 63)) {
                    System.out.println("ERR\tWi-Fi 密码长度需为 8–63 位");
                    return;
                }
                WifiConfiguration cfg = buildWifiConfig(ssid, sec, pass);
                int addedId = -1;
                try {
                    Method addPriv = iface.getMethod("addOrUpdateNetworkPrivileged", WifiConfiguration.class, String.class);
                    Object addRes = addPriv.invoke(mgr, cfg, SHELL_PKG);
                    if (addRes != null) {
                        Field statusField = addRes.getClass().getField("statusCode");
                        Field netIdField = addRes.getClass().getField("networkId");
                        int statusCode = statusField.getInt(addRes);
                        int netId = netIdField.getInt(addRes);
                        if (statusCode == 0 && netId >= 0) {
                            addedId = netId;
                        } else {
                            System.out.println("ERR\t保存网络失败 (code=" + statusCode + ")");
                            return;
                        }
                    }
                } catch (NoSuchMethodException ignored) {
                    // Fallback to direct connect(cfg, -1, ...)
                }
                Method connect = iface.getMethod("connect", WifiConfiguration.class, int.class, listenerCls, String.class);
                if (addedId >= 0) {
                    connect.invoke(mgr, null, addedId, null, SHELL_PKG);
                } else {
                    connect.invoke(mgr, cfg, -1, null, SHELL_PKG);
                }
                System.out.println("OK\t" + addedId);
            } else if ("forget".equals(cmd) && args.length >= 2) {
                int netId = Integer.parseInt(args[1]);
                Method forget = iface.getMethod("forget", int.class, listenerCls);
                forget.invoke(mgr, netId, null);
                System.out.println("OK\t" + netId);
            } else if ("toggle".equals(cmd) && args.length >= 2) {
                boolean enable = "1".equals(args[1]);
                Method setEnabled = iface.getMethod("setWifiEnabled", String.class, boolean.class);
                Object ok = setEnabled.invoke(mgr, SHELL_PKG, enable);
                System.out.println(Boolean.TRUE.equals(ok) ? "OK\t" + (enable ? 1 : 0) : "ERR\t切换 Wi-Fi 开关失败");
            } else {
                System.out.println("ERR\t未知命令: " + cmd);
            }
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            String msg = cause.getMessage();
            System.out.println("ERR\t" + cause.getClass().getSimpleName() + (msg != null ? (": " + msg) : ""));
        }
    }

    private static long maxScanTimestampUs(Object mgr, Class<?> iface) {
        long maxTs = 0L;
        try {
            List<?> scans = (List<?>) iface.getMethod("getScanResults", String.class, String.class)
                    .invoke(mgr, SHELL_PKG, null);
            if (scans != null) {
                for (Object o : scans) {
                    ScanResult sr = (ScanResult) o;
                    if (sr.timestamp > maxTs) {
                        maxTs = sr.timestamp;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return maxTs;
    }

    @SuppressWarnings("deprecation")
    private static void dumpState(Object mgr, Class<?> iface) throws Exception {
        int enabledState = (Integer) iface.getMethod("getWifiEnabledState").invoke(mgr);
        boolean enabled = (enabledState == 3 /* WIFI_STATE_ENABLED */ || enabledState == 2 /* ENABLING */);
        System.out.println("STATE\t" + (enabled ? "1" : "0"));

        try {
            WifiInfo info = (WifiInfo) iface.getMethod("getConnectionInfo", String.class, String.class)
                    .invoke(mgr, SHELL_PKG, null);
            if (info != null && info.getNetworkId() >= 0) {
                String ssid = stripQuotes(info.getSSID());
                if (!ssid.isEmpty() && !"<unknown ssid>".equals(ssid)) {
                    System.out.println("CONN\t" + info.getNetworkId() + "\t" + info.getFrequency()
                            + "\t" + info.getRssi() + "\t" + info.getIpAddress() + "\t" + b64Encode(ssid));
                }
            }
        } catch (Throwable ignored) {
        }

        try {
            Object parceled = iface.getMethod("getConfiguredNetworks", String.class, String.class, boolean.class)
                    .invoke(mgr, SHELL_PKG, null, false);
            if (parceled != null) {
                List<?> configs = (List<?>) parceled.getClass().getMethod("getList").invoke(parceled);
                if (configs != null) {
                    for (Object o : configs) {
                        WifiConfiguration cfg = (WifiConfiguration) o;
                        String ssid = stripQuotes(cfg.SSID);
                        if (ssid.isEmpty()) {
                            continue;
                        }
                        int sec = detectConfigSecurity(cfg);
                        System.out.println("SAVED\t" + cfg.networkId + "\t" + cfg.status + "\t"
                                + securityArg(sec) + "\t" + b64Encode(ssid));
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        try {
            List<?> scans = (List<?>) iface.getMethod("getScanResults", String.class, String.class)
                    .invoke(mgr, SHELL_PKG, null);
            if (scans != null) {
                for (Object o : scans) {
                    ScanResult sr = (ScanResult) o;
                    String ssid = sr.SSID != null ? sr.SSID.trim() : "";
                    if (ssid.isEmpty()) {
                        continue;
                    }
                    int sec = detectCapabilitiesSecurity(sr.capabilities);
                    System.out.println("SCAN\t" + sr.frequency + "\t" + sr.level + "\t"
                            + securityArg(sec) + "\t" + b64Encode(ssid));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private static WifiConfiguration buildWifiConfig(String ssid, int security, String password) throws Exception {
        WifiConfiguration cfg = new WifiConfiguration();
        cfg.SSID = "\"" + ssid + "\"";
        Method setSec = WifiConfiguration.class.getMethod("setSecurityParams", int.class);
        if (security == SEC_OPEN) {
            setSec.invoke(cfg, 0 /* SECURITY_TYPE_OPEN */);
        } else if (security == SEC_WPA3) {
            setSec.invoke(cfg, 4 /* SECURITY_TYPE_SAE */);
            cfg.preSharedKey = "\"" + password + "\"";
        } else if (security == SEC_WPA2_WPA3) {
            setSec.invoke(cfg, 2 /* SECURITY_TYPE_PSK */);
            try {
                Method addSec = WifiConfiguration.class.getMethod("addSecurityParams", int.class);
                addSec.invoke(cfg, 4 /* SECURITY_TYPE_SAE */);
            } catch (Throwable ignored) {
            }
            cfg.preSharedKey = "\"" + password + "\"";
        } else if (security == SEC_WEP) {
            setSec.invoke(cfg, 1 /* SECURITY_TYPE_WEP */);
            cfg.wepKeys[0] = isHexKey(password) ? password : ("\"" + password + "\"");
            cfg.wepTxKeyIndex = 0;
        } else {
            setSec.invoke(cfg, 2 /* SECURITY_TYPE_PSK */);
            cfg.preSharedKey = "\"" + password + "\"";
        }
        return cfg;
    }

    private static boolean isHexKey(String key) {
        int len = key.length();
        if (len != 10 && len != 26 && len != 58) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            char c = key.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    private static String stripQuotes(String ssid) {
        if (ssid == null) {
            return "";
        }
        String s = ssid.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static int detectCapabilitiesSecurity(String caps) {
        if (caps == null) {
            return SEC_OPEN;
        }
        String upper = caps.toUpperCase(Locale.US);
        if (upper.contains("EAP")) {
            return SEC_EAP;
        }
        boolean hasSae = upper.contains("SAE");
        boolean hasPsk = upper.contains("PSK");
        if (hasSae && hasPsk) {
            return SEC_WPA2_WPA3;
        }
        if (hasSae) {
            return SEC_WPA3;
        }
        if (hasPsk) {
            return SEC_WPA2;
        }
        if (upper.contains("WEP")) {
            return SEC_WEP;
        }
        return SEC_OPEN;
    }

    @SuppressWarnings("deprecation")
    private static int detectConfigSecurity(WifiConfiguration cfg) {
        if (cfg.allowedKeyManagement != null) {
            if (cfg.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.WPA_EAP)
                    || cfg.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.IEEE8021X)) {
                return SEC_EAP;
            }
            if (cfg.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.SAE)) {
                return SEC_WPA3;
            }
            if (cfg.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.WPA_PSK)) {
                return SEC_WPA2;
            }
        }
        return SEC_OPEN;
    }
}
