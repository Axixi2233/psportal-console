package cn.axi.psportal;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Device-protected SharedPreferences so settings work reliably even during direct boot.
 */
final class PortalPrefs {
    private static final String PREF_NAME = "portal_console_prefs";
    private static final String KEY_AUTO_WIFI_ADB = "auto_wifi_adb";

    private PortalPrefs() {
    }

    private static SharedPreferences prefs(Context context) {
        Context storageContext = context.createDeviceProtectedStorageContext();
        return storageContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    static boolean isAutoWifiAdbEnabled(Context context) {
        return prefs(context).getBoolean(KEY_AUTO_WIFI_ADB, true);
    }

    static void setAutoWifiAdbEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_AUTO_WIFI_ADB, enabled).apply();
    }
}
